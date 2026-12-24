#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
build_npu_models.py
Reproducible, multi-Snapdragon-SoC compiler for TagVideoPlayer's Hexagon HTP NPU models:
  - Perceptual GAN 2x Super-Resolution (W8A8 NHWC uint8):
      * 04 NomosUni OTF-Med 2x (16-layer SRVGGNetCompact): 360p->720p, 540p->1080p
      * 02 Ani4Kv2 UltraCompact 2x (8-layer SRVGGNetCompact): 360p->720p, 540p->1080p, 720p->1440p
  - Arbitrary-Timestep 60fps Video Frame Interpolation (RIFE 4.9 7-ch NHWC):
      * 128x256 W8A8  (ultra-fast dual-mode partner)
      * 192x320 W8A8  (high-speed 60fps)
      * 192x320 W8A16 (cinema-lossless 60fps, ~0.017 px flow error)

Supported Snapdragon targets:
  - sm8550 : Snapdragon 8 Gen 2  (Hexagon HTP v73)
  - sm8650 : Snapdragon 8 Gen 3  (Hexagon HTP v75, default)
  - sm8750 : Snapdragon 8 Elite  (Hexagon HTP v79)
  - sm8850 : Snapdragon 8 Elite Gen 5 (Hexagon HTP v81)

Example:
  python npu-tools/build_npu_models.py --qnn-sdk /path/to/qairt/2.49.0 --soc sm8650 --rife49-pth /path/to/rife49.pth
"""
from __future__ import annotations

import argparse
import json
import os
import platform
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

import cv2
import numpy as np
import onnxruntime as ort
import torch
import torch.nn as nn
import torch.nn.functional as F
from safetensors.torch import load_file

SOC_TO_HTP = {
    "sm8550": "v73",
    "sm8650": "v75",
    "sm8750": "v79",
    "sm8850": "v81",
}

WEIGHT_URLS = {
    "2xNomosUni_compact_otf_medium.safetensors": (
        "https://huggingface.co/Phips/2xNomosUni_compact_otf_medium/resolve/main/"
        "2xNomosUni_compact_otf_medium.safetensors"
    ),
    "2x_Ani4Kv2_G6i2_UltraCompact_105K.pth": (
        "https://github.com/Sirosky/Upscale-Hub/releases/download/Ani4K-v2/"
        "2x_Ani4Kv2_G6i2_UltraCompact_105K.pth"
    ),
}


# ============================================================================
# 1. Model Architectures (Static, Reparameterized, NPU-Native)
# ============================================================================
class SRVGGNetCompact(nn.Module):
    def __init__(self, num_in_ch=3, num_out_ch=3, num_feat=64, num_conv=16, upscale=2):
        super().__init__()
        self.upscale = upscale
        self.body = nn.ModuleList()
        self.body.append(nn.Conv2d(num_in_ch, num_feat, 3, 1, 1))
        self.body.append(nn.PReLU(num_parameters=num_feat))
        for _ in range(num_conv):
            self.body.append(nn.Conv2d(num_feat, num_feat, 3, 1, 1))
            self.body.append(nn.PReLU(num_parameters=num_feat))
        self.body.append(nn.Conv2d(num_feat, num_out_ch * (upscale ** 2), 3, 1, 1))
        self.upsampler = nn.PixelShuffle(upscale)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        out = x
        for layer in self.body:
            out = layer(out)
        out = self.upsampler(out)
        base = F.interpolate(x, scale_factor=self.upscale, mode="nearest")
        return torch.clamp(out + base, 0.0, 1.0)


def load_compact_model(path: Path) -> SRVGGNetCompact:
    sd = (
        load_file(str(path))
        if path.suffix == ".safetensors"
        else torch.load(str(path), map_location="cpu", weights_only=False)
    )
    if isinstance(sd, dict) and ("params_ema" in sd or "params" in sd or "state_dict" in sd):
        sd = sd.get("params_ema") or sd.get("params") or sd.get("state_dict")
    sd = {k: v.float() for k, v in sd.items()}
    num_feat = int(sd["body.0.weight"].shape[0])
    max_idx = max(int(k.split(".")[1]) for k in sd if k.startswith("body."))
    num_conv = (max_idx - 2) // 2
    last_out_ch = int(sd[f"body.{max_idx}.weight"].shape[0])
    upscale = int(round((last_out_ch / 3.0) ** 0.5))
    net = SRVGGNetCompact(3, 3, num_feat=num_feat, num_conv=num_conv, upscale=upscale).eval()
    net.load_state_dict(sd, strict=True)
    return net


def warp_static(
    ten_input: torch.Tensor,
    ten_flow: torch.Tensor,
    base_grid: torch.Tensor,
    inv_half_w: float,
    inv_half_h: float,
) -> torch.Tensor:
    flow_norm = torch.cat([ten_flow[:, 0:1] * inv_half_w, ten_flow[:, 1:2] * inv_half_h], dim=1)
    g = (base_grid + flow_norm).permute(0, 2, 3, 1)
    return F.grid_sample(ten_input, g, mode="bilinear", padding_mode="border", align_corners=True)


def make_conv_lrelu(in_p: int, out_p: int, k=3, s=1, p=1) -> nn.Sequential:
    return nn.Sequential(nn.Conv2d(in_p, out_p, k, s, p, bias=True), nn.LeakyReLU(0.2, inplace=False))


class FoldedResConv(nn.Module):
    def __init__(self, c: int):
        super().__init__()
        self.conv = nn.Conv2d(c, c, 3, 1, 1, bias=True)
        self.relu = nn.LeakyReLU(0.2, inplace=False)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        return self.relu(self.conv(x) + x)


class IFBlockStatic(nn.Module):
    def __init__(self, in_p: int, c: int, out_ch_ps: int):
        super().__init__()
        self.conv0 = nn.Sequential(
            make_conv_lrelu(in_p, c // 2, 3, 2, 1),
            make_conv_lrelu(c // 2, c, 3, 2, 1),
        )
        self.convblock = nn.Sequential(*[FoldedResConv(c) for _ in range(8)])
        self.lastconv = nn.Sequential(nn.ConvTranspose2d(c, 4 * out_ch_ps, 4, 2, 1), nn.PixelShuffle(2))

    def forward(self, x: torch.Tensor, flow: torch.Tensor | None, scale: int, h_full: int, w_full: int):
        if scale != 1:
            x = F.interpolate(x, size=(h_full // scale, w_full // scale), mode="bilinear", align_corners=False)
        if flow is not None:
            flow_s = (
                F.interpolate(flow, size=(h_full // scale, w_full // scale), mode="bilinear", align_corners=False)
                * (1.0 / scale)
                if scale != 1
                else flow
            )
            x = torch.cat((x, flow_s), dim=1)
        tmp = self.lastconv(self.convblock(self.conv0(x)))
        if scale != 1:
            tmp = F.interpolate(tmp, size=(h_full, w_full), mode="bilinear", align_corners=False)
            flow_out = tmp[:, :4] * float(scale)
        else:
            flow_out = tmp[:, :4]
        return flow_out, tmp[:, 4:5]


class RIFE49ArbTExport(nn.Module):
    """RIFE 4.9 static 7-channel arbitrary-timestep flow+mask exporter (beta-folded)."""

    def __init__(self, h: int, w: int, scale_list=(8, 4, 2, 1)):
        super().__init__()
        self.h, self.w = h, w
        self.scale_list = scale_list
        self.block0 = IFBlockStatic(15, c=192, out_ch_ps=6)
        self.block1 = IFBlockStatic(20, c=128, out_ch_ps=6)
        self.block2 = IFBlockStatic(20, c=96, out_ch_ps=6)
        self.block3 = IFBlockStatic(20, c=64, out_ch_ps=6)
        self.encode = nn.Sequential(nn.Conv2d(3, 16, 3, 2, 1), nn.ConvTranspose2d(16, 4, 4, 2, 1))

        th = torch.linspace(-1.0, 1.0, w).view(1, 1, 1, w).expand(1, 1, h, w)
        tv = torch.linspace(-1.0, 1.0, h).view(1, 1, h, 1).expand(1, 1, h, w)
        self.register_buffer("base_grid", torch.cat([th, tv], dim=1))
        self.inv_half_w = 2.0 / (w - 1.0)
        self.inv_half_h = 2.0 / (h - 1.0)

    def forward(self, x: torch.Tensor) -> torch.Tensor:
        img0, img1, t_ch = x[:, :3], x[:, 3:6], x[:, 6:7]
        f0, f1 = self.encode(img0), self.encode(img1)
        flow, mask = self.block0(torch.cat((img0, img1, f0, f1, t_ch), dim=1), None, self.scale_list[0], self.h, self.w)
        warped0 = warp_static(img0, flow[:, :2], self.base_grid, self.inv_half_w, self.inv_half_h)
        warped1 = warp_static(img1, flow[:, 2:4], self.base_grid, self.inv_half_w, self.inv_half_h)
        for blk, sc in zip((self.block1, self.block2, self.block3), self.scale_list[1:]):
            wf0 = warp_static(f0, flow[:, :2], self.base_grid, self.inv_half_w, self.inv_half_h)
            wf1 = warp_static(f1, flow[:, 2:4], self.base_grid, self.inv_half_w, self.inv_half_h)
            fd, mask = blk(torch.cat((warped0, warped1, wf0, wf1, t_ch, mask), dim=1), flow, sc, self.h, self.w)
            flow = flow + fd
            if blk is not self.block3:
                warped0 = warp_static(img0, flow[:, :2], self.base_grid, self.inv_half_w, self.inv_half_h)
                warped1 = warp_static(img1, flow[:, 2:4], self.base_grid, self.inv_half_w, self.inv_half_h)
        return torch.cat([flow, torch.sigmoid(mask)], dim=1)


def load_folded_rife_weights(target_net: nn.Module, raw_sd: dict[str, torch.Tensor]) -> None:
    sd = {k.replace("module.", ""): v.float() for k, v in raw_sd.items()}
    new_sd = {}
    for k, v in sd.items():
        if k.endswith(".beta"):
            continue
        if ".convblock." in k and k.endswith(".conv.weight"):
            beta = sd[k.replace(".conv.weight", ".beta")].reshape(-1, 1, 1, 1)
            new_sd[k] = v * beta
        elif ".convblock." in k and k.endswith(".conv.bias"):
            beta = sd[k.replace(".conv.bias", ".beta")].reshape(-1)
            new_sd[k] = v * beta
        else:
            new_sd[k] = v
    missing, unexpected = target_net.load_state_dict(new_sd, strict=False)
    missing_real = [m for m in missing if m not in ("base_grid",)]
    unexpected_real = [u for u in unexpected if not u.startswith(("teacher.", "caltime."))]
    assert not missing_real and not unexpected_real, f"RIFE weight mismatch: missing={missing_real}, unexpected={unexpected_real}"


# ============================================================================
# 2. Calibration Data Generation (Natural Images or Diverse Procedural Fallback)
# ============================================================================
def load_calibration_rgb_images(calib_img_dir: Path | None, count: int = 6) -> list[np.ndarray]:
    imgs: list[np.ndarray] = []
    if calib_img_dir and calib_img_dir.exists():
        for ext in ("*.png", "*.jpg", "*.jpeg", "*.webp"):
            for p in sorted(calib_img_dir.glob(ext)):
                bgr = cv2.imread(str(p))
                if bgr is not None:
                    imgs.append(cv2.cvtColor(bgr, cv2.COLOR_BGR2RGB))
                if len(imgs) >= count:
                    return imgs

    # Self-contained diverse procedural calibration fallback (edges, gradients, checker textures, skin/sky tones)
    rng = np.random.default_rng(42)
    h, w = 720, 1280
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    while len(imgs) < count:
        idx = len(imgs)
        canvas = np.zeros((h, w, 3), dtype=np.float32)
        canvas[:, :, 0] = 0.5 + 0.4 * np.sin(xx * (0.01 + 0.007 * idx) + yy * 0.005)
        canvas[:, :, 1] = 0.5 + 0.4 * np.cos(yy * (0.012 + 0.006 * idx) - xx * 0.004)
        canvas[:, :, 2] = 0.5 + 0.35 * np.sin((xx + yy) * (0.008 + 0.005 * idx))
        u8 = np.clip(canvas * 255.0, 0, 255).astype(np.uint8)
        for _ in range(45):
            color = tuple(int(c) for c in rng.integers(0, 256, size=3))
            p1 = (int(rng.integers(0, w)), int(rng.integers(0, h)))
            p2 = (int(rng.integers(0, w)), int(rng.integers(0, h)))
            if rng.random() < 0.5:
                cv2.rectangle(u8, p1, p2, color, thickness=int(rng.integers(-1, 6)))
            else:
                cv2.circle(u8, p1, int(rng.integers(8, 90)), color, thickness=int(rng.integers(-1, 5)))
        cv2.putText(u8, f"CALIB #{idx} 1234567890", (80 + idx * 40, 200 + idx * 55),
                    cv2.FONT_HERSHEY_SIMPLEX, 2.0, (245, 245, 245), 3, cv2.LINE_AA)
        imgs.append(u8)
    return imgs[:count]


def prepare_sr_calib(imgs: list[np.ndarray], h: int, w: int, calib_dir: Path) -> Path:
    calib_txt = calib_dir / f"sr_{h}x{w}_calib.txt"
    lines = []
    for k, rgb in enumerate(imgs):
        resized = cv2.resize(rgb, (w, h), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
        raw_p = calib_dir / f"sr_{h}x{w}_{k:02d}.raw"
        resized.tofile(raw_p)
        lines.append(str(raw_p))
    calib_txt.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return calib_txt


def prepare_vfi_symmetric_calib(imgs: list[np.ndarray], h: int, w: int, calib_dir: Path) -> Path:
    """
    CRITICAL: Symmetric bidirectional warpAffine calibration across +/-dx, +/-dy and t in [0.08..0.92].
    Unidirectional calibration biases internal GridSample quantization and doubles predicted optical flow.
    """
    calib_txt = calib_dir / f"vfi7_{h}x{w}_calib.txt"
    scale_x, scale_y = w / 320.0, h / 192.0
    t_vals = [0.083, 0.25, 0.417, 0.5, 0.583, 0.75, 0.917, 0.5, 0.333, 0.667, 0.5, 0.2]
    base_shifts = [
        (0, 0), (10, 0), (-10, 0), (0, 6), (0, -6),
        (14, 5), (-14, -5), (6, -4), (-6, 4), (18, 0), (-18, 0), (4, 3),
    ]
    lines = []
    for k, (tv, (dx0, dy0)) in enumerate(zip(t_vals, base_shifts)):
        rgb = imgs[k % len(imgs)]
        im0 = cv2.resize(rgb, (w, h), interpolation=cv2.INTER_AREA).astype(np.float32) / 255.0
        dx, dy = dx0 * scale_x, dy0 * scale_y
        M = np.float32([[1, 0, dx], [0, 1, dy]])
        im1 = cv2.warpAffine(im0, M, (w, h), borderMode=cv2.BORDER_REPLICATE)
        t_plane = np.full((h, w, 1), tv, dtype=np.float32)
        arr7 = np.concatenate([im0, im1, t_plane], axis=2).astype(np.float32)
        raw_p = calib_dir / f"vfi7_{h}x{w}_{k:02d}.raw"
        arr7.tofile(raw_p)
        lines.append(str(raw_p))
    calib_txt.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return calib_txt


# ============================================================================
# 3. QAIRT Compilation Helpers (Windows & Linux)
# ============================================================================
def qairt_tools(sdk: Path) -> tuple[dict[str, str], Path, Path, Path, Path, Path]:
    is_win = platform.system().lower().startswith("win")
    host_dir = "x86_64-windows-msvc" if is_win else "x86_64-linux-clang"
    ext = ".exe" if is_win else ""
    backend_lib = sdk / "lib" / host_dir / ("QnnHtp.dll" if is_win else "libQnnHtp.so")
    bin_dir = sdk / "bin" / host_dir

    env = os.environ.copy()
    env["QNN_SDK_ROOT"] = str(sdk)
    sep = ";" if is_win else ":"
    env["PYTHONPATH"] = f"{sdk / 'lib' / 'python'}{sep}{env.get('PYTHONPATH', '')}"
    env["PATH"] = f"{bin_dir}{sep}{sdk / 'lib' / host_dir}{sep}{env.get('PATH', '')}"
    if not is_win:
        env["LD_LIBRARY_PATH"] = f"{sdk / 'lib' / host_dir}:{env.get('LD_LIBRARY_PATH', '')}"

    return (
        env,
        bin_dir / "qairt-converter",
        bin_dir / "qairt-quantizer",
        bin_dir / f"qnn-context-binary-generator{ext}",
        bin_dir / f"qnn-context-binary-utility{ext}",
        backend_lib,
    )


def run_cmd(cmd: list[str], env: dict[str, str], timeout: int = 900) -> str:
    p = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=timeout, errors="replace")
    if p.returncode != 0:
        tail = "\n".join(((p.stdout or "") + "\n" + (p.stderr or "")).splitlines()[-18:])
        raise RuntimeError(f"Command failed ({p.returncode}): {' '.join(cmd)}\n{tail}")
    return (p.stdout or "") + "\n" + (p.stderr or "")


def compile_context_binary(
    sdk: Path,
    soc: str,
    name: str,
    onnx_path: Path,
    in_shape: tuple[int, int, int, int],
    calib_txt: Path,
    act_bw: int,
    dlc_dir: Path,
    bin_dir: Path,
) -> Path:
    htp_tag = SOC_TO_HTP[soc]
    prec = "w8a16" if act_bw == 16 else "w8a8"
    bin_stem = f"{name}_{prec}_{htp_tag}"
    bin_path = bin_dir / f"{bin_stem}.bin"
    if bin_path.exists() and bin_path.stat().st_size > 10_000:
        print(f"  [CACHED]   {bin_path.name}")
        return bin_path

    env, conv, quant, gen, _, backend_lib = qairt_tools(sdk)
    fp32_dlc = dlc_dir / f"{name}_fp32.dlc"
    q_dlc = dlc_dir / f"{name}_{prec}.dlc"
    shape_str = ",".join(str(x) for x in in_shape)

    t0 = time.time()
    if not fp32_dlc.exists():
        run_cmd([
            sys.executable, str(conv),
            "--input_network", str(onnx_path),
            "--source_model_input_shape", "input", shape_str,
            "--source_model_input_layout", "input", "NCHW",
            "--desired_input_layout", "input", "NHWC",
            "--source_model_output_layout", "output", "NCHW",
            "--desired_output_layout", "output", "NHWC",
            "--output_path", str(fp32_dlc),
        ], env=env)

    if not q_dlc.exists():
        run_cmd([
            sys.executable, str(quant),
            "--input_dlc", str(fp32_dlc),
            "--input_list", str(calib_txt),
            "--act_bitwidth", str(act_bw),
            "--bias_bitwidth", "32",
            "--use_per_channel_quantization",
            "--output_dlc", str(q_dlc),
        ], env=env)

    run_cmd([
        str(gen),
        "--backend", str(backend_lib),
        "--dlc_path", str(q_dlc),
        "--htp_socs", soc,
        "--optimization_level_override", "3",
        "--output_dir", str(bin_dir),
        "--binary_file", bin_stem,
    ], env=env)

    if not bin_path.exists():
        matches = [p for p in bin_dir.glob(f"{bin_stem}*") if p.is_file()]
        if matches:
            matches[0].rename(bin_path)
    assert bin_path.exists(), f"Missing generated context binary for {bin_stem}"
    print(f"  [COMPILED] {bin_path.name:44s} | {bin_path.stat().st_size / 1048576:5.2f} MB | {time.time() - t0:5.1f}s")
    return bin_path


def inspect_context_bin(sdk: Path, bin_path: Path) -> dict:
    env, _, _, _, util, _ = qairt_tools(sdk)
    with tempfile.TemporaryDirectory() as td:
        jf = Path(td) / "info.json"
        run_cmd([str(util), "--context_binary", str(bin_path), "--json_file", str(jf)], env=env, timeout=60)
        data = json.loads(jf.read_text(encoding="utf-8"))
    g = data["info"]["graphs"][0]["info"]
    in_t, out_t = g["graphInputs"][0]["info"], g["graphOutputs"][0]["info"]
    return {
        "file": bin_path.name,
        "bin_mb": round(bin_path.stat().st_size / 1048576.0, 2),
        "graph_name": g["graphName"],
        "in_id": int(in_t["id"]),
        "in_dims": [int(x) for x in in_t["dimensions"]],
        "in_dtype": in_t["dataType"],
        "in_scale": float(in_t["quantizeParams"]["scaleOffset"]["scale"]),
        "in_offset": int(in_t["quantizeParams"]["scaleOffset"]["offset"]),
        "out_id": int(out_t["id"]),
        "out_dims": [int(x) for x in out_t["dimensions"]],
        "out_dtype": out_t["dataType"],
        "out_scale": float(out_t["quantizeParams"]["scaleOffset"]["scale"]),
        "out_offset": int(out_t["quantizeParams"]["scaleOffset"]["offset"]),
    }


def download_if_missing(dst: Path, url: str) -> None:
    if dst.exists() and dst.stat().st_size > 100_000:
        return
    print(f"Downloading {dst.name} ...")
    urllib.request.urlretrieve(url, str(dst))
    print(f"  Saved {dst.name} ({dst.stat().st_size / 1048576:.2f} MB)")


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    ap = argparse.ArgumentParser(description="Compile TagVideoPlayer Hexagon HTP NPU models for Snapdragon SoCs.")
    ap.add_argument("--qnn-sdk", type=Path, default=Path(os.environ.get("QNN_SDK_ROOT", "")), help="Path to QAIRT / QNN SDK root")
    ap.add_argument("--soc", choices=sorted(SOC_TO_HTP.keys()), default="sm8650", help="Target Snapdragon SoC (default: sm8650)")
    ap.add_argument("--rife49-pth", type=Path, default=None, help="Path to RIFE 4.9 flownet.pkl / rife49.pth checkpoint")
    ap.add_argument("--calib-dir", type=Path, default=None, help="Optional folder of 6+ natural PNG/JPG calibration images")
    ap.add_argument("--work-dir", type=Path, default=repo_root / "npu-tools" / "work", help="Working directory for weights/ONNX/DLC")
    ap.add_argument("--out-dir", type=Path, default=repo_root / "feature" / "player" / "src" / "main" / "assets" / "npu_models", help="Destination assets directory")
    ap.add_argument("--workers", type=int, default=4, help="Parallel QAIRT compilation threads")
    args = ap.parse_args()

    if not args.qnn_sdk or not (args.qnn_sdk / "include" / "QNN" / "QnnInterface.h").exists():
        sys.exit("ERROR: Provide a valid Qualcomm QAIRT SDK root via --qnn-sdk or QNN_SDK_ROOT.")

    weights_dir = args.work_dir / "weights"
    onnx_dir = args.work_dir / "onnx"
    dlc_dir = args.work_dir / "dlc_nhwc"
    calib_dir = args.work_dir / "calib_raw"
    bin_dir = args.work_dir / f"htp_{SOC_TO_HTP[args.soc]}"
    for d in (weights_dir, onnx_dir, dlc_dir, calib_dir, bin_dir, args.out_dir):
        d.mkdir(parents=True, exist_ok=True)

    # 1. Fetch open-source SR checkpoints
    for fn, url in WEIGHT_URLS.items():
        download_if_missing(weights_dir / fn, url)

    # 2. Prepare calibration sets
    imgs = load_calibration_rgb_images(args.calib_dir, count=6)
    sr_calibs = {
        (360, 640): prepare_sr_calib(imgs, 360, 640, calib_dir),
        (540, 960): prepare_sr_calib(imgs, 540, 960, calib_dir),
        (720, 1280): prepare_sr_calib(imgs, 720, 1280, calib_dir),
    }

    # 3. Export SR ONNX models
    compile_jobs = []
    sr_specs = [
        ("nomosuni_otf_compact_2x_360p", "2xNomosUni_compact_otf_medium.safetensors", 360, 640),
        ("nomosuni_otf_compact_2x_540p", "2xNomosUni_compact_otf_medium.safetensors", 540, 960),
        ("ani4kv2_ultracompact_2x_360p", "2x_Ani4Kv2_G6i2_UltraCompact_105K.pth", 360, 640),
        ("ani4kv2_ultracompact_2x_540p", "2x_Ani4Kv2_G6i2_UltraCompact_105K.pth", 540, 960),
        ("ani4kv2_ultracompact_2x_720p", "2x_Ani4Kv2_G6i2_UltraCompact_105K.pth", 720, 1280),
    ]
    print("=== Exporting Perceptual 2x SR ONNX models ===")
    for name, wfn, h, w in sr_specs:
        onnx_p = onnx_dir / f"{name}.onnx"
        if not onnx_p.exists():
            net = load_compact_model(weights_dir / wfn)
            dummy = torch.rand(1, 3, h, w, dtype=torch.float32)
            torch.onnx.export(net, dummy, str(onnx_p), input_names=["input"], output_names=["output"],
                              opset_version=17, do_constant_folding=True, dynamo=False)
            sess = ort.InferenceSession(str(onnx_p), providers=["CPUExecutionProvider"])
            diff = float(np.max(np.abs(net(dummy).detach().numpy() - sess.run(None, {"input": dummy.numpy()})[0])))
            assert diff < 1e-4, f"ONNX parity error for {name}: {diff}"
            print(f"  [ONNX] {name:34s} max_diff={diff:.2e}")
        compile_jobs.append((name, onnx_p, (1, 3, h, w), sr_calibs[(h, w)], 8))

    # 4. Export RIFE 4.9 arbitrary-t VFI ONNX models if checkpoint supplied
    if args.rife49_pth and args.rife49_pth.exists():
        print("=== Exporting RIFE 4.9 Arbitrary-Timestep ONNX models ===")
        r49_sd = torch.load(str(args.rife49_pth), map_location="cpu", weights_only=False)
        for h, w, bws in [(128, 256, [8]), (192, 320, [8, 16])]:
            name = f"rife49_arbt_{h}x{w}"
            onnx_p = onnx_dir / f"{name}.onnx"
            if not onnx_p.exists():
                m = RIFE49ArbTExport(h, w, scale_list=(8, 4, 2, 1)).eval()
                load_folded_rife_weights(m, r49_sd)
                dummy = torch.rand(1, 7, h, w, dtype=torch.float32)
                dummy[:, 6:7] = 0.4167
                torch.onnx.export(m, dummy, str(onnx_p), input_names=["input"], output_names=["output"],
                                  opset_version=16, do_constant_folding=True, dynamo=False)
                print(f"  [ONNX] {name}")
            vfi_cal = prepare_vfi_symmetric_calib(imgs, h, w, calib_dir)
            for bw in bws:
                compile_jobs.append((name, onnx_p, (1, 7, h, w), vfi_cal, bw))
    else:
        print("NOTE: --rife49-pth not provided; skipping RIFE 4.9 VFI compilation. Supply RIFE 4.9 flownet.pkl to compile VFI models.")

    # 5. Compile all models for target Snapdragon SoC in parallel
    print(f"\n=== Compiling {len(compile_jobs)} models for {args.soc} (HTP {SOC_TO_HTP[args.soc]}) ===")
    compiled_bins: list[Path] = []
    with ThreadPoolExecutor(max_workers=max(1, args.workers)) as ex:
        futs = [
            ex.submit(compile_context_binary, args.qnn_sdk, args.soc, n, op, shp, cal, bw, dlc_dir, bin_dir)
            for (n, op, shp, cal, bw) in compile_jobs
        ]
        for fut in as_completed(futs):
            compiled_bins.append(fut.result())

    # 6. Inspect metadata & stage into assets/npu_models/
    manifest = []
    for bp in sorted(compiled_bins, key=lambda p: p.name):
        meta = inspect_context_bin(args.qnn_sdk, bp)
        manifest.append(meta)
        shutil.copy2(bp, args.out_dir / bp.name)

    man_p = args.work_dir / f"npu_models_manifest_{args.soc}.json"
    man_p.write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"\nDONE! Staged {len(manifest)} binaries into {args.out_dir}")
    print(f"Manifest written to {man_p}")


if __name__ == "__main__":
    main()
