package com.aurawave.dsp

/**
 * Thin JNI bridge to the embedded SoundBrain C++20 64-bit mastering engine (`libaurawave_dsp.so`).
 * Pure in-process execution — zero Oboe stream, zero IPC, zero heap allocations per audio block.
 */
object NativeAuraWaveDsp {
    val isLibraryLoaded: Boolean =
        try {
            System.loadLibrary("aurawave_dsp")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }

    fun createOrZero(): Long = if (isLibraryLoaded) nativeCreate() else 0L

    external fun nativeCreate(): Long

    external fun nativePrepare(
        handle: Long,
        sampleRate: Int,
    )

    external fun nativeReset(handle: Long)

    external fun nativeDestroy(handle: Long)

    external fun nativeSetParams(
        handle: Long,
        modeId: Int,
        deviceClassId: Int,
        volumeFraction: Float,
        trackEpoch: Int,
        ceilingMode: Int,
    )

    external fun nativeProcessFloat(
        handle: Long,
        buffer: FloatArray,
        numFrames: Int,
        channels: Int,
    )

    external fun nativeProcessPcm16(
        handle: Long,
        buffer: ShortArray,
        numFrames: Int,
        channels: Int,
    )
}
