package com.wynime.app.videoplayer.player

import kotlin.time.Duration

object PlayerBufferPolicy {
    val forward: Duration get() = platformPlayerBufferDuration
    val backward: Duration get() = platformPlayerBufferDuration

    const val MPV_MAX_BYTES_PER_DIRECTION: Long = 128L * 1024 * 1024

    /**
     * ExoPlayer forward-buffer byte budget. Without it, 30s at a high
     * bitrate is unbounded memory on low-RAM phones. Media3 still
     * prioritizes the time thresholds by default, so this is the target
     * allocation size, not a hard stop that would starve playback.
     */
    const val EXO_TARGET_BUFFER_BYTES: Int = 64 * 1024 * 1024
}

internal expect val platformPlayerBufferDuration: Duration
