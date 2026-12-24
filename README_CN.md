# sm8650-qnn-video-npu-poc

**Media3 OpenGL ES 3.0 + 高通 QNN Hexagon HTP v75 实时视频超分与补帧管线（PoC 参考实现）**

[English](README.md) | **简体中文**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Status: Source-Only PoC](https://img.shields.io/badge/Status-Source--Only%20PoC-orange.svg)](#sm8650-qnn-video-npu-poc)
[![Validated: SM8650](https://img.shields.io/badge/Validated-Xiaomi%2014%20(SM8650%20%2F%20HTP%20v75)-3253DC)](#小米-14骁龙-8-gen-3--sm8650--htp-v75真机实测数据)
[![No Prebuilt APK](https://img.shields.io/badge/Releases-No%20Prebuilt%20APK-lightgrey.svg)](#编译指南)

> [!IMPORTANT]
> **项目定位与免责范围**
> - **仅提供源码的工程 PoC / 技术存档**：**不发布预编译 APK，不设 GitHub Releases**。
> - **仅完成单机型验证**：只在 **小米 14（`SM8650` / 骁龙 8 Gen 3 / Hexagon HTP `v75`）** 上实机验证通过。其他骁龙平台以及天玑、麒麟、Exynos、Tensor 等机型均**未测试**，且 `v75` 的 QNN context binary 无法跨芯片直接运行。
> - **不提供面向终端用户的售后或机型适配**：本仓库已**主动关闭 Issues**，仅作为公开参考，供关注 Android Media3 ↔ C++17 QNN HTP 异构管线、`W8A16` 校准及 Android 12+ CDSP 底层避坑的开发者查阅。

基于开源项目 [Next Player](https://github.com/anilbeesetti/nextplayer)（GPL-3.0）搭建的端侧原型，重点演示以下管线实现：

1. **高通骁龙 Hexagon HTP NPU 端侧实时视频增强管线**（C++17 直调 QNN API + AndroidX Media3 OpenGL ES 3.0 `GlShaderProgram`）：
   - **任意时间步 `60fps` 神经补帧（`RIFE 4.9` 7 通道 NPU 光流 + Adreno GPU 全分辨率 Warp）**：补帧耗时与视频分辨率解耦，**从 `360p` 到 `4K`（≤ 45fps）都能补到 `60.0 fps`**；SM8650 上 `W8A16` 档单次光流 **`9.89 ms`**（光流误差 **`0.017 px`**，接近桌面 FP32）。
   - **真实退化感知 GAN 超分（`2×`）**：采用针对真实压缩/模糊/噪点训练的 **`NomosUni OTF-Med 2×`**（主力）与 **`Ani4Kv2 UltraCompact 2×`**（极速/双开档），而非传统合成 bicubic PSNR 模型（SM8650 上 `11–23 ms`）。
   - **超分 + 60fps 补帧共存与自动门控**：读取视频分辨率、帧率与屏幕物理短边——`≤ 540p` 支持超分与补帧双开；达到屏幕清晰度后自动停用超分；`> 45fps` 自动禁用补帧；容器元数据缺失时切回手动模式。
   - **零开销 GPU 自适应锐化（AMD CAS 风格 GLSL）**：任意分辨率与帧率可用，可与 NPU 补帧/超分叠加。
2. **附带的个人自用改动（次要）**：网格缩略图显示修改日期时间、默认长按 3.0× 倍速、播放页 UTF-8/中文多标签（Room v15）及记录已标记/未标记视频的结构化 JSON 导出。

---

## 异构渲染架构

```mermaid
flowchart LR
    DEC["Media3 硬件解码器<br/>(H.264 / HEVC / VP9 / AV1)"] --> GL["Media3 OpenGL ES 3.0<br/>NpuVideoGlShaderProgram"]
    GL -->|"竖屏视频自动 90° UV 旋转"| SR["高通 QNN HTP NPU<br/>感知超分 2× (W8A8)<br/>NomosUni OTF / Ani4Kv2"]
    GL -->|"低分 192×320 / 128×256<br/>+ 任意时间步 t"| VFI["高通 QNN HTP NPU<br/>RIFE 4.9 7通道光流<br/>(W8A16 / W8A8 + 切镜保护)"]
    SR --> HIST["全分辨率历史双缓冲 FBO"]
    VFI -->|"FP16 光流 + U8 遮罩纹理"| WARP["Adreno GPU 全分辨率<br/>双向 Warp (60.0 Hz 精确时钟)"]
    HIST --> WARP
    WARP --> CAS["可选 Adreno GPU<br/>CAS 自适应锐化"]
    CAS --> OUT["8 槽位防死锁输出纹理池<br/>→ 屏幕渲染 (60fps)"]
```

---

## 小米 14（骁龙 8 Gen 3 / SM8650 · HTP v75）真机实测数据

全部采用 C++ 原生 `UFIXED_POINT_8 / UFIXED_POINT_16` 缓冲 + HTP Burst 性能投票（`QnnHtpPerfInfrastructure` DCVS v3）真机实测：

| 类别 | 模型 | 输入 → 输出 | 模型体积 | 纯 NPU 单帧耗时 | 理论吞吐上限 | FP32 量化保真度 / 误差 |
| :--- | :--- | :---: | :---: | :---: | :---: | :--- |
| **感知超分（主力）** | `04` `NomosUni OTF-Med 2×`（16 层 GAN） | `360p → 720p` | `1.54 MB` | **`15.86 ms`** | **`63.1 FPS`** | `38.68 dB` |
| **感知超分（主力）** | `04` `NomosUni OTF-Med 2×`（16 层 GAN） | `540p → 1080p` | `2.06 MB` | **`36.05 ms`** | `27.7 FPS` | `38.06 dB`（24/25fps 单开） |
| **感知超分（极速）** | `02` `Ani4Kv2 UltraCompact 2×`（8 层 GAN） | `360p → 720p` | `1.31 MB` | **`11.07 ms`** | **`90.4 FPS`** | `43.21 dB` |
| **感知超分（极速）** | `02` `Ani4Kv2 UltraCompact 2×`（8 层 GAN） | `540p → 1080p` | `1.28 MB` | **`23.38 ms`** | **`42.8 FPS`** | `44.25 dB`（30fps / 双开主力） |
| **感知超分（极速）** | `02` `Ani4Kv2 UltraCompact 2×`（8 层 GAN） | `720p → 1440p` | `2.17 MB` | `51.04 ms` | `19.6 FPS` | `43.16 dB`（≤ 20fps / 手动档） |
| **60fps 任意步补帧** | `RIFE 4.9`（`192×320`，`W8A16`） | 7 通道任意 `t` | `6.50 MB` | **`9.89 ms`** | **`101.1 次/秒`** | **`57.95 dB` · `0.017 px` 误差** |
| **60fps 任意步补帧** | `RIFE 4.9`（`192×320`，`W8A8`） | 7 通道任意 `t` | `6.06 MB` | **`5.80 ms`** | **`172.5 次/秒`** | `37.52 dB` · `0.239 px` 误差 |
| **60fps 任意步补帧** | `RIFE 4.9`（`128×256`，`W8A8`） | 7 通道任意 `t` | `5.71 MB` | **`3.35 ms`** | **`298.4 次/秒`** | `33.77 dB` · `0.233 px` 误差 |

### 自动「分辨率 × 帧率」路由策略

| 源视频规格 | 单开 NPU 60fps 补帧 | 同时开启「感知超分 + 60fps 补帧」 |
| :--- | :--- | :--- |
| **≤ 360p · ≤ 35 fps** | ✅ `RIFE 4.9 192×320 W8A16`（`9.9 ms`） | ✅ `NomosUni OTF 360p`（`15.9 ms`）+ `RIFE 192p W8A8`（`5.8 ms`）→ **`720p 60fps`** |
| **480p / 540p · ≤ 35 fps** | ✅ `RIFE 4.9 192×320 W8A16`（`9.9 ms`） | ✅ `Ani4Kv2 540p`（`23.4 ms`）+ `RIFE 128p W8A8`（`3.4 ms`）→ **`1080p 60fps`** |
| **720p / 1080p / 4K · ≤ 45 fps** | ✅ **`RIFE 4.9 192×320 W8A16`**（不限分辨率！）+ GPU 锐化 | ❌ 自动停用超分（已达屏宽/算力上限），NPU 全力跑影院无损 60fps 补帧 |
| **任意分辨率 · > 45 fps（60/120fps）** | ❌ 自动屏蔽（本身已高帧率） | ❌ 仅 ≤ 360p 且 ≤ 90fps 允许单开极速超分 |

---

## 编译指南

### 方式一：零依赖直接编译（GPU 锐化 + 标签管理完整可用）

无需下载高通闭源 SDK 即可直接克隆编译；当检测到缺少高通头文件时，`CMakeLists.txt` 会自动编译为安全的 GPU 回退模式（标签管理、JSON 导出、GPU CAS 锐化全部正常可用）：

```bash
./gradlew :feature:player:testDebugUnitTest :app:assembleDebug
```

### 方式二：完整高通骁龙 Hexagon HTP NPU 编译（支持 8 Gen 2 / 8 Gen 3 / 8 Elite）

出于合规要求，高通 QAIRT 闭源头文件、`libQnn*.so` 运行时以及编译后的 `.bin` 模型未提交进 Git 仓库。按以下 3 步即可一键复现：

1. **下载高通 QAIRT（QNN）SDK**（实测版本 `2.49.0`），设置环境变量 `QNN_SDK_ROOT`。
2. **一键部署头文件与 Android `arm64-v8a` 运行时 `.so`**（支持 `v73` 骁龙 8 Gen 2、`v75` 骁龙 8 Gen 3、`v79` 骁龙 8 Elite、`v81` 或 `all`）：
   ```powershell
   # Windows PowerShell
   .\npu-tools\setup_qnn_sdk.ps1 -SdkRoot "C:\path\to\qairt\2.49.0" -HtpArch v75
   ```
   ```bash
   # Linux / macOS
   ./npu-tools/setup_qnn_sdk.sh /path/to/qairt/2.49.0 v75
   ```
3. **一键导出 ONNX 并编译目标骁龙芯片的 8 个 HTP `.bin` 模型**：
   ```bash
   pip install -r npu-tools/requirements.txt
   python npu-tools/build_npu_models.py \
       --qnn-sdk "$QNN_SDK_ROOT" \
       --soc sm8650 \
       --rife49-pth /path/to/rife49.pth
   ```
   脚本支持的 `--soc` 参数：`sm8550`（8 Gen 2 / v73）、`sm8650`（8 Gen 3 / v75）、`sm8750`（8 Elite / v79）、`sm8850`（v81）。**目前仅 `sm8650`（`v75`）经过真机实测验证。**
4. **打包并安装 APK**：
   ```bash
   ./gradlew :app:assembleRelease-with-debug-signing
   adb install -r app/build/outputs/apk/release-with-debug-signing/app-arm64-v8a-release-with-debug-signing.apk
   ```

---

## 安卓 + 高通 NPU 关键避坑记录

- **Android 12+（`targetSdk >= 31`）CDSP 链接命名空间限制**：必须在 `AndroidManifest.xml` 中显式声明 `<uses-native-library android:name="libcdsprpc.so" android:required="false" />`（及 `libadsprpc.so` / `libsdsprpc.so`），同时开启 `useLegacyPackaging = true` 并跳过对 `libQnn*.so` 的符号剥离，否则 `deviceCreate` 会报错误码 `14001`。
- **零拷贝资产加载**：在 `app/build.gradle.kts` 中配置 `noCompress += "bin"`，让 C++ 通过 `AAsset_getBuffer()` 直接内存映射读取模型，避免大块内存拷贝。
- **任意时间步 RIFE 4.9 的 `W8A16` 对称双向校准**：Hexagon HTP 的 `GridSample` 算子在纯 `FP16` 下会塌陷，而在单向位移校准的 `W8A16` 下会导致光流翻倍；使用涵盖 `±dx / ±dy` 与多时间步 `t ∈ [0.08, 0.92]` 的对称 `warpAffine` 校准后，真机光流误差降至 **`0.017 px`（与 FP32 保真度 `57.95 dB`）**。
- **Media3 多帧输出防死锁池**：`24/25fps → 60fps` 时单个源帧间隔最多需发射 3～4 帧，将输出 `GlTextureInfo` 池扩容至 **8 槽位**彻底杜绝下游背压死锁。

---

## 开源协议与致谢

- 本项目遵循 **GNU General Public License v3.0（GPL-3.0）** 协议，详见 [LICENSE](LICENSE)。
- 基于 Anil Beesetti 的优秀开源项目 [Next Player](https://github.com/anilbeesetti/nextplayer) 进行二次开发。
- 模型权重及高通 SDK 许可声明详见 [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md)。
