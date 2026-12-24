package dev.anilbeesetti.nextplayer.feature.player.npu

import android.content.Context
import android.opengl.GLES30
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.GlObjectsProvider
import androidx.media3.common.GlTextureInfo
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.ArrayDeque
import java.util.concurrent.Executor

@OptIn(UnstableApi::class)
class NpuVideoGlEffect(
    private val appContext: Context,
    private val controller: NpuEnhancementController,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        NpuVideoGlShaderProgram(
            appContext = appContext,
            controller = controller,
            useHdr = useHdr,
        )

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean = false
}

/**
 * Media3 OpenGL ES 3.0 GlShaderProgram implementing:
 * - Real-time Qualcomm Hexagon HTP v75 Perceptual GAN Super-Resolution (NomosUni OTF-Med / Ani4Kv2 UltraCompact 2×)
 * - Heterogeneous Arbitrary-Timestep 60fps Video Frame Interpolation (NPU RIFE 4.9 arb-t optical flow + Adreno GPU full-res warp)
 * - Always-available zero-overhead AMD FidelityFX-style Contrast-Adaptive Sharpening (CAS)
 * - Seamless landscape + portrait (90° UV auto-rotation) & scene-cut / seek safety
 */
@OptIn(UnstableApi::class)
private class NpuVideoGlShaderProgram(
    private val appContext: Context,
    private val controller: NpuEnhancementController,
    private val useHdr: Boolean,
) : GlShaderProgram {

    private var inputListener: GlShaderProgram.InputListener = object : GlShaderProgram.InputListener {}
    private var outputListener: GlShaderProgram.OutputListener = object : GlShaderProgram.OutputListener {}
    private var errorExecutor: Executor = Executor { it.run() }
    private var errorListener: GlShaderProgram.ErrorListener = GlShaderProgram.ErrorListener {}

    // Output texture pool (capacity 8 guarantees zero deadlock when arb-t 60fps VFI emits up to 3-4 frames per input)
    private val freeOutputPool = ArrayDeque<GlTextureInfo>()
    private val inFlightOutputs = HashSet<GlTextureInfo>()
    private val retiredOutputs = HashSet<GlTextureInfo>()
    private var poolWidth = 0
    private var poolHeight = 0
    private var waitingForOutputSlot = false

    // GL shaders & quad geometry
    private var shadersInitialized = false
    private var blitProgram = 0
    private var casProgram = 0
    private var warpProgram = 0
    private val quadBuffer: FloatBuffer = createQuadBuffer()

    // Cached GL textures / FBOs for SR and VFI
    private var srInTex = 0
    private var srInFbo = 0
    private var srInW = 0
    private var srInH = 0
    private var srOutTex = 0
    private var srOutW = 0
    private var srOutH = 0
    private var srInBytes: ByteBuffer? = null
    private var srOutBytes: ByteBuffer? = null

    private var flowInTex = 0
    private var flowInFbo = 0
    private var flowW = 0
    private var flowH = 0
    private var prevFlowRgba: ByteBuffer? = null
    private var currFlowRgba: ByteBuffer? = null
    private var flowHalf4Buf: ByteBuffer? = null
    private var maskU8Buf: ByteBuffer? = null
    private var flowHalfTex = 0
    private var maskTex = 0

    // Double-buffered full-resolution (or SR-upscaled) previous/current frames for VFI GPU warp
    private var histTexA = 0
    private var histFboA = 0
    private var histTexB = 0
    private var histFboB = 0
    private var histW = 0
    private var histH = 0
    private var prevIsA = true
    private var hasPrevFrame = false
    private var prevPtsUs = C.TIME_UNSET
    private var nextEmitPtsUs = -1.0
    private var lastEmittedPtsUs = C.TIME_UNSET

    // Scratch full-res texture for CAS post-sharpen on warped middle frames
    private var warpScratchTex = 0
    private var warpScratchFbo = 0
    private var warpScratchW = 0
    private var warpScratchH = 0

    // Currently loaded NPU models
    private var loadedSrModel: NpuSrModel? = null
    private var loadedVfiModel: NpuVfiModel? = null
    private var lastTelemetryMs = 0L

    override fun setInputListener(inputListener: GlShaderProgram.InputListener) {
        this.inputListener = inputListener
        waitingForOutputSlot = false
        inputListener.onReadyToAcceptInputFrame()
    }

    override fun setOutputListener(outputListener: GlShaderProgram.OutputListener) {
        this.outputListener = outputListener
    }

    override fun setErrorListener(
        errorListenerExecutor: Executor,
        errorListener: GlShaderProgram.ErrorListener,
    ) {
        this.errorExecutor = errorListenerExecutor
        this.errorListener = errorListener
    }

    override fun queueInputFrame(
        glObjectsProvider: GlObjectsProvider,
        inputTexture: GlTextureInfo,
        presentationTimeUs: Long,
    ) {
        try {
            ensureShaders()
            val plan = controller.currentPlan()
            val inW = inputTexture.width
            val inH = inputTexture.height
            val isPortrait = inH > inW

            // 1. Sync loaded NPU models lazily on GL thread
            val srReady = syncSrModel(plan.selectedSrModel)
            val vfiReady = syncVfiModel(plan.selectedVfiModel)
            val useSr = plan.effectiveSrEnabled && srReady && plan.selectedSrModel != null
            val useVfi = plan.effectiveVfiEnabled && vfiReady && plan.selectedVfiModel != null
            val useSharpen = plan.effectiveSharpenEnabled

            // 2. Determine target output dimensions (preserve portrait vs landscape orientation!)
            val srModel = plan.selectedSrModel
            val outW: Int
            val outH: Int
            if (useSr && srModel != null) {
                if (isPortrait) {
                    outW = srModel.outputHeight
                    outH = srModel.outputWidth
                } else {
                    outW = srModel.outputWidth
                    outH = srModel.outputHeight
                }
            } else {
                outW = inW
                outH = inH
            }

            ensureOutputPool(glObjectsProvider, outW, outH)

            // 3. Produce current full-resolution frame texture (either via NPU SR or direct input)
            var currentColorTex = inputTexture.texId
            var currentColorRotatedFromLandscape = false

            if (useSr && srModel != null) {
                val srOk = runSuperResolution(
                    srcTex = inputTexture.texId,
                    isPortrait = isPortrait,
                    model = srModel,
                )
                if (srOk) {
                    currentColorTex = srOutTex
                    currentColorRotatedFromLandscape = isPortrait
                }
            }

            // 4. Prepare history buffer & optional arbitrary-timestep 60fps VFI optical flow estimation
            var emittedCount = 0
            val vfiModel = plan.selectedVfiModel
            if (useVfi && vfiModel != null) {
                ensureHistoryBuffers(outW, outH)
                ensureFlowResources(vfiModel.flowWidth, vfiModel.flowHeight)

                // Render current full-res frame into currHistFbo (normal upright orientation)
                val currHistTex = if (prevIsA) histTexB else histTexA
                val currHistFbo = if (prevIsA) histFboB else histFboA
                val prevHistTex = if (prevIsA) histTexA else histTexB

                renderBlit(
                    srcTex = currentColorTex,
                    dstFbo = currHistFbo,
                    dstW = outW,
                    dstH = outH,
                    rotateMode = if (currentColorRotatedFromLandscape) ROTATE_LANDSCAPE_TO_PORTRAIT else ROTATE_NONE,
                )

                // Downscale current input into landscape flow FBO and read RGBA
                val currFlowBuf = currFlowRgba!!
                renderBlit(
                    srcTex = inputTexture.texId,
                    dstFbo = flowInFbo,
                    dstW = vfiModel.flowWidth,
                    dstH = vfiModel.flowHeight,
                    rotateMode = if (isPortrait) ROTATE_PORTRAIT_TO_LANDSCAPE else ROTATE_NONE,
                )
                currFlowBuf.clear()
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, flowInFbo)
                GLES30.glReadPixels(
                    0, 0, vfiModel.flowWidth, vfiModel.flowHeight,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, currFlowBuf,
                )
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

                // Release upstream inputTexture right now (all reads from inputTexture are complete!)
                inputListener.onInputFrameProcessed(inputTexture)

                // Check temporal continuity (reset 60Hz clock on first frame, seek, pause, or abnormal gap)
                val deltaUs = if (hasPrevFrame && prevPtsUs != C.TIME_UNSET) presentationTimeUs - prevPtsUs else -1L
                val isContinuous = hasPrevFrame && deltaUs in 19_000L..120_000L

                if (!isContinuous) {
                    // First frame, seek, or source already >= ~52fps -> emit current frame & anchor 60Hz clock
                    if (freeOutputPool.isNotEmpty()) {
                        emitDirectFrame(
                            srcTex = currHistTex,
                            outW = outW,
                            outH = outH,
                            useSharpen = useSharpen,
                            ptsUs = presentationTimeUs,
                        )
                        emittedCount++
                    }
                    nextEmitPtsUs = presentationTimeUs.toDouble() + TARGET_FRAME_INTERVAL_US
                    lastEmittedPtsUs = presentationTimeUs
                } else {
                    if (nextEmitPtsUs < prevPtsUs.toDouble() + 1_000.0) {
                        nextEmitPtsUs = prevPtsUs.toDouble() + TARGET_FRAME_INTERVAL_US
                    }
                    val prevFlowBuf = prevFlowRgba!!
                    val flowOutBuf = flowHalf4Buf!!
                    val maskOutBuf = maskU8Buf!!

                    var skipPairByCutOrStill = false
                    while (
                        nextEmitPtsUs <= presentationTimeUs.toDouble() + 500.0 &&
                        emittedCount < MAX_VFI_OUT_PER_INPUT &&
                        freeOutputPool.isNotEmpty()
                    ) {
                        var emitPts = Math.round(nextEmitPtsUs).coerceIn(prevPtsUs + 1L, presentationTimeUs)
                        if (lastEmittedPtsUs != C.TIME_UNSET && emitPts <= lastEmittedPtsUs) {
                            emitPts = lastEmittedPtsUs + 1L
                        }
                        val t = ((nextEmitPtsUs - prevPtsUs.toDouble()) / deltaUs.toDouble()).toFloat()

                        when {
                            t >= 0.96f -> {
                                // Lands on current source frame -> zero NPU call, exact original sharpness
                                emitDirectFrame(currHistTex, outW, outH, useSharpen, emitPts)
                                lastEmittedPtsUs = emitPts
                                emittedCount++
                            }

                            t <= 0.04f -> {
                                emitDirectFrame(prevHistTex, outW, outH, useSharpen, emitPts)
                                lastEmittedPtsUs = emitPts
                                emittedCount++
                            }

                            skipPairByCutOrStill -> {
                                // Scene cut or frozen frame already detected for this pair -> clean nearest snap
                                val snapTex = if (t < 0.5f) prevHistTex else currHistTex
                                emitDirectFrame(snapTex, outW, outH, useSharpen, emitPts)
                                lastEmittedPtsUs = emitPts
                                emittedCount++
                            }

                            else -> {
                                flowOutBuf.clear()
                                maskOutBuf.clear()
                                val vfiStatus = NpuNativeBridge.runVfiRgba(
                                    prevRgba = prevFlowBuf,
                                    currRgba = currFlowBuf,
                                    timestep = t.coerceIn(0.01f, 0.99f),
                                    outFlowHalf4 = flowOutBuf,
                                    outMaskU8 = maskOutBuf,
                                )
                                if (vfiStatus == NpuNativeBridge.VFI_STATUS_OK) {
                                    uploadFlowTextures(vfiModel.flowWidth, vfiModel.flowHeight, flowOutBuf, maskOutBuf)
                                    val outTex = freeOutputPool.removeFirst()
                                    inFlightOutputs.add(outTex)
                                    if (useSharpen) {
                                        ensureWarpScratch(outW, outH)
                                        renderWarp(
                                            prevTex = prevHistTex,
                                            currTex = currHistTex,
                                            dstFbo = warpScratchFbo,
                                            dstW = outW,
                                            dstH = outH,
                                            isPortrait = isPortrait,
                                        )
                                        renderCas(
                                            srcTex = warpScratchTex,
                                            dstFbo = outTex.fboId,
                                            dstW = outW,
                                            dstH = outH,
                                            rotateMode = ROTATE_NONE,
                                            sharpness = CAS_SHARPNESS,
                                        )
                                    } else {
                                        renderWarp(
                                            prevTex = prevHistTex,
                                            currTex = currHistTex,
                                            dstFbo = outTex.fboId,
                                            dstW = outW,
                                            dstH = outH,
                                            isPortrait = isPortrait,
                                        )
                                    }
                                    outputListener.onOutputFrameAvailable(outTex, emitPts)
                                    lastEmittedPtsUs = emitPts
                                    emittedCount++
                                } else {
                                    skipPairByCutOrStill = true
                                    val snapTex = if (t < 0.5f) prevHistTex else currHistTex
                                    emitDirectFrame(snapTex, outW, outH, useSharpen, emitPts)
                                    lastEmittedPtsUs = emitPts
                                    emittedCount++
                                }
                            }
                        }

                        nextEmitPtsUs += TARGET_FRAME_INTERVAL_US
                    }
                }

                // Swap history ping-pong buffers
                val tmpFlow = prevFlowRgba
                prevFlowRgba = currFlowRgba
                currFlowRgba = tmpFlow
                prevIsA = !prevIsA
                prevPtsUs = presentationTimeUs
                hasPrevFrame = true
            } else {
                // Non-VFI path (SR only, Sharpen only, or passthrough)
                hasPrevFrame = false
                prevPtsUs = C.TIME_UNSET
                nextEmitPtsUs = -1.0
                lastEmittedPtsUs = C.TIME_UNSET

                if (freeOutputPool.isNotEmpty()) {
                    val currOut = freeOutputPool.removeFirst()
                    inFlightOutputs.add(currOut)
                    val rot = if (currentColorRotatedFromLandscape) ROTATE_LANDSCAPE_TO_PORTRAIT else ROTATE_NONE
                    if (useSharpen) {
                        renderCas(
                            srcTex = currentColorTex,
                            dstFbo = currOut.fboId,
                            dstW = outW,
                            dstH = outH,
                            rotateMode = rot,
                            sharpness = CAS_SHARPNESS,
                        )
                    } else {
                        renderBlit(
                            srcTex = currentColorTex,
                            dstFbo = currOut.fboId,
                            dstW = outW,
                            dstH = outH,
                            rotateMode = rot,
                        )
                    }
                    inputListener.onInputFrameProcessed(inputTexture)
                    outputListener.onOutputFrameAvailable(currOut, presentationTimeUs)
                    emittedCount++
                } else {
                    inputListener.onInputFrameProcessed(inputTexture)
                }
            }

            maybePublishTelemetry(useSr, useVfi)

            // Flow control: request next input frame only when enough pool capacity is free
            val neededSlots = if (useVfi) MAX_VFI_OUT_PER_INPUT else 1
            if (freeOutputPool.size >= neededSlots) {
                waitingForOutputSlot = false
                inputListener.onReadyToAcceptInputFrame()
            } else {
                waitingForOutputSlot = true
                if (emittedCount == 0 && freeOutputPool.isEmpty()) {
                    Log.v(TAG, "Backpressure waiting for downstream output release")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Frame processing error", e)
            runCatching { inputListener.onInputFrameProcessed(inputTexture) }
            errorExecutor.execute {
                errorListener.onError(VideoFrameProcessingException.from(e))
            }
        }
    }

    override fun releaseOutputFrame(outputTexture: GlTextureInfo) {
        inFlightOutputs.remove(outputTexture)
        if (retiredOutputs.remove(outputTexture)) {
            runCatching { outputTexture.release() }
            return
        }
        freeOutputPool.addLast(outputTexture)
        val neededSlots = if (controller.currentPlan().effectiveVfiEnabled) MAX_VFI_OUT_PER_INPUT else 1
        if (waitingForOutputSlot && freeOutputPool.size >= neededSlots) {
            waitingForOutputSlot = false
            inputListener.onReadyToAcceptInputFrame()
        }
    }

    private fun emitDirectFrame(
        srcTex: Int,
        outW: Int,
        outH: Int,
        useSharpen: Boolean,
        ptsUs: Long,
    ) {
        val outTex = freeOutputPool.removeFirst()
        inFlightOutputs.add(outTex)
        if (useSharpen) {
            renderCas(
                srcTex = srcTex,
                dstFbo = outTex.fboId,
                dstW = outW,
                dstH = outH,
                rotateMode = ROTATE_NONE,
                sharpness = CAS_SHARPNESS,
            )
        } else {
            renderBlit(
                srcTex = srcTex,
                dstFbo = outTex.fboId,
                dstW = outW,
                dstH = outH,
                rotateMode = ROTATE_NONE,
            )
        }
        outputListener.onOutputFrameAvailable(outTex, ptsUs)
    }

    override fun signalEndOfCurrentInputStream() {
        hasPrevFrame = false
        prevPtsUs = C.TIME_UNSET
        nextEmitPtsUs = -1.0
        lastEmittedPtsUs = C.TIME_UNSET
        outputListener.onCurrentOutputStreamEnded()
    }

    override fun flush() {
        hasPrevFrame = false
        prevPtsUs = C.TIME_UNSET
        nextEmitPtsUs = -1.0
        lastEmittedPtsUs = C.TIME_UNSET
        for (tex in inFlightOutputs) {
            if (retiredOutputs.remove(tex)) {
                runCatching { tex.release() }
            } else {
                freeOutputPool.addLast(tex)
            }
        }
        inFlightOutputs.clear()
        waitingForOutputSlot = false
        inputListener.onFlush()
        inputListener.onReadyToAcceptInputFrame()
    }

    override fun release() {
        hasPrevFrame = false
        prevPtsUs = C.TIME_UNSET
        NpuNativeBridge.setPowerBurst(false)

        for (tex in freeOutputPool) runCatching { tex.release() }
        for (tex in inFlightOutputs) runCatching { tex.release() }
        for (tex in retiredOutputs) runCatching { tex.release() }
        freeOutputPool.clear()
        inFlightOutputs.clear()
        retiredOutputs.clear()

        deleteTexAndFbo(srInTex, srInFbo); srInTex = 0; srInFbo = 0
        deleteTex(srOutTex); srOutTex = 0
        deleteTexAndFbo(flowInTex, flowInFbo); flowInTex = 0; flowInFbo = 0
        deleteTex(flowHalfTex); flowHalfTex = 0
        deleteTex(maskTex); maskTex = 0
        deleteTexAndFbo(histTexA, histFboA); histTexA = 0; histFboA = 0
        deleteTexAndFbo(histTexB, histFboB); histTexB = 0; histFboB = 0
        deleteTexAndFbo(warpScratchTex, warpScratchFbo); warpScratchTex = 0; warpScratchFbo = 0

        if (blitProgram != 0) { GLES30.glDeleteProgram(blitProgram); blitProgram = 0 }
        if (casProgram != 0) { GLES30.glDeleteProgram(casProgram); casProgram = 0 }
        if (warpProgram != 0) { GLES30.glDeleteProgram(warpProgram); warpProgram = 0 }
        shadersInitialized = false
    }

    private fun syncSrModel(target: NpuSrModel?): Boolean {
        if (target == null) {
            if (loadedSrModel != null) {
                NpuNativeBridge.unloadSrModel()
                loadedSrModel = null
            }
            return false
        }
        if (loadedSrModel == target) return true
        val ok = NpuNativeBridge.loadSrModel(appContext, target)
        if (ok) {
            loadedSrModel = target
        } else {
            val err = NpuNativeBridge.getLastError()
            Log.e(TAG, "Failed loading SR model ${target.id}: $err")
            controller.reportTelemetry(
                srMs = -1f,
                vfiMs = NpuNativeBridge.getLastVfiTimeMs(),
                runtimeError = err,
            )
            loadedSrModel = null
        }
        return ok
    }

    private fun syncVfiModel(target: NpuVfiModel?): Boolean {
        if (target == null) {
            if (loadedVfiModel != null) {
                NpuNativeBridge.unloadVfiModel()
                loadedVfiModel = null
            }
            return false
        }
        if (loadedVfiModel == target) return true
        val ok = NpuNativeBridge.loadVfiModel(appContext, target)
        if (ok) {
            loadedVfiModel = target
            hasPrevFrame = false
            prevPtsUs = C.TIME_UNSET
            nextEmitPtsUs = -1.0
            lastEmittedPtsUs = C.TIME_UNSET
        } else {
            val err = NpuNativeBridge.getLastError()
            Log.e(TAG, "Failed loading VFI model ${target.id}: $err")
            controller.reportTelemetry(
                srMs = NpuNativeBridge.getLastSrTimeMs(),
                vfiMs = -1f,
                runtimeError = err,
            )
            loadedVfiModel = null
        }
        return ok
    }

    private fun runSuperResolution(srcTex: Int, isPortrait: Boolean, model: NpuSrModel): Boolean {
        ensureSrResources(model.inputWidth, model.inputHeight, model.outputWidth, model.outputHeight)
        val inBuf = srInBytes ?: return false
        val outBuf = srOutBytes ?: return false

        // Downscale/blit input texture into landscape SR input FBO
        renderBlit(
            srcTex = srcTex,
            dstFbo = srInFbo,
            dstW = model.inputWidth,
            dstH = model.inputHeight,
            rotateMode = if (isPortrait) ROTATE_PORTRAIT_TO_LANDSCAPE else ROTATE_NONE,
        )
        inBuf.clear()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, srInFbo)
        GLES30.glReadPixels(
            0, 0, model.inputWidth, model.inputHeight,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, inBuf,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)

        outBuf.clear()
        val ok = NpuNativeBridge.runSrRgba(inBuf, outBuf)
        if (!ok) return false

        outBuf.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srOutTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0,
            model.outputWidth, model.outputHeight,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, outBuf,
        )
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return true
    }

    private fun maybePublishTelemetry(useSr: Boolean, useVfi: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastTelemetryMs < 500L) return
        lastTelemetryMs = now
        controller.reportTelemetry(
            srMs = if (useSr) NpuNativeBridge.getLastSrTimeMs() else -1f,
            vfiMs = if (useVfi) NpuNativeBridge.getLastVfiTimeMs() else -1f,
            runtimeError = null,
        )
    }

    private fun ensureOutputPool(glObjectsProvider: GlObjectsProvider, w: Int, h: Int) {
        if (poolWidth == w && poolHeight == h && (freeOutputPool.size + inFlightOutputs.size) == OUTPUT_POOL_SIZE) {
            return
        }
        for (tex in freeOutputPool) runCatching { tex.release() }
        freeOutputPool.clear()
        retiredOutputs.addAll(inFlightOutputs)

        poolWidth = w
        poolHeight = h
        repeat(OUTPUT_POOL_SIZE) {
            val texId = GlUtil.createTexture(w, h, useHdr)
            val info = glObjectsProvider.createBuffersForTexture(texId, w, h)
            freeOutputPool.addLast(info)
        }
    }

    private fun ensureSrResources(inW: Int, inH: Int, outW: Int, outH: Int) {
        if (srInW != inW || srInH != inH || srInTex == 0) {
            deleteTexAndFbo(srInTex, srInFbo)
            val pair = createRgba8TexFbo(inW, inH)
            srInTex = pair.first
            srInFbo = pair.second
            srInW = inW
            srInH = inH
            srInBytes = ByteBuffer.allocateDirect(inW * inH * 4).order(ByteOrder.nativeOrder())
        }
        if (srOutW != outW || srOutH != outH || srOutTex == 0) {
            deleteTex(srOutTex)
            srOutTex = createRgba8Tex(outW, outH)
            srOutW = outW
            srOutH = outH
            srOutBytes = ByteBuffer.allocateDirect(outW * outH * 4).order(ByteOrder.nativeOrder())
        }
    }

    private fun ensureFlowResources(w: Int, h: Int) {
        if (flowW == w && flowH == h && flowInTex != 0) return
        deleteTexAndFbo(flowInTex, flowInFbo)
        deleteTex(flowHalfTex)
        deleteTex(maskTex)

        val pair = createRgba8TexFbo(w, h)
        flowInTex = pair.first
        flowInFbo = pair.second

        flowHalfTex = createTex(w, h, GLES30.GL_RGBA16F, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT)
        maskTex = createTex(w, h, GLES30.GL_R8, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE)

        flowW = w
        flowH = h
        prevFlowRgba = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        currFlowRgba = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        flowHalf4Buf = ByteBuffer.allocateDirect(w * h * 4 * 2).order(ByteOrder.nativeOrder())
        maskU8Buf = ByteBuffer.allocateDirect(w * h).order(ByteOrder.nativeOrder())
        hasPrevFrame = false
    }

    private fun ensureHistoryBuffers(w: Int, h: Int) {
        if (histW == w && histH == h && histTexA != 0 && histTexB != 0) return
        deleteTexAndFbo(histTexA, histFboA)
        deleteTexAndFbo(histTexB, histFboB)
        val a = createRgba8TexFbo(w, h)
        val b = createRgba8TexFbo(w, h)
        histTexA = a.first; histFboA = a.second
        histTexB = b.first; histFboB = b.second
        histW = w; histH = h
        hasPrevFrame = false
    }

    private fun ensureWarpScratch(w: Int, h: Int) {
        if (warpScratchW == w && warpScratchH == h && warpScratchTex != 0) return
        deleteTexAndFbo(warpScratchTex, warpScratchFbo)
        val pair = createRgba8TexFbo(w, h)
        warpScratchTex = pair.first
        warpScratchFbo = pair.second
        warpScratchW = w
        warpScratchH = h
    }

    private fun uploadFlowTextures(w: Int, h: Int, flowHalf4: ByteBuffer, maskU8: ByteBuffer) {
        flowHalf4.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, flowHalfTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
            GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, flowHalf4,
        )

        maskU8.position(0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, maskU8,
        )
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun ensureShaders() {
        if (shadersInitialized) return
        blitProgram = linkProgram(VERTEX_SHADER, BLIT_FRAGMENT_SHADER)
        casProgram = linkProgram(VERTEX_SHADER, CAS_FRAGMENT_SHADER)
        warpProgram = linkProgram(VERTEX_SHADER, WARP_FRAGMENT_SHADER)
        shadersInitialized = true
    }

    private fun renderBlit(srcTex: Int, dstFbo: Int, dstW: Int, dstH: Int, rotateMode: Int) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glViewport(0, 0, dstW, dstH)
        GLES30.glUseProgram(blitProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blitProgram, "uTex"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(blitProgram, "uRotateMode"), rotateMode)
        drawQuad(blitProgram)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun renderCas(
        srcTex: Int,
        dstFbo: Int,
        dstW: Int,
        dstH: Int,
        rotateMode: Int,
        sharpness: Float,
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glViewport(0, 0, dstW, dstH)
        GLES30.glUseProgram(casProgram)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(casProgram, "uTex"), 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(casProgram, "uRotateMode"), rotateMode)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(casProgram, "uTexelSize"), 1f / dstW, 1f / dstH)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(casProgram, "uSharpness"), sharpness)
        drawQuad(casProgram)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun renderWarp(
        prevTex: Int,
        currTex: Int,
        dstFbo: Int,
        dstW: Int,
        dstH: Int,
        isPortrait: Boolean,
    ) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, dstFbo)
        GLES30.glViewport(0, 0, dstW, dstH)
        GLES30.glUseProgram(warpProgram)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, prevTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warpProgram, "uPrevTex"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warpProgram, "uCurrTex"), 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, flowHalfTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warpProgram, "uFlowTex"), 2)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(warpProgram, "uMaskTex"), 3)

        GLES30.glUniform1i(GLES30.glGetUniformLocation(warpProgram, "uIsPortrait"), if (isPortrait) 1 else 0)
        drawQuad(warpProgram)

        for (unit in 3 downTo 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun drawQuad(program: Int) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_SCISSOR_TEST)
        val posLoc = GLES30.glGetAttribLocation(program, "aPosition")
        val uvLoc = GLES30.glGetAttribLocation(program, "aTexCoord")
        quadBuffer.position(0)
        GLES30.glEnableVertexAttribArray(posLoc)
        GLES30.glVertexAttribPointer(posLoc, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        quadBuffer.position(2)
        GLES30.glEnableVertexAttribArray(uvLoc)
        GLES30.glVertexAttribPointer(uvLoc, 2, GLES30.GL_FLOAT, false, 16, quadBuffer)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(posLoc)
        GLES30.glDisableVertexAttribArray(uvLoc)
    }

    companion object {
        private const val TAG = "NpuVideoGlShader"
        private const val OUTPUT_POOL_SIZE = 8
        private const val MAX_VFI_OUT_PER_INPUT = 4
        private const val TARGET_FRAME_INTERVAL_US = 1_000_000.0 / 60.0
        private const val CAS_SHARPNESS = 0.65f
        private const val ROTATE_NONE = 0
        private const val ROTATE_PORTRAIT_TO_LANDSCAPE = 1
        private const val ROTATE_LANDSCAPE_TO_PORTRAIT = 2

        private const val VERTEX_SHADER = """#version 300 es
            in vec2 aPosition;
            in vec2 aTexCoord;
            out vec2 vTexCoord;
            void main() {
                gl_Position = vec4(aPosition, 0.0, 1.0);
                vTexCoord = aTexCoord;
            }
        """

        private const val BLIT_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uTex;
            uniform int uRotateMode;
            in vec2 vTexCoord;
            out vec4 fragColor;
            vec2 mapUv(vec2 uv) {
                if (uRotateMode == 1) return vec2(1.0 - uv.y, uv.x);
                if (uRotateMode == 2) return vec2(uv.y, 1.0 - uv.x);
                return uv;
            }
            void main() {
                fragColor = texture(uTex, mapUv(vTexCoord));
            }
        """

        private const val CAS_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uTex;
            uniform int uRotateMode;
            uniform vec2 uTexelSize;
            uniform float uSharpness;
            in vec2 vTexCoord;
            out vec4 fragColor;
            vec2 mapUv(vec2 uv) {
                if (uRotateMode == 1) return vec2(1.0 - uv.y, uv.x);
                if (uRotateMode == 2) return vec2(uv.y, 1.0 - uv.x);
                return uv;
            }
            vec3 sampleRot(vec2 uv) {
                return texture(uTex, clamp(mapUv(uv), vec2(0.0), vec2(1.0))).rgb;
            }
            void main() {
                vec3 c = sampleRot(vTexCoord);
                vec3 n = sampleRot(vTexCoord + vec2(0.0, uTexelSize.y));
                vec3 s = sampleRot(vTexCoord - vec2(0.0, uTexelSize.y));
                vec3 e = sampleRot(vTexCoord + vec2(uTexelSize.x, 0.0));
                vec3 w = sampleRot(vTexCoord - vec2(uTexelSize.x, 0.0));

                vec3 minRgb = min(c, min(min(n, s), min(e, w)));
                vec3 maxRgb = max(c, max(max(n, s), max(e, w)));
                float minG = minRgb.g;
                float maxG = maxRgb.g;

                float amp = clamp(min(minG, 2.0 - maxG) / max(maxG, 1e-4), 0.0, 1.0);
                amp = sqrt(amp);
                float peak = -mix(0.125, 0.20, clamp(uSharpness, 0.0, 1.0));
                float weight = amp * peak;

                vec3 sharp = (c + (n + s + e + w) * weight) / (1.0 + 4.0 * weight);
                fragColor = vec4(clamp(sharp, 0.0, 1.0), 1.0);
            }
        """

        private const val WARP_FRAGMENT_SHADER = """#version 300 es
            precision highp float;
            uniform sampler2D uPrevTex;
            uniform sampler2D uCurrTex;
            uniform sampler2D uFlowTex;
            uniform sampler2D uMaskTex;
            uniform int uIsPortrait;
            in vec2 vTexCoord;
            out vec4 fragColor;
            void main() {
                vec2 flowUv = (uIsPortrait == 1)
                    ? vec2(vTexCoord.y, 1.0 - vTexCoord.x)
                    : vTexCoord;
                vec4 fl = texture(uFlowTex, flowUv);
                float mask = clamp(texture(uMaskTex, flowUv).r, 0.0, 1.0);
                vec2 d0 = (uIsPortrait == 1) ? vec2(-fl.y, fl.x) : fl.xy;
                vec2 d1 = (uIsPortrait == 1) ? vec2(-fl.w, fl.z) : fl.zw;
                vec3 c0 = texture(uPrevTex, clamp(vTexCoord + d0, vec2(0.0), vec2(1.0))).rgb;
                vec3 c1 = texture(uCurrTex, clamp(vTexCoord + d1, vec2(0.0), vec2(1.0))).rgb;
                fragColor = vec4(mix(c1, c0, mask), 1.0);
            }
        """

        private fun createQuadBuffer(): FloatBuffer {
            val data = floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f,
            )
            return ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply {
                    put(data)
                    position(0)
                }
        }

        private fun compileShader(type: Int, src: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, src)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                throw IllegalStateException("GL shader compile error: $log")
            }
            return shader
        }

        private fun linkProgram(vertSrc: String, fragSrc: String): Int {
            val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertSrc)
            val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSrc)
            val prog = GLES30.glCreateProgram()
            GLES30.glAttachShader(prog, vs)
            GLES30.glAttachShader(prog, fs)
            GLES30.glLinkProgram(prog)
            GLES30.glDeleteShader(vs)
            GLES30.glDeleteShader(fs)
            val status = IntArray(1)
            GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(prog)
                GLES30.glDeleteProgram(prog)
                throw IllegalStateException("GL program link error: $log")
            }
            return prog
        }

        private fun createTex(w: Int, h: Int, internalFmt: Int, fmt: Int, type: Int): Int {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            val id = ids[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, internalFmt, w, h, 0, fmt, type, null)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            return id
        }

        private fun createRgba8Tex(w: Int, h: Int): Int =
            createTex(w, h, GLES30.GL_RGBA8, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE)

        private fun createRgba8TexFbo(w: Int, h: Int): Pair<Int, Int> {
            val tex = createRgba8Tex(w, h)
            val fbos = IntArray(1)
            GLES30.glGenFramebuffers(1, fbos, 0)
            val fbo = fbos[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return tex to fbo
        }

        private fun deleteTex(tex: Int) {
            if (tex != 0) GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
        }

        private fun deleteTexAndFbo(tex: Int, fbo: Int) {
            if (fbo != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            if (tex != 0) GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
        }
    }
}
