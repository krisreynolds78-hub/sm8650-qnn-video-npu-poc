package dev.anilbeesetti.nextplayer.feature.player.npu

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import java.nio.ByteBuffer

/**
 * Thread-safe JNI wrapper around Qualcomm QNN HTP v75 native video enhancement engine.
 * Safely degrades to unsupported on non-arm64 / non-Qualcomm / Robolectric JVM environments.
 */
object NpuNativeBridge {

    const val VFI_STATUS_ERROR = 0
    const val VFI_STATUS_OK = 1
    const val VFI_STATUS_SKIPPED_STILL_OR_CUT = 2

    private val libraryLoaded: Boolean by lazy {
        try {
            System.loadLibrary("tagplayer_npu")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @Volatile
    private var runtimeChecked: Boolean = false

    @Volatile
    private var runtimeAvailable: Boolean = false

    fun isArm64Device(): Boolean =
        runCatching { Build.SUPPORTED_64_BIT_ABIS.any { it.equals("arm64-v8a", ignoreCase = true) } }
            .getOrDefault(false)

    fun isNpuSupported(context: Context): Boolean {
        if (!libraryLoaded || !isArm64Device()) return false
        if (!runtimeChecked) {
            synchronized(this) {
                if (!runtimeChecked) {
                    val nativeDir = context.applicationInfo.nativeLibraryDir ?: ""
                    runtimeAvailable = runCatching { nativeEnsureRuntime(nativeDir) }.getOrDefault(false)
                    runtimeChecked = true
                }
            }
        }
        return runtimeAvailable
    }

    fun loadSrModel(context: Context, model: NpuSrModel): Boolean {
        if (!isNpuSupported(context)) return false
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: ""
        return nativeLoadSrModel(
            assetManager = context.assets,
            nativeLibDir = nativeDir,
            assetPath = model.assetPath,
            graphName = model.graphName,
            inH = model.inputHeight,
            inW = model.inputWidth,
            outH = model.outputHeight,
            outW = model.outputWidth,
            inTensorId = model.inputTensorId,
            outTensorId = model.outputTensorId,
        )
    }

    fun unloadSrModel() {
        if (libraryLoaded) nativeUnloadSrModel()
    }

    fun loadVfiModel(context: Context, model: NpuVfiModel): Boolean {
        if (!isNpuSupported(context)) return false
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: ""
        return nativeLoadVfiModel(
            assetManager = context.assets,
            nativeLibDir = nativeDir,
            assetPath = model.assetPath,
            graphName = model.graphName,
            flowH = model.flowHeight,
            flowW = model.flowWidth,
            inChannels = model.inChannels,
            inTensorId = model.inputTensorId,
            outTensorId = model.outputTensorId,
            is16Bit = model.is16Bit,
            inScale = model.inputScale,
            outScale = model.outputScale,
            outOffset = model.outputOffset,
        )
    }

    fun unloadVfiModel() {
        if (libraryLoaded) nativeUnloadVfiModel()
    }

    fun runSrRgba(inRgba: ByteBuffer, outRgba: ByteBuffer): Boolean {
        if (!libraryLoaded) return false
        return nativeRunSrRgba(inRgba, outRgba)
    }

    fun runVfiRgba(
        prevRgba: ByteBuffer,
        currRgba: ByteBuffer,
        timestep: Float = 0.5f,
        outFlowHalf4: ByteBuffer,
        outMaskU8: ByteBuffer,
    ): Int {
        if (!libraryLoaded) return VFI_STATUS_ERROR
        return nativeRunVfiRgba(prevRgba, currRgba, timestep, outFlowHalf4, outMaskU8)
    }

    fun setPowerBurst(burst: Boolean) {
        if (libraryLoaded && runtimeAvailable) nativeSetPowerBurst(burst)
    }

    fun getLastSrTimeMs(): Float = if (libraryLoaded) nativeGetLastSrTimeMs() else -1f

    fun getLastVfiTimeMs(): Float = if (libraryLoaded) nativeGetLastVfiTimeMs() else -1f

    fun getLastError(): String = if (libraryLoaded) nativeGetLastError() else "Native library not loaded"

    fun releaseAll() {
        if (libraryLoaded) {
            nativeReleaseAll()
            runtimeChecked = false
            runtimeAvailable = false
        }
    }

    @JvmStatic
    private external fun nativeEnsureRuntime(nativeLibDir: String): Boolean

    @JvmStatic
    private external fun nativeLoadSrModel(
        assetManager: AssetManager,
        nativeLibDir: String,
        assetPath: String,
        graphName: String,
        inH: Int,
        inW: Int,
        outH: Int,
        outW: Int,
        inTensorId: Int,
        outTensorId: Int,
    ): Boolean

    @JvmStatic
    private external fun nativeUnloadSrModel()

    @JvmStatic
    private external fun nativeLoadVfiModel(
        assetManager: AssetManager,
        nativeLibDir: String,
        assetPath: String,
        graphName: String,
        flowH: Int,
        flowW: Int,
        inChannels: Int,
        inTensorId: Int,
        outTensorId: Int,
        is16Bit: Boolean,
        inScale: Float,
        outScale: Float,
        outOffset: Int,
    ): Boolean

    @JvmStatic
    private external fun nativeUnloadVfiModel()

    @JvmStatic
    private external fun nativeRunSrRgba(inRgbaBuffer: ByteBuffer, outRgbaBuffer: ByteBuffer): Boolean

    @JvmStatic
    private external fun nativeRunVfiRgba(
        prevRgbaBuffer: ByteBuffer,
        currRgbaBuffer: ByteBuffer,
        timestep: Float,
        outFlowHalf4Buffer: ByteBuffer,
        outMaskU8Buffer: ByteBuffer,
    ): Int

    @JvmStatic
    private external fun nativeSetPowerBurst(burst: Boolean)

    @JvmStatic
    private external fun nativeGetLastSrTimeMs(): Float

    @JvmStatic
    private external fun nativeGetLastVfiTimeMs(): Float

    @JvmStatic
    private external fun nativeGetLastError(): String

    @JvmStatic
    private external fun nativeReleaseAll()
}
