package dev.anilbeesetti.nextplayer.feature.player.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoEnhancementPolicyTest {

    private val xiaomi14ScreenShortEdge = 1200

    @Test
    fun `1080p 24fps disables NPU SR by screen cap and selects cinema lossless W8A16 60fps VFI plus GPU sharpen`() {
        val profile = VideoStreamProfile(
            width = 1920,
            height = 1080,
            frameRate = 24f,
            screenShortEdgePx = xiaomi14ScreenShortEdge,
        )
        val plan = VideoEnhancementPolicy.evaluate(
            profile = profile,
            requestedSr = true,
            requestedVfi = true,
            requestedSharpen = true,
        )

        assertFalse(plan.srAvailable)
        assertEquals(FeatureDisableReason.ALREADY_MEETS_SCREEN_RESOLUTION, plan.srDisableReason)
        assertFalse(plan.effectiveSrEnabled)
        assertNull(plan.selectedSrModel)

        assertTrue(plan.vfiAvailable)
        assertTrue(plan.effectiveVfiEnabled)
        assertEquals(NpuVfiModel.RIFE49_ARBT_192X320_W8A16, plan.selectedVfiModel)

        assertTrue(plan.sharpenAvailable)
        assertTrue(plan.effectiveSharpenEnabled)
    }

    @Test
    fun `1080p 30fps and 4K 24fps both run cinema lossless W8A16 60fps VFI solo`() {
        val fhd30 = VideoStreamProfile(1920, 1080, 30f, xiaomi14ScreenShortEdge)
        val plan30 = VideoEnhancementPolicy.evaluate(fhd30, requestedSr = false, requestedVfi = true, requestedSharpen = true)
        assertTrue(plan30.effectiveVfiEnabled)
        assertEquals(NpuVfiModel.RIFE49_ARBT_192X320_W8A16, plan30.selectedVfiModel)
        assertTrue(plan30.effectiveSharpenEnabled)

        val uhd24 = VideoStreamProfile(3840, 2160, 24f, xiaomi14ScreenShortEdge)
        val plan4k = VideoEnhancementPolicy.evaluate(uhd24, requestedSr = true, requestedVfi = true, requestedSharpen = false)
        assertFalse(plan4k.srAvailable)
        assertTrue(plan4k.effectiveVfiEnabled)
        assertEquals(NpuVfiModel.RIFE49_ARBT_192X320_W8A16, plan4k.selectedVfiModel)
    }

    @Test
    fun `360p 25fps supports simultaneous 04 NomosUni perceptual SR and 192p W8A8 60fps VFI`() {
        val profile = VideoStreamProfile(640, 360, 25f, xiaomi14ScreenShortEdge)
        val plan = VideoEnhancementPolicy.evaluate(
            profile = profile,
            requestedSr = true,
            requestedVfi = true,
            requestedSharpen = false,
        )

        assertTrue(plan.canCoexistSrAndVfi)
        assertTrue(plan.effectiveSrEnabled)
        assertTrue(plan.effectiveVfiEnabled)
        assertEquals(NpuSrModel.NOMOSUNI_OTF_2X_360P, plan.selectedSrModel)
        assertEquals(NpuVfiModel.RIFE49_ARBT_192X320_W8A8, plan.selectedVfiModel)
    }

    @Test
    fun `540p 24fps solo selects 04 NomosUni 540p while dual 540p 30fps switches to 02 UltraCompact plus 128p 60fps VFI`() {
        val soloProfile = VideoStreamProfile(960, 540, 24f, xiaomi14ScreenShortEdge)
        val soloPlan = VideoEnhancementPolicy.evaluate(soloProfile, requestedSr = true, requestedVfi = false, requestedSharpen = false)
        assertTrue(soloPlan.effectiveSrEnabled)
        assertEquals(NpuSrModel.NOMOSUNI_OTF_2X_540P, soloPlan.selectedSrModel)

        val dualProfile = VideoStreamProfile(960, 540, 30f, xiaomi14ScreenShortEdge)
        val dualPlan = VideoEnhancementPolicy.evaluate(dualProfile, requestedSr = true, requestedVfi = true, requestedSharpen = false)
        assertTrue(dualPlan.canCoexistSrAndVfi)
        assertTrue(dualPlan.effectiveSrEnabled)
        assertTrue(dualPlan.effectiveVfiEnabled)
        assertEquals(NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_540P, dualPlan.selectedSrModel)
        assertEquals(NpuVfiModel.RIFE49_ARBT_128X256_W8A8, dualPlan.selectedVfiModel)
    }

    @Test
    fun `portrait 540x960 24fps uses shortEdge and supports dual SR plus 60fps VFI`() {
        val profile = VideoStreamProfile(540, 960, 24f, xiaomi14ScreenShortEdge)
        assertTrue(profile.isPortrait)
        assertEquals(540, profile.shortEdgePx)

        val plan = VideoEnhancementPolicy.evaluate(profile, requestedSr = true, requestedVfi = true, requestedSharpen = false)
        assertTrue(plan.canCoexistSrAndVfi)
        assertEquals(NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_540P, plan.selectedSrModel)
        assertEquals(NpuVfiModel.RIFE49_ARBT_128X256_W8A8, plan.selectedVfiModel)
    }

    @Test
    fun `720p 30fps disables 51ms GAN SR by FPS gate and runs cinema lossless 60fps VFI plus GPU sharpen`() {
        val controller = NpuEnhancementController(
            npuHardwareSupported = true,
            screenShortEdgePx = xiaomi14ScreenShortEdge,
        )
        controller.updateStreamProfile(1280, 720, 30f)

        val afterSr = controller.setSrEnabled(true)
        assertFalse(afterSr.srAvailable)
        assertEquals(FeatureDisableReason.FPS_TOO_HIGH_FOR_SR, afterSr.srDisableReason)
        assertFalse(afterSr.effectiveSrEnabled)

        val afterVfi = controller.setVfiEnabled(true)
        assertTrue(afterVfi.effectiveVfiEnabled)
        assertEquals(NpuVfiModel.RIFE49_ARBT_192X320_W8A16, afterVfi.selectedVfiModel)

        val afterSharpen = controller.setSharpenEnabled(true)
        assertTrue(afterSharpen.effectiveVfiEnabled)
        assertTrue(afterSharpen.effectiveSharpenEnabled)
    }

    @Test
    fun `high fps 90fps and 120fps videos lock out VFI and gate SR accurately`() {
        val low75 = VideoStreamProfile(640, 360, 75f, xiaomi14ScreenShortEdge)
        val planLow75 = VideoEnhancementPolicy.evaluate(low75, requestedSr = true, requestedVfi = true, requestedSharpen = false)
        assertFalse(planLow75.vfiAvailable)
        assertEquals(FeatureDisableReason.FPS_ALREADY_HIGH_NO_VFI_NEEDED, planLow75.vfiDisableReason)
        assertTrue(planLow75.srAvailable)
        assertEquals(NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_360P, planLow75.selectedSrModel)

        val hd120 = VideoStreamProfile(1280, 720, 120f, xiaomi14ScreenShortEdge)
        val planHd = VideoEnhancementPolicy.evaluate(hd120, requestedSr = true, requestedVfi = true, requestedSharpen = true)
        assertFalse(planHd.vfiAvailable)
        assertFalse(planHd.srAvailable)
        assertEquals(FeatureDisableReason.FPS_TOO_HIGH_FOR_SR, planHd.srDisableReason)
        assertTrue(planHd.effectiveSharpenEnabled)
    }

    @Test
    fun `missing metadata falls back to manual mode allowing user overrides`() {
        val unknown = VideoStreamProfile(width = 0, height = 0, frameRate = 0f, screenShortEdgePx = xiaomi14ScreenShortEdge)
        val plan = VideoEnhancementPolicy.evaluate(
            profile = unknown,
            requestedSr = true,
            requestedVfi = true,
            requestedSharpen = false,
            manualSrTier = ManualSrTier.SD_540P,
            manualVfiPreset = ManualVfiPreset.CINEMA_48,
        )

        assertTrue(plan.isManualFallback)
        assertTrue(plan.srAvailable)
        assertTrue(plan.vfiAvailable)
        assertTrue(plan.effectiveSrEnabled)
        assertTrue(plan.effectiveVfiEnabled)
        assertEquals(NpuSrModel.ANI4KV2_ULTRACOMPACT_2X_540P, plan.selectedSrModel)
        assertEquals(NpuVfiModel.RIFE49_ARBT_128X256_W8A8, plan.selectedVfiModel)
    }

    @Test
    fun `unsupported NPU hardware keeps GPU sharpening available`() {
        val profile = VideoStreamProfile(960, 540, 30f, xiaomi14ScreenShortEdge)
        val plan = VideoEnhancementPolicy.evaluate(
            profile = profile,
            requestedSr = true,
            requestedVfi = true,
            requestedSharpen = true,
            npuHardwareSupported = false,
        )

        assertFalse(plan.srAvailable)
        assertFalse(plan.vfiAvailable)
        assertEquals(FeatureDisableReason.NPU_UNAVAILABLE, plan.srDisableReason)
        assertTrue(plan.effectiveSharpenEnabled)
    }
}
