package app.mpvnova.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioPassthroughSettingsTest {
    @Test
    fun offAndUnknownModesNeverEnablePassthrough() {
        val probed = mutableListOf<String>()
        val probe = { codec: String -> probed += codec; true }

        assertEquals(
            emptyList<String>(),
            resolveAudioPassthroughCodecs("off", AUDIO_PASSTHROUGH_ALL_CODECS, true, probe),
        )
        assertEquals(
            emptyList<String>(),
            resolveAudioPassthroughCodecs("bogus", AUDIO_PASSTHROUGH_ALL_CODECS, true, probe),
        )
        assertEquals(emptyList<String>(), probed)
    }

    @Test
    fun manualRequiresAnEligibleHdmiRoute() {
        val probed = mutableListOf<String>()
        val codecs = resolveAudioPassthroughCodecs(
            AUDIO_PASSTHROUGH_MANUAL,
            setOf("truehd", "ac3"),
            hasHdmiRoute = false,
        ) { codec -> probed += codec; true }

        assertEquals(emptyList<String>(), codecs)
        assertEquals(emptyList<String>(), probed)
    }

    @Test
    fun manualUsesSelectedCodecsInCanonicalOrderWithoutProbing() {
        val probed = mutableListOf<String>()
        val codecs = resolveAudioPassthroughCodecs(
            AUDIO_PASSTHROUGH_MANUAL,
            setOf("dts-hd", "truehd", "not-a-codec", "ac3"),
            hasHdmiRoute = true,
        ) { codec -> probed += codec; false }

        assertEquals(listOf("ac3", "truehd", "dts-hd"), codecs)
        assertEquals(emptyList<String>(), probed)
    }

    @Test
    fun autoKeepsOnlyProbedCodecsAndPreservesCarrierOrder() {
        val supported = setOf("truehd", "ac3", "dts-hd")
        val probed = mutableSetOf<String>()
        val codecs = resolveAudioPassthroughCodecs(
            AUDIO_PASSTHROUGH_AUTO,
            AUDIO_PASSTHROUGH_ALL_CODECS,
            hasHdmiRoute = true,
        ) { codec -> probed += codec; codec in supported }

        assertEquals(listOf("ac3", "truehd", "dts-hd"), codecs)
        assertEquals(AUDIO_PASSTHROUGH_ALL_CODECS, probed)
    }

    @Test
    fun autoDoesNotProbeWhenHdmiRouteIsUnavailable() {
        var probeCalled = false
        val codecs = resolveAudioPassthroughCodecs(
            AUDIO_PASSTHROUGH_AUTO,
            AUDIO_PASSTHROUGH_ALL_CODECS,
            hasHdmiRoute = false,
        ) { probeCalled = true; true }

        assertEquals(emptyList<String>(), codecs)
        assertFalse(probeCalled)
    }

    @Test
    fun bypassAppliesToBitstreamsAndUnknownPendingFormatOnly() {
        assertTrue(shouldBypassAudioProcessing(true, null))
        assertTrue(shouldBypassAudioProcessing(true, " "))
        assertTrue(shouldBypassAudioProcessing(true, "spdif-truehd"))
        assertTrue(shouldBypassAudioProcessing(false, "spdif-dtshd"))
        assertFalse(shouldBypassAudioProcessing(true, "floatp"))
        assertFalse(shouldBypassAudioProcessing(false, null))
    }

    @Test
    fun bypassStateKeepsOriginalSnapshotUntilLeave() {
        val state = AudioPassthroughBypassState()
        assertTrue(state.enter(1.5, 1.1, "display-resample", "yes"))
        assertTrue(state.active)
        state.markPendingForLoad()
        assertTrue(state.pendingForLoad)
        assertFalse(state.enter(2.0, 1.2, "audio", "no"))

        assertEquals(
            AudioPassthroughRestore(1.5, 1.1, "display-resample", "yes"),
            state.leave(),
        )
        assertFalse(state.active)
        assertFalse(state.pendingForLoad)
        assertEquals(null, state.leave())
    }

    @Test
    fun bypassStateNormalizesInvalidCapturedSpeedAndPitch() {
        val state = AudioPassthroughBypassState()
        assertTrue(state.enter(Double.NaN, -1.0, "audio", "no"))

        assertEquals(
            AudioPassthroughRestore(AUDIO_PASSTHROUGH_NORMAL_SPEED, 1.0, "audio", "no"),
            state.leave(),
        )
    }

    @Test
    fun configuredAudioSpdifIgnoresUnsetOrDisabledValues() {
        assertTrue(hasConfiguredAudioSpdifOption("ac3,truehd"))
        assertFalse(hasConfiguredAudioSpdifOption(null))
        assertFalse(hasConfiguredAudioSpdifOption(""))
        assertFalse(hasConfiguredAudioSpdifOption("no"))
        assertFalse(hasConfiguredAudioSpdifOption("NONE"))
    }
}
