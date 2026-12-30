package dev.riichi.table

import androidx.annotation.Keep

/** Decodes a bundled loop on the music worker. Each frame is a pair of 48 kHz PCM16 samples. */
@Keep
internal object MusicDecoder {
    init { System.loadLibrary("table") }

    // stb_vorbis initializes a shared CRC lookup table when opening a stream.
    @Synchronized
    external fun decode(input: ByteArray, frames: Int): ShortArray
}
