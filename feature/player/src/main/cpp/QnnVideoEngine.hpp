#pragma once

#include <android/asset_manager.h>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#ifndef TAGPLAYER_HAS_QNN_SDK
#define TAGPLAYER_HAS_QNN_SDK 1
#endif

#if TAGPLAYER_HAS_QNN_SDK
#include "QNN/QnnInterface.h"
#include "QNN/HTP/QnnHtpDevice.h"
#include "QNN/HTP/QnnHtpPerfInfrastructure.h"
#endif

struct NpuModelConfig {
    std::string assetPath;
    std::string graphName;
    uint32_t inHeight = 0;
    uint32_t inWidth = 0;
    uint32_t inChannels = 3;
    uint32_t outHeight = 0;
    uint32_t outWidth = 0;
    uint32_t outChannels = 3;
    uint32_t inTensorId = 1;
    uint32_t outTensorId = 46;
    bool is16Bit = false;
    float inScale = 0.003921568859368563f;
    int32_t inOffset = 0;
    float outScale = 0.003921568859368563f;
    int32_t outOffset = 0;
};

enum class VfiRunStatus : int32_t {
    ERROR = 0,
    OK = 1,
    SKIPPED_STILL_OR_CUT = 2,
};

class QnnVideoEngine {
public:
    static QnnVideoEngine& instance();

    bool ensureRuntime(const char* nativeLibDir);
    bool isRuntimeAvailable() const;

    bool loadSrModel(AAssetManager* assets, const char* nativeLibDir, const NpuModelConfig& cfg);
    void unloadSrModel();

    bool loadVfiModel(AAssetManager* assets, const char* nativeLibDir, const NpuModelConfig& cfg);
    void unloadVfiModel();

    bool runSrRgba(const uint8_t* inRgba, uint8_t* outRgba);

    /**
     * Runs RIFE 4.9 bidirectional flow + mask estimation on prevRgba & currRgba.
     * Supports both 6-channel (fixed t=0.5) and 7-channel (arbitrary timestep t in [0.01, 0.99]) models.
     * - timestep:     interpolation timestamp in [0.01, 0.99] (clamped internally; ignored for 6-ch models).
     * - outFlowHalf4: [flowH * flowW * 4] IEEE-754 half floats (du0, dv0, du1, dv1) in normalized UV units.
     * - outMaskU8:    [flowH * flowW] uint8 blending weights [0..255].
     */
    VfiRunStatus runVfiRgba(
        const uint8_t* prevRgba,
        const uint8_t* currRgba,
        float timestep,
        uint16_t* outFlowHalf4,
        uint8_t* outMaskU8
    );

    VfiRunStatus runVfiRgba(
        const uint8_t* prevRgba,
        const uint8_t* currRgba,
        uint16_t* outFlowHalf4,
        uint8_t* outMaskU8
    ) {
        return runVfiRgba(prevRgba, currRgba, 0.5f, outFlowHalf4, outMaskU8);
    }

    void setPowerBurst(bool burst);
    float lastSrTimeMs() const { return lastSrTimeMs_; }
    float lastVfiTimeMs() const { return lastVfiTimeMs_; }
    std::string lastError() const;

    void releaseAll();

private:
#if TAGPLAYER_HAS_QNN_SDK
    struct GraphSlot {
        NpuModelConfig cfg{};
        Qnn_ContextHandle_t context = nullptr;
        Qnn_GraphHandle_t graph = nullptr;
        Qnn_Tensor_t inTensor = QNN_TENSOR_INIT;
        Qnn_Tensor_t outTensor = QNN_TENSOR_INIT;
        uint32_t inDims[4] = {1, 0, 0, 0};
        uint32_t outDims[4] = {1, 0, 0, 0};
        std::vector<uint8_t> inBuf;
        std::vector<uint8_t> outBuf;
        uint8_t inLut8[256] = {};
        uint16_t inLut16[256] = {};
        uint8_t outLut8[256] = {};
        bool useDirectU8In = true;
        bool useDirectU8Out = true;
        bool loaded = false;
    };
#endif

    QnnVideoEngine() = default;
    ~QnnVideoEngine() = default;

#if TAGPLAYER_HAS_QNN_SDK
    bool initRuntimeLocked(const char* nativeLibDir);
    bool loadSlotLocked(GraphSlot& slot, AAssetManager* assets, const NpuModelConfig& cfg);
    void unloadSlotLocked(GraphSlot& slot);
    void applyPowerLocked(bool burst);
    void setErrorLocked(const std::string& msg);
#endif

    mutable std::mutex mutex_;
#if TAGPLAYER_HAS_QNN_SDK
    void* qnnLib_ = nullptr;
    const QnnInterface_t* api_ = nullptr;
    Qnn_BackendHandle_t backend_ = nullptr;
    Qnn_DeviceHandle_t device_ = nullptr;
    QnnHtpDevice_PerfInfrastructure_t perfInfra_{};
    uint32_t powerConfigId_ = 0;
    bool hasPerfInfra_ = false;
    bool burstActive_ = false;
    bool runtimeReady_ = false;
    bool runtimeFailed_ = false;

    GraphSlot srSlot_;
    GraphSlot vfiSlot_;
#endif

    float lastSrTimeMs_ = -1.0f;
    float lastVfiTimeMs_ = -1.0f;
    std::string lastError_;
};
