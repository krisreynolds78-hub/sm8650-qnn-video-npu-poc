# sm8650-qnn-video-npu-poc

**Media3 OpenGL ES 3.0 + Qualcomm QNN Hexagon HTP v75 Real-Time Video SR & VFI Pipeline (PoC)**

**English** | [简体中文](README_CN.md)

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Status: Source-Only PoC](https://img.shields.io/badge/Status-Source--Only%20PoC-orange.svg)](#sm8650-qnn-video-npu-poc)
[![Validated: SM8650](https://img.shields.io/badge/Validated-Xiaomi%2014%20(SM8650%20%2F%20HTP%20v75)-3253DC)](#verified-on-device-benchmarks-xiaomi-14--snapdragon-8-gen-3--sm8650--htp-v75)
[![No Prebuilt APK](https://img.shields.io/badge/Releases-No%20Prebuilt%20APK-lightgrey.svg)](#building-from-source)

> [!IMPORTANT]
> **Scope & Non-Goals**
> - **Source-only technical archive / PoC** — **no prebuilt APK and no GitHub Releases** are provided.
> - **Single-device validation only** — tested solely on **Xiaomi 14 (`SM8650` / Snapdragon 8 Gen 3 / Hexagon HTP `v75`)**. Other Snapdragon generations, MediaTek (Dimensity), Kirin, Exynos, or Tensor devices are **untested**, and `v75` context binaries are not portable across SoCs.
> - **No end-user support or device adaptation** — **Issues are intentionally disabled.** This repository is published strictly as a reference implementation for developers interested in Android Media3 ↔ C++17 QNN HTP integration, `W8A16` calibration, and Android 12+ CDSP deployment pitfalls.

A source-only proof-of-concept built on top of [Next Player](https://github.com/anilbeesetti/nextplayer) (GPL-3.0), demonstrating:

1. **Real-Time Qualcomm Hexagon HTP NPU Video Enhancement Pipeline** (direct C++17 QNN API + AndroidX Media3 OpenGL ES 3.0 `GlShaderProgram`):
   - **Arbitrary-Timestep 60fps Frame Interpolation (`RIFE 4.9` 7-ch NPU optical flow + Adreno GPU full-res Warp)** — resolution-independent (`360p` up to `4K` at ≤ 45 fps), locking `24 / 25 / 30 fps` videos smoothly to **`60.0 fps`** (`9.89 ms` per call in `W8A16` precision on SM8650, `0.017 px` flow error).
   - **Real-World Perceptual GAN Super-Resolution (`2×`)** — uses real-world degradation models (**`NomosUni OTF-Med 2×`** & **`Ani4Kv2 UltraCompact 2×`**) trained on H.264/blur/noise instead of synthetic bicubic PSNR models (`11–23 ms` on SM8650).
   - **Simultaneous SR + 60fps VFI Coexistence & Auto-Gating** — reads video resolution, frame rate, and display short-edge automatically: supports simultaneous SR + 60fps VFI on ≤ 540p videos, skips redundant SR when the source already meets display resolution, locks out VFI above 45 fps, and falls back to manual presets if container metadata is unreadable.
   - **Zero-Overhead GPU Adaptive Sharpening (AMD CAS-style GLSL)** — available at any resolution/FPS and coexists freely with VFI/SR.
2. **Additional Personal-Fork Modifications (Secondary)** — grid thumbnail preview with modified timestamp, default 3.0× long-press speed, in-player UTF-8/Chinese multi-tags (Room v15), and structured JSON export recording both tagged and untagged videos.

---

## Architecture

```mermaid
flowchart LR
    DEC["Media3 Hardware Decoder<br/>(H.264 / HEVC / VP9 / AV1)"] --> GL["Media3 OpenGL ES 3.0<br/>NpuVideoGlShaderProgram"]
    GL -->|"Portrait? Auto 90° UV"| SR["Qualcomm QNN HTP NPU<br/>Perceptual SR 2× (W8A8)<br/>NomosUni OTF / Ani4Kv2"]
    GL -->|"Downscaled 192×320 / 128×256<br/>+ Arbitrary Timestep t"| VFI["Qualcomm QNN HTP NPU<br/>RIFE 4.9 7-ch Optical Flow<br/>(W8A16 / W8A8 + SAD Cut Gate)"]
    SR --> HIST["Full-Res History Ping-Pong FBOs"]
    VFI -->|"FP16 Flow + U8 Mask Textures"| WARP["Adreno GPU Full-Res<br/>Bidirectional Warp (60.0 Hz Clock)"]
    HIST --> WARP
    WARP --> CAS["Optional Adreno GPU<br/>CAS Adaptive Sharpening"]
    CAS --> OUT["8-Slot Output Texture Pool<br/>→ Display Surface (60fps)"]
```

---

## Verified On-Device Benchmarks (Xiaomi 14 · Snapdragon 8 Gen 3 / SM8650 · HTP v75)

Measured natively on-device with C++ QNN HTP v75 Burst (`QnnHtpPerfInfrastructure` DCVS v3) and direct `UFIXED_POINT_8` / `UFIXED_POINT_16` client buffers (no float32 CLI overhead):

| Category | Model | Input → Output | Binary Size | Pure NPU Latency | Throughput | FP32 Parity / Flow Error |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **Perceptual SR (Main)** | `NomosUni OTF-Med 2×` (16L GAN) | `360p → 720p` | `1.54 MB` | **`15.86 ms`** | **`63.1 FPS`** | `38.68 dB` |
| **Perceptual SR (Main)** | `NomosUni OTF-Med 2×` (16L GAN) | `540p → 1080p` | `2.06 MB` | **`36.05 ms`** | `27.7 FPS` | `38.06 dB` (24/25fps solo) |
| **Perceptual SR (Fast)** | `Ani4Kv2 UltraCompact 2×` (8L GAN) | `360p → 720p` | `1.31 MB` | **`11.07 ms`** | **`90.4 FPS`** | `43.21 dB` |
| **Perceptual SR (Fast)** | `Ani4Kv2 UltraCompact 2×` (8L GAN) | `540p → 1080p` | `1.28 MB` | **`23.38 ms`** | **`42.8 FPS`** | `44.25 dB` (30fps / dual) |
| **Perceptual SR (Fast)** | `Ani4Kv2 UltraCompact 2×` (8L GAN) | `720p → 1440p` | `2.17 MB` | `51.04 ms` | `19.6 FPS` | `43.16 dB` (≤ 20fps / manual) |
| **60fps Arb-t VFI** | `RIFE 4.9` (`192×320`, `W8A16`) | 7-ch arb `t` | `6.50 MB` | **`9.89 ms`** | **`101.1 calls/s`** | **`57.95 dB` · `0.017 px` MAE** |
| **60fps Arb-t VFI** | `RIFE 4.9` (`192×320`, `W8A8`) | 7-ch arb `t` | `6.06 MB` | **`5.80 ms`** | **`172.5 calls/s`** | `37.52 dB` · `0.239 px` MAE |
| **60fps Arb-t VFI** | `RIFE 4.9` (`128×256`, `W8A8`) | 7-ch arb `t` | `5.71 MB` | **`3.35 ms`** | **`298.4 calls/s`** | `33.77 dB` · `0.233 px` MAE |

### Automatic Resolution × Frame Rate Policy

| Video Spec | Solo 60fps VFI | Simultaneous Perceptual SR + 60fps VFI |
| :--- | :--- | :--- |
| **≤ 360p · ≤ 35 fps** | ✅ `RIFE 4.9 192×320 W8A16` (`9.9 ms`) | ✅ `NomosUni OTF 360p` (`15.9 ms`) + `RIFE 192p W8A8` (`5.8 ms`) → **`720p 60fps`** |
| **480p / 540p · ≤ 35 fps** | ✅ `RIFE 4.9 192×320 W8A16` (`9.9 ms`) | ✅ `Ani4Kv2 540p` (`23.4 ms`) + `RIFE 128p W8A8` (`3.4 ms`) → **`1080p 60fps`** |
| **720p / 1080p / 4K · ≤ 45 fps** | ✅ **`RIFE 4.9 192×320 W8A16`** (resolution-independent!) + GPU CAS | ❌ SR skipped (screen cap / throughput); full NPU dedicated to cinema-lossless 60fps VFI |
| **Any · > 45 fps (60/120 fps)** | ❌ Locked out (already high-FPS) | ❌ Only fast SR allowed for ≤ 360p up to 90 fps |

---

## Building from Source

### Option 1: Zero-Setup Build (GPU-Only Fallback Mode)

No proprietary SDKs are required to clone, build, test, and run the app (including video tagging, JSON export, and GPU CAS sharpening). When Qualcomm QNN headers are absent, `CMakeLists.txt` automatically builds a clean stub fallback:

```bash
./gradlew :feature:player:testDebugUnitTest :app:assembleDebug
```

### Option 2: Full Snapdragon Hexagon HTP NPU Build (8 Gen 2 / 8 Gen 3 / 8 Elite)

Because Qualcomm QAIRT SDK headers and `.so` runtimes are proprietary, they are excluded from Git (`.gitignore`). To enable full Hexagon NPU acceleration:

1. **Download Qualcomm AI Runtime (QAIRT / QNN) SDK** (tested with `2.49.0`) from Qualcomm Software Center and set `QNN_SDK_ROOT`.
2. **Stage QNN headers & Android `arm64-v8a` runtime `.so` libraries**:
   ```powershell
   # Windows (PowerShell) — use v73 (8 Gen 2), v75 (8 Gen 3), v79 (8 Elite), v81, or all
   .\npu-tools\setup_qnn_sdk.ps1 -SdkRoot "C:\path\to\qairt\2.49.0" -HtpArch v75
   ```
   ```bash
   # Linux / macOS
   ./npu-tools/setup_qnn_sdk.sh /path/to/qairt/2.49.0 v75
   ```
3. **Compile & stage the 8 Hexagon HTP context binaries (`.bin`)**:
   ```bash
   pip install -r npu-tools/requirements.txt
   python npu-tools/build_npu_models.py \
       --qnn-sdk "$QNN_SDK_ROOT" \
       --soc sm8650 \
       --rife49-pth /path/to/rife49.pth
   ```
   Script `--soc` flags: `sm8550` (8 Gen 2 / v73), `sm8650` (8 Gen 3 / v75), `sm8750` (8 Elite / v79), `sm8850` (v81). **Only `sm8650` (`v75`) has been verified on real hardware.**
4. **Build & install the signed APK**:
   ```bash
   ./gradlew :app:assembleRelease-with-debug-signing
   adb install -r app/build/outputs/apk/release-with-debug-signing/app-arm64-v8a-release-with-debug-signing.apk
   ```

---

## Key Android + QNN Engineering Notes

- **Android 12+ (`targetSdk >= 31`) CDSP Linker Namespace**: Apps calling `libQnnHtp.so` MUST declare `<uses-native-library android:name="libcdsprpc.so" android:required="false" />` (plus `libadsprpc.so` / `libsdsprpc.so`) in `AndroidManifest.xml`, keep `useLegacyPackaging = true`, and avoid stripping `libQnn*.so` (`keepDebugSymbols += "**/libQnn*.so"`), otherwise `QnnDsp` fails with `deviceCreate error 14001`.
- **Uncompressed Zero-Copy Asset Loading**: Keep `noCompress += "bin"` in `app/build.gradle.kts` so `AAsset_getBuffer()` maps `.bin` context binaries directly without extra heap copies.
- **Symmetric Bidirectional Calibration for Arbitrary-t RIFE `W8A16`**: `GridSample` inside RIFE 4.9 collapses in HTP `FP16` mode and produces biased/doubled flow if `W8A16` calibration only shifts in one direction. Calibrating with symmetric `±dx / ±dy` `warpAffine` border-replicated pairs across `t ∈ [0.08, 0.92]` achieves **`0.017 px` MAE (`57.95 dB` vs FP32)**.
- **Media3 Multi-Frame Emission Pool Sizing**: At `24/25fps → 60fps`, a single source interval emits up to 3–4 output frames; an **8-slot `GlTextureInfo` pool** prevents downstream `VideoFrameProcessor` starvation/deadlocks.

---

## License & Credits

- Licensed under **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).
- Built upon [Next Player](https://github.com/anilbeesetti/nextplayer) by Anil Beesetti.
- See [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) for upstream model weights & Qualcomm SDK notices.
