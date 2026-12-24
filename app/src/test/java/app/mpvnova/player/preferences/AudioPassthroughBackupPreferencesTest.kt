package app.mpvnova.player.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioPassthroughBackupPreferencesTest {
    @Test
    fun audioPassthroughModeBackupKeepsStringValue() {
        assertEquals(
            "manual",
            BackupPreferenceCompatibility.migrate("audio_passthrough_mode", "manual"),
        )
    }

    @Test
    fun audioPassthroughCodecsBackupKeepsStringSet() {
        assertEquals(
            linkedSetOf("ac3", "truehd", "dts-hd"),
            BackupPreferenceCompatibility.migrate(
                "audio_passthrough_codecs",
                linkedSetOf("ac3", "truehd", "dts-hd"),
            ),
        )
    }
}
