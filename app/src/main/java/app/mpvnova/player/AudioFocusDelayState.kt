package app.mpvnova.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi

internal class AudioFocusDelayState(
    onAudioFocusChange: (Int, String) -> Unit,
) {
    var audioManager: AudioManager? = null
    var audioFocusRequest: AudioFocusRequest? = null
    var bluetoothAudioDelayRouteCallback: AudioDeviceCallback? = null

    var savedAudioDelayMs = 0L
    var savedSubDelayMs = 0L
    var savedSecondarySubDelayMs = 0L
    var bluetoothAudioDelayMs = 0L
    var appliedBluetoothAudioDelayMs: Long? = null

    val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener {
        onAudioFocusChange(it, "callback")
    }
    var audioFocusRestore: () -> Unit = {}

    var becomingNoisyReceiverRegistered = false
    val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS, "noisy")
            }
        }
    }

    /**
     * Synchronized: handleAudioFocus toggles this from the mpv event thread while
     * onDestroy unregisters from the UI thread; an unguarded flag can double-unregister
     * (IllegalArgumentException) or re-register after destroy.
     */
    fun setNoisyReceiverRegistered(
        context: Context,
        register: Boolean,
        isDestroying: () -> Boolean,
    ) {
        synchronized(becomingNoisyReceiver) {
            if (register && isDestroying()) return
            if (register == becomingNoisyReceiverRegistered) return
            if (register) {
                context.registerReceiver(
                    becomingNoisyReceiver,
                    IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                )
            } else {
                context.unregisterReceiver(becomingNoisyReceiver)
            }
            becomingNoisyReceiverRegistered = register
        }
    }

    fun unregisterBecomingNoisyReceiver(context: Context) {
        setNoisyReceiverRegistered(context, register = false) { false }
    }

    fun requestAudioFocus(isDestroying: Boolean): Boolean {
        val manager = audioManager?.takeUnless { isDestroying } ?: return false
        val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            requestAudioFocusModern(manager)
        } else {
            requestAudioFocusLegacy(manager)
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    /** Release focus after the native event thread can no longer reacquire it. */
    fun releaseAudioFocus() {
        audioManager?.let { manager -> abandonAudioFocus(manager) }
        unregisterBluetoothAudioDelayWatcher()
        audioFocusRequest = null
    }

    fun registerBluetoothAudioDelayWatcher(
        handler: Handler,
        onBluetoothRouteChanged: () -> Unit,
        onOutputDevicesChanged: () -> Unit,
    ) {
        if (bluetoothAudioDelayRouteCallback != null) return
        val manager = audioManager ?: return
        // Snapshot current output sinks so Android's initial onAudioDevicesAdded replay
        // and non-sink input devices (e.g. Bluetooth remote voice mics) do not trigger
        // spurious hotplug reloads.
        val knownSinkIds = manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .mapTo(hashSetOf()) { it.id }
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                var sinkAdded = false
                addedDevices?.forEach { device ->
                    if (device.isSink && knownSinkIds.add(device.id)) {
                        sinkAdded = true
                    }
                }
                if (sinkAdded) {
                    onBluetoothRouteChanged()
                    onOutputDevicesChanged()
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                var sinkRemoved = false
                removedDevices?.forEach { device ->
                    if (device.isSink && knownSinkIds.remove(device.id)) {
                        sinkRemoved = true
                    }
                }
                if (sinkRemoved) {
                    onBluetoothRouteChanged()
                    onOutputDevicesChanged()
                }
            }
        }
        manager.registerAudioDeviceCallback(callback, handler)
        bluetoothAudioDelayRouteCallback = callback
        onBluetoothRouteChanged()
    }

    fun unregisterBluetoothAudioDelayWatcher() {
        val manager = audioManager ?: return
        val callback = bluetoothAudioDelayRouteCallback ?: return
        manager.unregisterAudioDeviceCallback(callback)
        bluetoothAudioDelayRouteCallback = null
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun requestAudioFocusModern(manager: AudioManager): Int {
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    // libmpv's ao_audiotrack may differ — here we always pretend to be music.
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setOnAudioFocusChangeListener(audioFocusChangeListener)
            .build()
        val result = manager.requestAudioFocus(request)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            audioFocusRequest = request
        }
        return result
    }

    @Suppress("DEPRECATION")
    private fun requestAudioFocusLegacy(manager: AudioManager): Int {
        return manager.requestAudioFocus(
            audioFocusChangeListener,
            STREAM_TYPE,
            AudioManager.AUDIOFOCUS_GAIN,
        )
    }

    private fun abandonAudioFocus(manager: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { abandonAudioFocusModern(manager, it) }
        } else {
            abandonAudioFocusLegacy(manager)
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun abandonAudioFocusModern(manager: AudioManager, request: AudioFocusRequest) {
        manager.abandonAudioFocusRequest(request)
    }

    @Suppress("DEPRECATION")
    private fun abandonAudioFocusLegacy(manager: AudioManager) {
        manager.abandonAudioFocus(audioFocusChangeListener)
    }
}
