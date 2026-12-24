package app.mpvnova.player

internal var MPVView.paused: Boolean?
    get() = mpvGetPropertyBoolean("pause")
    set(paused) {
        paused?.let { mpvSetPropertyBoolean("pause", it) }
    }

internal var MPVView.timePos: Double?
    get() = mpvGetPropertyDouble("time-pos/full")
    set(progress) {
        progress?.let { mpvSetPropertyDouble("time-pos", it) }
    }

/** name of currently active hardware decoder or "no" */
internal val MPVView.hwdecActive: String
    get() = mpvGetPropertyString("hwdec-current") ?: "no"

/** name of the requested video output backend */
internal val MPVView.requestedVideoOutput: String
    get() = getOptionString("vo")

internal var MPVView.playbackSpeed: Double?
    get() = mpvGetPropertyDouble("speed")
    set(speed) {
        if (isAudioProcessingBypassed()) return
        speed?.let { mpvSetPropertyDouble("speed", it) }
    }

internal var MPVView.audioDelay: Double?
    get() = mpvGetPropertyDouble("audio-delay")
    set(delay) {
        delay?.let { mpvSetPropertyDouble("audio-delay", it) }
    }

internal var MPVView.subDelay: Double?
    get() = mpvGetPropertyDouble("sub-delay")
    set(speed) {
        speed?.let { mpvSetPropertyDouble("sub-delay", it) }
    }

internal var MPVView.secondarySubDelay: Double?
    get() = mpvGetPropertyDouble("secondary-sub-delay")
    set(speed) {
        speed?.let { mpvSetPropertyDouble("secondary-sub-delay", it) }
    }

internal val MPVView.estimatedVfFps: Double?
    get() = mpvGetPropertyDouble("estimated-vf-fps")

internal fun MPVView.getOptionString(name: String): String {
    return mpvGetPropertyString(name)
        ?: mpvGetPropertyString("options/$name")
        ?: ""
}
