#include "QnnVideoEngine.hpp"

#include <android/asset_manager_jni.h>
#include <jni.h>

namespace {

std::string jstringToStd(JNIEnv* env, jstring s) {
    if (!s) return "";
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeEnsureRuntime(
    JNIEnv* env, jclass, jstring nativeLibDir
) {
    const std::string dir = jstringToStd(env, nativeLibDir);
    return QnnVideoEngine::instance().ensureRuntime(dir.c_str()) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeLoadSrModel(
    JNIEnv* env, jclass,
    jobject assetManager,
    jstring nativeLibDir,
    jstring assetPath,
    jstring graphName,
    jint inH, jint inW,
    jint outH, jint outW,
    jint inTensorId, jint outTensorId
) {
    auto* mgr = AAssetManager_fromJava(env, assetManager);
    const std::string dir = jstringToStd(env, nativeLibDir);
    NpuModelConfig cfg{};
    cfg.assetPath = jstringToStd(env, assetPath);
    cfg.graphName = jstringToStd(env, graphName);
    cfg.inHeight = static_cast<uint32_t>(inH);
    cfg.inWidth = static_cast<uint32_t>(inW);
    cfg.inChannels = 3;
    cfg.outHeight = static_cast<uint32_t>(outH);
    cfg.outWidth = static_cast<uint32_t>(outW);
    cfg.outChannels = 3;
    cfg.inTensorId = static_cast<uint32_t>(inTensorId);
    cfg.outTensorId = static_cast<uint32_t>(outTensorId);
    cfg.is16Bit = false;
    cfg.inScale = 0.003921568859368563f;
    cfg.inOffset = 0;
    cfg.outScale = 0.003921568859368563f;
    cfg.outOffset = 0;
    return QnnVideoEngine::instance().loadSrModel(mgr, dir.c_str(), cfg) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeUnloadSrModel(JNIEnv*, jclass) {
    QnnVideoEngine::instance().unloadSrModel();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeLoadVfiModel(
    JNIEnv* env, jclass,
    jobject assetManager,
    jstring nativeLibDir,
    jstring assetPath,
    jstring graphName,
    jint flowH, jint flowW,
    jint inChannels,
    jint inTensorId, jint outTensorId,
    jboolean is16Bit,
    jfloat inScale,
    jfloat outScale,
    jint outOffset
) {
    if (flowH <= 0 || flowW <= 0 || inChannels <= 0) return JNI_FALSE;
    auto* mgr = AAssetManager_fromJava(env, assetManager);
    const std::string dir = jstringToStd(env, nativeLibDir);
    NpuModelConfig cfg{};
    cfg.assetPath = jstringToStd(env, assetPath);
    cfg.graphName = jstringToStd(env, graphName);
    cfg.inHeight = static_cast<uint32_t>(flowH);
    cfg.inWidth = static_cast<uint32_t>(flowW);
    cfg.inChannels = static_cast<uint32_t>(inChannels);
    cfg.outHeight = static_cast<uint32_t>(flowH);
    cfg.outWidth = static_cast<uint32_t>(flowW);
    cfg.outChannels = 5;
    cfg.inTensorId = static_cast<uint32_t>(inTensorId);
    cfg.outTensorId = static_cast<uint32_t>(outTensorId);
    cfg.is16Bit = (is16Bit == JNI_TRUE);
    cfg.inScale = inScale;
    cfg.inOffset = 0;
    cfg.outScale = outScale;
    cfg.outOffset = outOffset;
    return QnnVideoEngine::instance().loadVfiModel(mgr, dir.c_str(), cfg) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeUnloadVfiModel(JNIEnv*, jclass) {
    QnnVideoEngine::instance().unloadVfiModel();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeRunSrRgba(
    JNIEnv* env, jclass,
    jobject inRgbaBuffer,
    jobject outRgbaBuffer
) {
    const auto* inPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(inRgbaBuffer));
    auto* outPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(outRgbaBuffer));
    if (!inPtr || !outPtr) return JNI_FALSE;
    return QnnVideoEngine::instance().runSrRgba(inPtr, outPtr) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeRunVfiRgba(
    JNIEnv* env, jclass,
    jobject prevRgbaBuffer,
    jobject currRgbaBuffer,
    jfloat timestep,
    jobject outFlowHalf4Buffer,
    jobject outMaskU8Buffer
) {
    const auto* prevPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(prevRgbaBuffer));
    const auto* currPtr = static_cast<const uint8_t*>(env->GetDirectBufferAddress(currRgbaBuffer));
    auto* flowPtr = static_cast<uint16_t*>(env->GetDirectBufferAddress(outFlowHalf4Buffer));
    auto* maskPtr = static_cast<uint8_t*>(env->GetDirectBufferAddress(outMaskU8Buffer));
    if (!prevPtr || !currPtr || !flowPtr || !maskPtr) return static_cast<jint>(VfiRunStatus::ERROR);
    return static_cast<jint>(
        QnnVideoEngine::instance().runVfiRgba(prevPtr, currPtr, timestep, flowPtr, maskPtr)
    );
}

extern "C" JNIEXPORT void JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeSetPowerBurst(
    JNIEnv*, jclass, jboolean burst
) {
    QnnVideoEngine::instance().setPowerBurst(burst == JNI_TRUE);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeGetLastSrTimeMs(JNIEnv*, jclass) {
    return QnnVideoEngine::instance().lastSrTimeMs();
}

extern "C" JNIEXPORT jfloat JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeGetLastVfiTimeMs(JNIEnv*, jclass) {
    return QnnVideoEngine::instance().lastVfiTimeMs();
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeGetLastError(JNIEnv* env, jclass) {
    const std::string err = QnnVideoEngine::instance().lastError();
    return env->NewStringUTF(err.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_dev_anilbeesetti_nextplayer_feature_player_npu_NpuNativeBridge_nativeReleaseAll(JNIEnv*, jclass) {
    QnnVideoEngine::instance().releaseAll();
}
