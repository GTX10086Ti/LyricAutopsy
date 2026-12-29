package com.lyricautopsy.app.pronunciation

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Ticket 18: audio focus and the output route for one foreground headword
 * recording.
 *
 * A headword recording never fights for the speaker: it watches the output the
 * learner is already using from the moment it is prepared, takes transient focus
 * only at the handoff, and stops the moment focus or that output disappears,
 * even for a moment. It is never restarted on focus regain or reconnection, so a
 * lost Bluetooth headset cannot leak the rest of the word to the phone speaker.
 *
 * The gate is a seam so a device test can deliver the same losses with a
 * controllable double; [AndroidPronunciationAudioGate] is the real client.
 */
interface PronunciationAudioGate {
    interface Listener {
        /** The current output route disappeared; stop immediately. */
        fun onLost()
    }

    /**
     * Starts watching the output route while the recording is being prepared.
     * No focus is taken yet, so a preparing word cannot pause the song by
     * itself.
     */
    fun startWatching(listener: Listener)

    /** Takes transient focus for the handoff; false when it is denied. */
    fun acquireFocus(): Boolean

    /** Abandons focus and stops watching the route; safe to call twice. */
    fun release()

    /** The output to pin the recording to, or null when it cannot be resolved. */
    fun preferredOutputDevice(): AudioDeviceInfo? = null
}

/**
 * Real focus and route monitoring. Devices are only watched while a recording
 * is being prepared or is sounding, so nothing keeps a callback alive on the
 * idle reader.
 */
class AndroidPronunciationAudioGate(context: Context) : PronunciationAudioGate {
    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private var focusRequest: AudioFocusRequest? = null
    private var listener: PronunciationAudioGate.Listener? = null
    private var watchingDevices = false

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            // A removed sink is the wired or Bluetooth output that was carrying
            // the word. Report it at once: the player must stop before the next
            // sample could fall back to the phone speaker.
            if (removedDevices.any { it.isSink }) listener?.onLost()
        }
    }

    override fun startWatching(listener: PronunciationAudioGate.Listener) {
        this.listener = listener
        if (!watchingDevices) {
            audioManager.registerAudioDeviceCallback(deviceCallback, handler)
            watchingDevices = true
        }
    }

    override fun acquireFocus(): Boolean {
        abandonFocus()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(focusAttributes())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(
                AudioManager.OnAudioFocusChangeListener { change ->
                    // Ticket 18: any loss, including a transient one, ends the word.
                    if (change != AudioManager.AUDIOFOCUS_GAIN) listener?.onLost()
                },
                handler,
            )
            .build()
        val granted = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) focusRequest = request
        return granted
    }

    override fun release() {
        if (watchingDevices) {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
            watchingDevices = false
        }
        abandonFocus()
        listener = null
    }

    private fun abandonFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    override fun preferredOutputDevice(): AudioDeviceInfo? {
        val outputs = runCatching {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrDefault(emptyList())
        // Prefer the headset the learner chose over the built-in speaker, so a
        // recording is never silently rerouted while it is being prepared.
        return outputs.firstOrNull { it.type in HEADSET_TYPES }
            ?: outputs.firstOrNull { it.isSink }
    }

    private fun focusAttributes(): AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private companion object {
        val HEADSET_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
        )
    }
}
