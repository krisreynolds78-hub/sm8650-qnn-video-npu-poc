# Third-Party Licenses & Attribution

This repository is a modified fork of **Next Player** and is licensed under the **GNU General Public License v3.0 (GPL-3.0)** (see [LICENSE](LICENSE)).

## 1. Upstream Android Video Player
- **Next Player** — Copyright (c) Anil Beesetti (`https://github.com/anilbeesetti/nextplayer`)
  - License: **GPL-3.0**
  - Upstream base commit: `5250e04`

## 2. AI Video Enhancement Model Weights (Downloaded / Compiled Separately)
Compiled model binaries (`.bin`) are excluded from this Git repository and generated via `npu-tools/build_npu_models.py` or distributed separately with attribution:

- **2xNomosUni_compact_otf_medium** — Philip Hofmann (Phips) (`https://huggingface.co/Phips/2xNomosUni_compact_otf_medium`)
  - License: **CC BY 4.0**
- **2x_Ani4Kv2_G6i2_UltraCompact** — Sirosky / Upscale-Hub (`https://github.com/Sirosky/Upscale-Hub/releases/tag/Ani4K-v2`)
  - Refer to upstream release page for usage & attribution terms.
- **RIFE 4.9 (Real-Time Intermediate Flow Estimation)** — Megvii Research (`https://github.com/megvii-research/ECCV2022-RIFE`)
  - License: **MIT**

## 3. Qualcomm AI Runtime (QAIRT / QNN SDK)
- Qualcomm QNN C headers (`include/QNN/`) and Android Hexagon HTP runtime libraries (`libQnnHtp*.so`, `libQnnSystem.so`, `libQnnHtpV*Skel.so`) are proprietary software owned by **Qualcomm Technologies, Inc.**
- **No proprietary Qualcomm headers or binaries are committed to this repository.**
- Without the QAIRT SDK staged locally, `CMakeLists.txt` automatically builds a clean GPU-only fallback stub so the app, custom video tagging, and GPU CAS sharpening compile and run out of the box.
- Developers enabling Snapdragon Hexagon HTP NPU acceleration download QAIRT SDK directly from Qualcomm under Qualcomm's license terms and stage it locally via `npu-tools/setup_qnn_sdk.ps1` (or `.sh`).
