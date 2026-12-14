package com.doro.terminal.shell.linux

import java.io.Closeable
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Fan-out point for the desktop's fixed-format PulseAudio output.
 *
 * The local AudioTrack remains the default consumer. When the remote page asks
 * for computer-speaker audio, the bridge stops writing to AudioTrack and the
 * remote server receives the same S16LE stereo PCM through this object.
 */
internal object ContainerAudioOutput {
    const val SAMPLE_RATE = 44_100
    const val CHANNELS = 2

    fun interface Listener {
        fun onPcm(samples: ByteArray)
    }

    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile
    var remoteEnabled: Boolean = false

    fun routeToRemote(enabled: Boolean) {
        remoteEnabled = enabled
    }

    fun addListener(listener: Listener): Closeable {
        listeners += listener
        return Closeable { listeners -= listener }
    }

    fun publish(samples: ByteArray) {
        if (!remoteEnabled || listeners.isEmpty()) return
        listeners.forEach { listener ->
            runCatching { listener.onPcm(samples) }
        }
    }
}
