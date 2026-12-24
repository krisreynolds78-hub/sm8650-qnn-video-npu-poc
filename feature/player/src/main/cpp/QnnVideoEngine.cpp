#include "QnnVideoEngine.hpp"

#include <android/log.h>

#define TAG "TagPlayerNpu"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#if !TAGPLAYER_HAS_QNN_SDK

QnnVideoEngine& QnnVideoEngine::instance() {
    static QnnVideoEngine engine;
    return engine;
}

bool QnnVideoEngine::ensureRuntime(const char*) {
    std::lock_guard<std::mutex> lock(mutex_);
    lastError_ = "Built without Qualcomm QNN SDK; run npu-tools/setup_qnn_sdk to enable Hexagon HTP NPU.";
    LOGW("%s", lastError_.c_str());
    return false;
}

bool QnnVideoEngine::isRuntimeAvailable() const { return false; }
bool QnnVideoEngine::loadSrModel(AAssetManager*, const char*, const NpuModelConfig&) { return false; }
void QnnVideoEngine::unloadSrModel() {}
bool QnnVideoEngine::loadVfiModel(AAssetManager*, const char*, const NpuModelConfig&) { return false; }
void QnnVideoEngine::unloadVfiModel() {}
bool QnnVideoEngine::runSrRgba(const uint8_t*, uint8_t*) { return false; }
VfiRunStatus QnnVideoEngine::runVfiRgba(const uint8_t*, const uint8_t*, float, uint16_t*, uint8_t*) {
    return VfiRunStatus::ERROR;
}
void QnnVideoEngine::setPowerBurst(bool) {}
std::string QnnVideoEngine::lastError() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return lastError_;
}
void QnnVideoEngine::releaseAll() {}

#else

#include <dlfcn.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>

#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {

using GetProvidersFn = Qnn_ErrorHandle_t (*)(const QnnInterface_t***, uint32_t*);

constexpr double kInv255 = 1.0 / 255.0;
constexpr double kInv65535 = 1.0 / 65535.0;

inline uint8_t clampU8(long long value) {
    if (value <= 0) return 0u;
    if (value >= 255) return 255u;
    return static_cast<uint8_t>(value);
}

inline uint16_t clampU16(long long value) {
    if (value <= 0) return 0u;
    if (value >= 65535) return 65535u;
    return static_cast<uint16_t>(value);
}

inline double resolveSafeScale(float scale, bool is16Bit) {
    if (std::isfinite(scale) && scale > 0.0f) {
        return static_cast<double>(scale);
    }
    return is16Bit ? kInv65535 : kInv255;
}

inline uint8_t quantizeToU8(double realVal, double scale, int32_t offset) {
    const double q = std::clamp(realVal / scale - static_cast<double>(offset), 0.0, 255.0);
    return clampU8(std::llround(q));
}

inline uint16_t quantizeToU16(double realVal, double scale, int32_t offset) {
    const double q = std::clamp(realVal / scale - static_cast<double>(offset), 0.0, 65535.0);
    return clampU16(std::llround(q));
}

// Fast IEEE-754 float32 -> float16 converter (bit-exact for normal/zero values)
inline uint16_t floatToHalf(float value) {
#if defined(__aarch64__) && defined(__ARM_FP16_FORMAT_IEEE)
    __fp16 h = static_cast<__fp16>(value);
    uint16_t bits = 0;
    std::memcpy(&bits, &h, sizeof(bits));
    return bits;
#else
    uint32_t x = 0;
    std::memcpy(&x, &value, sizeof(x));
    const uint32_t sign = (x >> 16) & 0x8000u;
    int32_t exp = static_cast<int32_t>((x >> 23) & 0xFFu) - 127 + 15;
    uint32_t mant = x & 0x007FFFFFu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x00800000u;
        const uint32_t shift = static_cast<uint32_t>(14 - exp);
        return static_cast<uint16_t>(sign | (mant >> shift));
    }
    if (exp >= 31) {
        return static_cast<uint16_t>(sign | 0x7BFFu);
    }
    return static_cast<uint16_t>(sign | (static_cast<uint32_t>(exp) << 10) | (mant >> 13));
#endif
}

inline void rgbaToRgb(const uint8_t* src, uint8_t* dst, size_t pixelCount) {
    size_t i = 0;
#if defined(__aarch64__)
    for (; i + 16 <= pixelCount; i += 16) {
        uint8x16x4_t rgba = vld4q_u8(src + i * 4);
        uint8x16x3_t rgb;
        rgb.val[0] = rgba.val[0];
        rgb.val[1] = rgba.val[1];
        rgb.val[2] = rgba.val[2];
        vst3q_u8(dst + i * 3, rgb);
    }
#endif
    for (; i < pixelCount; ++i) {
        dst[i * 3 + 0] = src[i * 4 + 0];
        dst[i * 3 + 1] = src[i * 4 + 1];
        dst[i * 3 + 2] = src[i * 4 + 2];
    }
}

inline void rgbToRgba(const uint8_t* src, uint8_t* dst, size_t pixelCount) {
    size_t i = 0;
#if defined(__aarch64__)
    const uint8x16_t alpha = vdupq_n_u8(255);
    for (; i + 16 <= pixelCount; i += 16) {
        uint8x16x3_t rgb = vld3q_u8(src + i * 3);
        uint8x16x4_t rgba;
        rgba.val[0] = rgb.val[0];
        rgba.val[1] = rgb.val[1];
        rgba.val[2] = rgb.val[2];
        rgba.val[3] = alpha;
        vst4q_u8(dst + i * 4, rgba);
    }
#endif
    for (; i < pixelCount; ++i) {
        dst[i * 4 + 0] = src[i * 3 + 0];
        dst[i * 4 + 1] = src[i * 3 + 1];
        dst[i * 4 + 2] = src[i * 3 + 2];
        dst[i * 4 + 3] = 255;
    }
}

// Compute mean absolute difference [0..1] between prev & curr RGBA frames (subsampled by 4 for <0.03ms cost!)
inline float computeFrameSad(const uint8_t* prevRgba, const uint8_t* currRgba, size_t pixelCount) {
    uint64_t sum = 0;
    size_t samples = 0;
    for (size_t i = 0; i < pixelCount; i += 4) {
        const size_t off = i * 4;
        sum += static_cast<uint64_t>(std::abs(int(currRgba[off + 0]) - int(prevRgba[off + 0])));
        sum += static_cast<uint64_t>(std::abs(int(currRgba[off + 1]) - int(prevRgba[off + 1])));
        sum += static_cast<uint64_t>(std::abs(int(currRgba[off + 2]) - int(prevRgba[off + 2])));
        samples += 3;
    }
    if (samples == 0) return 0.0f;
    return static_cast<float>(sum) / (static_cast<float>(samples) * 255.0f);
}

}  // namespace

QnnVideoEngine& QnnVideoEngine::instance() {
    static QnnVideoEngine engine;
    return engine;
}

void QnnVideoEngine::setErrorLocked(const std::string& msg) {
    lastError_ = msg;
    LOGE("%s", msg.c_str());
}

std::string QnnVideoEngine::lastError() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return lastError_;
}

bool QnnVideoEngine::isRuntimeAvailable() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return runtimeReady_;
}

bool QnnVideoEngine::ensureRuntime(const char* nativeLibDir) {
    std::lock_guard<std::mutex> lock(mutex_);
    return initRuntimeLocked(nativeLibDir);
}

bool QnnVideoEngine::initRuntimeLocked(const char* nativeLibDir) {
    if (runtimeReady_) return true;
    if (runtimeFailed_) return false;

    const std::string libDir = nativeLibDir ? nativeLibDir : "";
    const std::string adspPath =
        libDir + ";/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp";
    setenv("ADSP_LIBRARY_PATH", adspPath.c_str(), 1);
    LOGI("ADSP_LIBRARY_PATH=%s", adspPath.c_str());

    // Pre-warm vendor CDSP FastRPC transport library (requires <uses-native-library> in manifest)
    void* cdsp = dlopen("libcdsprpc.so", RTLD_NOW | RTLD_GLOBAL);
    if (cdsp) {
        LOGI("libcdsprpc.so loaded successfully");
    } else {
        LOGW("libcdsprpc.so dlopen note: %s", dlerror() ? dlerror() : "unavailable");
    }

    qnnLib_ = dlopen("libQnnHtp.so", RTLD_NOW | RTLD_GLOBAL);
    if (!qnnLib_ && !libDir.empty()) {
        const std::string fullPath = libDir + "/libQnnHtp.so";
        qnnLib_ = dlopen(fullPath.c_str(), RTLD_NOW | RTLD_GLOBAL);
    }
    if (!qnnLib_) {
        runtimeFailed_ = true;
        setErrorLocked(std::string("libQnnHtp.so load failed: ") + (dlerror() ? dlerror() : "unknown"));
        return false;
    }

    auto getProviders = reinterpret_cast<GetProvidersFn>(dlsym(qnnLib_, "QnnInterface_getProviders"));
    if (!getProviders) {
        runtimeFailed_ = true;
        setErrorLocked("QnnInterface_getProviders symbol missing");
        return false;
    }

    const QnnInterface_t** providers = nullptr;
    uint32_t count = 0;
    if (getProviders(&providers, &count) != QNN_SUCCESS || !providers || count == 0) {
        runtimeFailed_ = true;
        setErrorLocked("No QNN HTP interface provider available");
        return false;
    }
    api_ = providers[0];

    const auto backendStatus = api_->QNN_INTERFACE_VER_NAME.backendCreate(nullptr, nullptr, &backend_);
    if (backendStatus != QNN_SUCCESS || !backend_) {
        runtimeFailed_ = true;
        setErrorLocked("QNN backendCreate failed: " + std::to_string(static_cast<int>(backendStatus)));
        return false;
    }

    // On-device Android HTP uses default config (auto-detects local SM8650 HTP v75)
    const auto devStatus = api_->QNN_INTERFACE_VER_NAME.deviceCreate(nullptr, nullptr, &device_);
    if (devStatus != QNN_SUCCESS || !device_) {
        runtimeFailed_ = true;
        setErrorLocked("QNN deviceCreate failed: " + std::to_string(static_cast<int>(devStatus)));
        return false;
    }
    LOGI("QNN deviceCreate succeeded");

    // Acquire HTP Performance Infrastructure for Burst power mode voting
    if (api_->QNN_INTERFACE_VER_NAME.deviceGetInfrastructure) {
        QnnDevice_Infrastructure_t infraPtr = nullptr;
        const auto infraRc = api_->QNN_INTERFACE_VER_NAME.deviceGetInfrastructure(&infraPtr);
        if (infraRc == QNN_SUCCESS && infraPtr) {
            auto* htpInfra = reinterpret_cast<QnnHtpDevice_Infrastructure_t*>(infraPtr);
            if (htpInfra->infraType == QNN_HTP_DEVICE_INFRASTRUCTURE_TYPE_PERF) {
                perfInfra_ = htpInfra->perfInfra;
                if (perfInfra_.createPowerConfigId &&
                    perfInfra_.createPowerConfigId(0, 0, &powerConfigId_) == QNN_SUCCESS) {
                    hasPerfInfra_ = true;
                    LOGI("HTP PerfInfrastructure ready (powerConfigId=%u)", powerConfigId_);
                }
            }
        } else {
            LOGW("deviceGetInfrastructure returned %d", static_cast<int>(infraRc));
        }
    }

    runtimeReady_ = true;
    lastError_.clear();
    LOGI("QNN HTP v75 runtime initialized successfully");
    return true;
}

void QnnVideoEngine::applyPowerLocked(bool burst) {
    if (!hasPerfInfra_ || !perfInfra_.setPowerConfig) return;
    if (burst == burstActive_) return;

    QnnHtpPerfInfrastructure_PowerConfig_t dcvsCfg = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIG_INIT;
    dcvsCfg.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_DCVS_V3;
    dcvsCfg.dcvsV3Config.contextId = powerConfigId_;
    dcvsCfg.dcvsV3Config.setDcvsEnable = 1;
    dcvsCfg.dcvsV3Config.dcvsEnable = burst ? 0 : 1;
    dcvsCfg.dcvsV3Config.powerMode = burst
        ? QNN_HTP_PERF_INFRASTRUCTURE_POWERMODE_PERFORMANCE_MODE
        : QNN_HTP_PERF_INFRASTRUCTURE_POWERMODE_ADJUST_UP_DOWN;
    dcvsCfg.dcvsV3Config.setSleepLatency = 1;
    dcvsCfg.dcvsV3Config.sleepLatency = burst ? 40 : 1000;
    dcvsCfg.dcvsV3Config.setSleepDisable = 1;
    dcvsCfg.dcvsV3Config.sleepDisable = burst ? 1 : 0;
    dcvsCfg.dcvsV3Config.setBusParams = 1;
    dcvsCfg.dcvsV3Config.busVoltageCornerMin =
        burst ? DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER : DCVS_VOLTAGE_VCORNER_MIN_VOLTAGE_CORNER;
    dcvsCfg.dcvsV3Config.busVoltageCornerTarget =
        burst ? DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER : DCVS_VOLTAGE_VCORNER_NOM;
    dcvsCfg.dcvsV3Config.busVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;
    dcvsCfg.dcvsV3Config.setCoreParams = 1;
    dcvsCfg.dcvsV3Config.coreVoltageCornerMin =
        burst ? DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER : DCVS_VOLTAGE_VCORNER_MIN_VOLTAGE_CORNER;
    dcvsCfg.dcvsV3Config.coreVoltageCornerTarget =
        burst ? DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER : DCVS_VOLTAGE_VCORNER_NOM;
    dcvsCfg.dcvsV3Config.coreVoltageCornerMax = DCVS_VOLTAGE_VCORNER_MAX_VOLTAGE_CORNER;

    QnnHtpPerfInfrastructure_PowerConfig_t rpcCfg = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIG_INIT;
    rpcCfg.option = QNN_HTP_PERF_INFRASTRUCTURE_POWER_CONFIGOPTION_RPC_CONTROL_LATENCY;
    rpcCfg.rpcControlLatencyConfig = burst ? 100 : 1000;

    const QnnHtpPerfInfrastructure_PowerConfig_t* configs[] = {&dcvsCfg, &rpcCfg, nullptr};
    const auto rc = perfInfra_.setPowerConfig(powerConfigId_, configs);
    if (rc == QNN_SUCCESS) {
        burstActive_ = burst;
        LOGI("HTP power profile set to %s", burst ? "BURST" : "BALANCED");
    } else {
        LOGW("HTP setPowerConfig(%s) returned %d", burst ? "BURST" : "BALANCED", static_cast<int>(rc));
    }
}

void QnnVideoEngine::setPowerBurst(bool burst) {
    std::lock_guard<std::mutex> lock(mutex_);
    applyPowerLocked(burst);
}

bool QnnVideoEngine::loadSlotLocked(GraphSlot& slot, AAssetManager* assets, const NpuModelConfig& cfg) {
    const double safeInScale = resolveSafeScale(cfg.inScale, cfg.is16Bit);
    const double safeOutScale = resolveSafeScale(cfg.outScale, cfg.is16Bit);
    const float resolvedInScale = static_cast<float>(safeInScale);
    const float resolvedOutScale = static_cast<float>(safeOutScale);

    if (slot.loaded &&
        slot.cfg.assetPath == cfg.assetPath &&
        slot.cfg.graphName == cfg.graphName &&
        slot.cfg.inHeight == cfg.inHeight &&
        slot.cfg.inWidth == cfg.inWidth &&
        slot.cfg.inChannels == cfg.inChannels &&
        slot.cfg.outHeight == cfg.outHeight &&
        slot.cfg.outWidth == cfg.outWidth &&
        slot.cfg.outChannels == cfg.outChannels &&
        slot.cfg.inTensorId == cfg.inTensorId &&
        slot.cfg.outTensorId == cfg.outTensorId &&
        slot.cfg.is16Bit == cfg.is16Bit &&
        slot.cfg.inScale == resolvedInScale &&
        slot.cfg.inOffset == cfg.inOffset &&
        slot.cfg.outScale == resolvedOutScale &&
        slot.cfg.outOffset == cfg.outOffset) {
        return true;
    }
    unloadSlotLocked(slot);

    if (cfg.inHeight == 0 || cfg.inWidth == 0 || cfg.inChannels == 0 ||
        cfg.outHeight == 0 || cfg.outWidth == 0 || cfg.outChannels == 0) {
        setErrorLocked("Invalid zero tensor dimension for " + cfg.assetPath);
        return false;
    }

    if (!assets) {
        setErrorLocked("AssetManager is null");
        return false;
    }

    AAsset* asset = AAssetManager_open(assets, cfg.assetPath.c_str(), AASSET_MODE_BUFFER);
    if (!asset) {
        setErrorLocked("Model asset not found: " + cfg.assetPath);
        return false;
    }
    const size_t binSize = static_cast<size_t>(AAsset_getLength(asset));
    const void* mapped = AAsset_getBuffer(asset);
    std::vector<uint8_t> fallbackBuf;
    const void* binPtr = mapped;
    if (!binPtr) {
        fallbackBuf.resize(binSize);
        const int64_t rd = AAsset_read(asset, fallbackBuf.data(), binSize);
        if (rd != static_cast<int64_t>(binSize)) {
            AAsset_close(asset);
            setErrorLocked("Failed reading model asset: " + cfg.assetPath);
            return false;
        }
        binPtr = fallbackBuf.data();
    }

    const auto ctxStatus = api_->QNN_INTERFACE_VER_NAME.contextCreateFromBinary(
        backend_, device_, nullptr, binPtr, binSize, &slot.context, nullptr);
    AAsset_close(asset);

    if (ctxStatus != QNN_SUCCESS || !slot.context) {
        setErrorLocked("contextCreateFromBinary failed (" + std::to_string(static_cast<int>(ctxStatus)) +
                       ") for " + cfg.assetPath);
        return false;
    }

    const auto graphStatus = api_->QNN_INTERFACE_VER_NAME.graphRetrieve(
        slot.context, cfg.graphName.c_str(), &slot.graph);
    if (graphStatus != QNN_SUCCESS || !slot.graph) {
        api_->QNN_INTERFACE_VER_NAME.contextFree(slot.context, nullptr);
        slot.context = nullptr;
        setErrorLocked("graphRetrieve failed (" + std::to_string(static_cast<int>(graphStatus)) +
                       ") for graph " + cfg.graphName);
        return false;
    }

    slot.cfg = cfg;
    slot.cfg.inScale = resolvedInScale;
    slot.cfg.outScale = resolvedOutScale;
    slot.inDims[0] = 1;
    slot.inDims[1] = cfg.inHeight;
    slot.inDims[2] = cfg.inWidth;
    slot.inDims[3] = cfg.inChannels;

    slot.outDims[0] = 1;
    slot.outDims[1] = cfg.outHeight;
    slot.outDims[2] = cfg.outWidth;
    slot.outDims[3] = cfg.outChannels;

    const size_t elemBytes = cfg.is16Bit ? sizeof(uint16_t) : sizeof(uint8_t);
    const size_t inBytes = static_cast<size_t>(cfg.inHeight) * cfg.inWidth * cfg.inChannels * elemBytes;
    const size_t outBytes = static_cast<size_t>(cfg.outHeight) * cfg.outWidth * cfg.outChannels * elemBytes;
    slot.inBuf.assign(inBytes, 0);
    slot.outBuf.assign(outBytes, 0);

    // Precompute exact 256-entry per-model quantization LUTs once at load time
    bool directIn8 = !slot.cfg.is16Bit && slot.cfg.inOffset == 0 &&
                     std::fabs(safeInScale - kInv255) < 1e-6;
    bool directOut8 = !slot.cfg.is16Bit && slot.cfg.outOffset == 0 &&
                      std::fabs(safeOutScale - kInv255) < 1e-6;
    for (int v = 0; v < 256; ++v) {
        const double norm = static_cast<double>(v) * kInv255;
        slot.inLut8[v] = quantizeToU8(norm, safeInScale, slot.cfg.inOffset);
        slot.inLut16[v] = quantizeToU16(norm, safeInScale, slot.cfg.inOffset);
        if (slot.inLut8[v] != static_cast<uint8_t>(v)) {
            directIn8 = false;
        }

        const double outReal = static_cast<double>(v + slot.cfg.outOffset) * safeOutScale;
        slot.outLut8[v] = clampU8(std::llround(std::clamp(outReal, 0.0, 1.0) * 255.0));
        if (slot.outLut8[v] != static_cast<uint8_t>(v)) {
            directOut8 = false;
        }
    }
    slot.useDirectU8In = directIn8;
    slot.useDirectU8Out = directOut8;

    const Qnn_DataType_t dtype = cfg.is16Bit ? QNN_DATATYPE_UFIXED_POINT_16 : QNN_DATATYPE_UFIXED_POINT_8;

    slot.inTensor = QNN_TENSOR_INIT;
    slot.inTensor.version = QNN_TENSOR_VERSION_2;
    slot.inTensor.v2.id = cfg.inTensorId;
    slot.inTensor.v2.name = "input";
    slot.inTensor.v2.type = QNN_TENSOR_TYPE_APP_WRITE;
    slot.inTensor.v2.dataFormat = QNN_TENSOR_DATA_FORMAT_FLAT_BUFFER;
    slot.inTensor.v2.dataType = dtype;
    slot.inTensor.v2.quantizeParams.encodingDefinition = QNN_DEFINITION_DEFINED;
    slot.inTensor.v2.quantizeParams.quantizationEncoding = QNN_QUANTIZATION_ENCODING_SCALE_OFFSET;
    slot.inTensor.v2.quantizeParams.scaleOffsetEncoding.scale = slot.cfg.inScale;
    slot.inTensor.v2.quantizeParams.scaleOffsetEncoding.offset = slot.cfg.inOffset;
    slot.inTensor.v2.memType = QNN_TENSORMEMTYPE_RAW;
    slot.inTensor.v2.rank = 4;
    slot.inTensor.v2.dimensions = slot.inDims;
    slot.inTensor.v2.clientBuf.data = slot.inBuf.data();
    slot.inTensor.v2.clientBuf.dataSize = static_cast<uint32_t>(slot.inBuf.size());

    slot.outTensor = QNN_TENSOR_INIT;
    slot.outTensor.version = QNN_TENSOR_VERSION_2;
    slot.outTensor.v2.id = cfg.outTensorId;
    slot.outTensor.v2.name = "output";
    slot.outTensor.v2.type = QNN_TENSOR_TYPE_APP_READ;
    slot.outTensor.v2.dataFormat = QNN_TENSOR_DATA_FORMAT_FLAT_BUFFER;
    slot.outTensor.v2.dataType = dtype;
    slot.outTensor.v2.quantizeParams.encodingDefinition = QNN_DEFINITION_DEFINED;
    slot.outTensor.v2.quantizeParams.quantizationEncoding = QNN_QUANTIZATION_ENCODING_SCALE_OFFSET;
    slot.outTensor.v2.quantizeParams.scaleOffsetEncoding.scale = slot.cfg.outScale;
    slot.outTensor.v2.quantizeParams.scaleOffsetEncoding.offset = slot.cfg.outOffset;
    slot.outTensor.v2.memType = QNN_TENSORMEMTYPE_RAW;
    slot.outTensor.v2.rank = 4;
    slot.outTensor.v2.dimensions = slot.outDims;
    slot.outTensor.v2.clientBuf.data = slot.outBuf.data();
    slot.outTensor.v2.clientBuf.dataSize = static_cast<uint32_t>(slot.outBuf.size());

    slot.loaded = true;
    lastError_.clear();
    LOGI("Loaded QNN model %s (graph=%s, %ux%ux%u -> %ux%ux%u, %s, inQ=[%.7g,%d], outQ=[%.7g,%d])",
         cfg.assetPath.c_str(), cfg.graphName.c_str(),
         cfg.inWidth, cfg.inHeight, cfg.inChannels,
         cfg.outWidth, cfg.outHeight, cfg.outChannels,
         cfg.is16Bit ? "W8A16" : "W8A8",
         slot.cfg.inScale, slot.cfg.inOffset,
         slot.cfg.outScale, slot.cfg.outOffset);
    return true;
}

void QnnVideoEngine::unloadSlotLocked(GraphSlot& slot) {
    if (api_ && slot.context) {
        api_->QNN_INTERFACE_VER_NAME.contextFree(slot.context, nullptr);
    }
    slot.context = nullptr;
    slot.graph = nullptr;
    slot.inBuf.clear();
    slot.outBuf.clear();
    slot.useDirectU8In = true;
    slot.useDirectU8Out = true;
    slot.loaded = false;
    slot.cfg = NpuModelConfig{};
}

bool QnnVideoEngine::loadSrModel(AAssetManager* assets, const char* nativeLibDir, const NpuModelConfig& cfg) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!initRuntimeLocked(nativeLibDir)) return false;
    const bool ok = loadSlotLocked(srSlot_, assets, cfg);
    if (ok) applyPowerLocked(true);
    return ok;
}

void QnnVideoEngine::unloadSrModel() {
    std::lock_guard<std::mutex> lock(mutex_);
    unloadSlotLocked(srSlot_);
    lastSrTimeMs_ = -1.0f;
    if (!srSlot_.loaded && !vfiSlot_.loaded) {
        applyPowerLocked(false);
    }
}

bool QnnVideoEngine::loadVfiModel(AAssetManager* assets, const char* nativeLibDir, const NpuModelConfig& cfg) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (cfg.inChannels != 6 && cfg.inChannels != 7) {
        setErrorLocked("Unsupported VFI input channel count: " + std::to_string(cfg.inChannels));
        return false;
    }
    if (!initRuntimeLocked(nativeLibDir)) return false;
    const bool ok = loadSlotLocked(vfiSlot_, assets, cfg);
    if (ok) applyPowerLocked(true);
    return ok;
}

void QnnVideoEngine::unloadVfiModel() {
    std::lock_guard<std::mutex> lock(mutex_);
    unloadSlotLocked(vfiSlot_);
    lastVfiTimeMs_ = -1.0f;
    if (!srSlot_.loaded && !vfiSlot_.loaded) {
        applyPowerLocked(false);
    }
}

bool QnnVideoEngine::runSrRgba(const uint8_t* inRgba, uint8_t* outRgba) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!runtimeReady_ || !srSlot_.loaded || !inRgba || !outRgba) return false;
    if (srSlot_.cfg.inChannels != 3 || srSlot_.cfg.outChannels != 3) {
        setErrorLocked("SR slot expects 3-channel input/output");
        return false;
    }

    const size_t inPixels = static_cast<size_t>(srSlot_.cfg.inWidth) * srSlot_.cfg.inHeight;
    const size_t outPixels = static_cast<size_t>(srSlot_.cfg.outWidth) * srSlot_.cfg.outHeight;

    const auto t0 = std::chrono::steady_clock::now();
    if (srSlot_.useDirectU8In) {
        rgbaToRgb(inRgba, srSlot_.inBuf.data(), inPixels);
    } else if (srSlot_.cfg.is16Bit) {
        const uint16_t* lut = srSlot_.inLut16;
        auto* dst = reinterpret_cast<uint16_t*>(srSlot_.inBuf.data());
        for (size_t i = 0; i < inPixels; ++i) {
            const size_t s = i * 4;
            const size_t d = i * 3;
            dst[d + 0] = lut[inRgba[s + 0]];
            dst[d + 1] = lut[inRgba[s + 1]];
            dst[d + 2] = lut[inRgba[s + 2]];
        }
    } else {
        const uint8_t* lut = srSlot_.inLut8;
        uint8_t* dst = srSlot_.inBuf.data();
        for (size_t i = 0; i < inPixels; ++i) {
            const size_t s = i * 4;
            const size_t d = i * 3;
            dst[d + 0] = lut[inRgba[s + 0]];
            dst[d + 1] = lut[inRgba[s + 1]];
            dst[d + 2] = lut[inRgba[s + 2]];
        }
    }

    const auto rc = api_->QNN_INTERFACE_VER_NAME.graphExecute(
        srSlot_.graph, &srSlot_.inTensor, 1, &srSlot_.outTensor, 1, nullptr, nullptr);
    if (rc != QNN_SUCCESS) {
        setErrorLocked("SR graphExecute failed: " + std::to_string(static_cast<int>(rc)));
        return false;
    }

    if (srSlot_.useDirectU8Out) {
        rgbToRgba(srSlot_.outBuf.data(), outRgba, outPixels);
    } else if (srSlot_.cfg.is16Bit) {
        const auto* src = reinterpret_cast<const uint16_t*>(srSlot_.outBuf.data());
        const float outScale255 = srSlot_.cfg.outScale * 255.0f;
        const int32_t outOffset = srSlot_.cfg.outOffset;
        for (size_t i = 0; i < outPixels; ++i) {
            const size_t s = i * 3;
            const size_t d = i * 4;
            outRgba[d + 0] = static_cast<uint8_t>(std::clamp(static_cast<float>(static_cast<int32_t>(src[s + 0]) + outOffset) * outScale255, 0.0f, 255.0f) + 0.5f);
            outRgba[d + 1] = static_cast<uint8_t>(std::clamp(static_cast<float>(static_cast<int32_t>(src[s + 1]) + outOffset) * outScale255, 0.0f, 255.0f) + 0.5f);
            outRgba[d + 2] = static_cast<uint8_t>(std::clamp(static_cast<float>(static_cast<int32_t>(src[s + 2]) + outOffset) * outScale255, 0.0f, 255.0f) + 0.5f);
            outRgba[d + 3] = 255;
        }
    } else {
        const uint8_t* lut = srSlot_.outLut8;
        const uint8_t* src = srSlot_.outBuf.data();
        for (size_t i = 0; i < outPixels; ++i) {
            const size_t s = i * 3;
            const size_t d = i * 4;
            outRgba[d + 0] = lut[src[s + 0]];
            outRgba[d + 1] = lut[src[s + 1]];
            outRgba[d + 2] = lut[src[s + 2]];
            outRgba[d + 3] = 255;
        }
    }

    const auto t1 = std::chrono::steady_clock::now();
    lastSrTimeMs_ = std::chrono::duration<float, std::milli>(t1 - t0).count();
    return true;
}

VfiRunStatus QnnVideoEngine::runVfiRgba(
    const uint8_t* prevRgba,
    const uint8_t* currRgba,
    float timestep,
    uint16_t* outFlowHalf4,
    uint8_t* outMaskU8
) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!runtimeReady_ || !vfiSlot_.loaded || !prevRgba || !currRgba || !outFlowHalf4 || !outMaskU8) {
        return VfiRunStatus::ERROR;
    }

    const uint32_t inC = vfiSlot_.cfg.inChannels;
    if (inC != 6 && inC != 7) {
        setErrorLocked("Unsupported VFI input channel count: " + std::to_string(inC));
        return VfiRunStatus::ERROR;
    }
    if (vfiSlot_.cfg.outChannels != 5) {
        setErrorLocked("Unsupported VFI output channel count: " + std::to_string(vfiSlot_.cfg.outChannels));
        return VfiRunStatus::ERROR;
    }

    const uint32_t w = vfiSlot_.cfg.inWidth;
    const uint32_t h = vfiSlot_.cfg.inHeight;
    const size_t pixels = static_cast<size_t>(w) * h;

    // Clamp timestep to [0.01, 0.99] (safe fallback to 0.5 on non-finite input)
    const float t = std::isfinite(timestep) ? std::clamp(timestep, 0.01f, 0.99f) : 0.5f;

    // Fast scene-cut & frozen-frame gate (<0.03 ms)
    const float sad = computeFrameSad(prevRgba, currRgba, pixels);
    if (sad > 0.28f || sad < 0.0008f) {
        return VfiRunStatus::SKIPPED_STILL_OR_CUT;
    }

    const auto t0 = std::chrono::steady_clock::now();

    // Pack NHWC:
    //   6-ch: [prev_r, prev_g, prev_b, curr_r, curr_g, curr_b]
    //   7-ch: [prev_r, prev_g, prev_b, curr_r, curr_g, curr_b, timestep]
    if (vfiSlot_.cfg.is16Bit) {
        const uint16_t* lut = vfiSlot_.inLut16;
        auto* dst = reinterpret_cast<uint16_t*>(vfiSlot_.inBuf.data());
        if (inC == 7) {
            const double safeInScale = resolveSafeScale(vfiSlot_.cfg.inScale, true);
            const uint16_t tq = quantizeToU16(static_cast<double>(t), safeInScale, vfiSlot_.cfg.inOffset);
            for (size_t i = 0; i < pixels; ++i) {
                const size_t s = i * 4;
                const size_t d = i * 7;
                dst[d + 0] = lut[prevRgba[s + 0]];
                dst[d + 1] = lut[prevRgba[s + 1]];
                dst[d + 2] = lut[prevRgba[s + 2]];
                dst[d + 3] = lut[currRgba[s + 0]];
                dst[d + 4] = lut[currRgba[s + 1]];
                dst[d + 5] = lut[currRgba[s + 2]];
                dst[d + 6] = tq;
            }
        } else {
            for (size_t i = 0; i < pixels; ++i) {
                const size_t s = i * 4;
                const size_t d = i * 6;
                dst[d + 0] = lut[prevRgba[s + 0]];
                dst[d + 1] = lut[prevRgba[s + 1]];
                dst[d + 2] = lut[prevRgba[s + 2]];
                dst[d + 3] = lut[currRgba[s + 0]];
                dst[d + 4] = lut[currRgba[s + 1]];
                dst[d + 5] = lut[currRgba[s + 2]];
            }
        }
    } else {
        uint8_t* dst = vfiSlot_.inBuf.data();
        if (inC == 7) {
            const double safeInScale = resolveSafeScale(vfiSlot_.cfg.inScale, false);
            const uint8_t tq = quantizeToU8(static_cast<double>(t), safeInScale, vfiSlot_.cfg.inOffset);
            if (vfiSlot_.useDirectU8In) {
                for (size_t i = 0; i < pixels; ++i) {
                    const size_t s = i * 4;
                    const size_t d = i * 7;
                    dst[d + 0] = prevRgba[s + 0];
                    dst[d + 1] = prevRgba[s + 1];
                    dst[d + 2] = prevRgba[s + 2];
                    dst[d + 3] = currRgba[s + 0];
                    dst[d + 4] = currRgba[s + 1];
                    dst[d + 5] = currRgba[s + 2];
                    dst[d + 6] = tq;
                }
            } else {
                const uint8_t* lut = vfiSlot_.inLut8;
                for (size_t i = 0; i < pixels; ++i) {
                    const size_t s = i * 4;
                    const size_t d = i * 7;
                    dst[d + 0] = lut[prevRgba[s + 0]];
                    dst[d + 1] = lut[prevRgba[s + 1]];
                    dst[d + 2] = lut[prevRgba[s + 2]];
                    dst[d + 3] = lut[currRgba[s + 0]];
                    dst[d + 4] = lut[currRgba[s + 1]];
                    dst[d + 5] = lut[currRgba[s + 2]];
                    dst[d + 6] = tq;
                }
            }
        } else {
            if (vfiSlot_.useDirectU8In) {
                for (size_t i = 0; i < pixels; ++i) {
                    const size_t s = i * 4;
                    const size_t d = i * 6;
                    dst[d + 0] = prevRgba[s + 0];
                    dst[d + 1] = prevRgba[s + 1];
                    dst[d + 2] = prevRgba[s + 2];
                    dst[d + 3] = currRgba[s + 0];
                    dst[d + 4] = currRgba[s + 1];
                    dst[d + 5] = currRgba[s + 2];
                }
            } else {
                const uint8_t* lut = vfiSlot_.inLut8;
                for (size_t i = 0; i < pixels; ++i) {
                    const size_t s = i * 4;
                    const size_t d = i * 6;
                    dst[d + 0] = lut[prevRgba[s + 0]];
                    dst[d + 1] = lut[prevRgba[s + 1]];
                    dst[d + 2] = lut[prevRgba[s + 2]];
                    dst[d + 3] = lut[currRgba[s + 0]];
                    dst[d + 4] = lut[currRgba[s + 1]];
                    dst[d + 5] = lut[currRgba[s + 2]];
                }
            }
        }
    }

    const auto rc = api_->QNN_INTERFACE_VER_NAME.graphExecute(
        vfiSlot_.graph, &vfiSlot_.inTensor, 1, &vfiSlot_.outTensor, 1, nullptr, nullptr);
    if (rc != QNN_SUCCESS) {
        setErrorLocked("VFI graphExecute failed: " + std::to_string(static_cast<int>(rc)));
        return VfiRunStatus::ERROR;
    }

    // Dequantize [H, W, 5] -> normalized UV flow (du0, dv0, du1, dv1) as FP16 + mask as U8
    const float scale = vfiSlot_.cfg.outScale;
    const int32_t offset = vfiSlot_.cfg.outOffset;
    const float invW = 1.0f / static_cast<float>(w > 1 ? w - 1 : 1);
    const float invH = 1.0f / static_cast<float>(h > 1 ? h - 1 : 1);
    const float scaleX = scale * invW;
    const float scaleY = scale * invH;

    if (vfiSlot_.cfg.is16Bit) {
        const auto* src = reinterpret_cast<const uint16_t*>(vfiSlot_.outBuf.data());
        for (size_t i = 0; i < pixels; ++i) {
            const size_t s = i * 5;
            const size_t f = i * 4;
            outFlowHalf4[f + 0] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 0]) + offset) * scaleX);
            outFlowHalf4[f + 1] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 1]) + offset) * scaleY);
            outFlowHalf4[f + 2] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 2]) + offset) * scaleX);
            outFlowHalf4[f + 3] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 3]) + offset) * scaleY);
            const float m = std::clamp(static_cast<float>(static_cast<int32_t>(src[s + 4]) + offset) * scale, 0.0f, 1.0f);
            outMaskU8[i] = static_cast<uint8_t>(m * 255.0f + 0.5f);
        }
    } else {
        const uint8_t* src = vfiSlot_.outBuf.data();
        for (size_t i = 0; i < pixels; ++i) {
            const size_t s = i * 5;
            const size_t f = i * 4;
            outFlowHalf4[f + 0] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 0]) + offset) * scaleX);
            outFlowHalf4[f + 1] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 1]) + offset) * scaleY);
            outFlowHalf4[f + 2] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 2]) + offset) * scaleX);
            outFlowHalf4[f + 3] = floatToHalf(static_cast<float>(static_cast<int32_t>(src[s + 3]) + offset) * scaleY);
            const float m = std::clamp(static_cast<float>(static_cast<int32_t>(src[s + 4]) + offset) * scale, 0.0f, 1.0f);
            outMaskU8[i] = static_cast<uint8_t>(m * 255.0f + 0.5f);
        }
    }

    const auto t1 = std::chrono::steady_clock::now();
    lastVfiTimeMs_ = std::chrono::duration<float, std::milli>(t1 - t0).count();
    return VfiRunStatus::OK;
}

void QnnVideoEngine::releaseAll() {
    std::lock_guard<std::mutex> lock(mutex_);
    unloadSlotLocked(srSlot_);
    unloadSlotLocked(vfiSlot_);
    if (hasPerfInfra_) {
        applyPowerLocked(false);
        if (perfInfra_.destroyPowerConfigId) {
            perfInfra_.destroyPowerConfigId(powerConfigId_);
        }
        hasPerfInfra_ = false;
        powerConfigId_ = 0;
    }
    if (api_ && device_) {
        api_->QNN_INTERFACE_VER_NAME.deviceFree(device_);
    }
    if (api_ && backend_) {
        api_->QNN_INTERFACE_VER_NAME.backendFree(backend_);
    }
    device_ = nullptr;
    backend_ = nullptr;
    api_ = nullptr;
    if (qnnLib_) {
        dlclose(qnnLib_);
        qnnLib_ = nullptr;
    }
    runtimeReady_ = false;
    runtimeFailed_ = false;
    lastSrTimeMs_ = -1.0f;
    lastVfiTimeMs_ = -1.0f;
}

#endif  // TAGPLAYER_HAS_QNN_SDK
