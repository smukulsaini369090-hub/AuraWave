#include "dsp/DspParams.hpp"
#include "dsp/SoundBrainDspCore.hpp"

#include <jni.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <memory>

namespace {

using soundbrain::dsp::DspParamsSnapshot;
using soundbrain::dsp::MasteringPreset;
using soundbrain::dsp::OutputCeilingMode;
using soundbrain::dsp::SoundBrainDspCore;

constexpr size_t kChunkFrames = 1024;
constexpr size_t kChunkFloats = kChunkFrames * 2;

struct EmbeddedDspHandle {
    SoundBrainDspCore core{};
    std::array<float, kChunkFloats> scratch{};
    std::array<int16_t, kChunkFloats> pcm16Scratch{};
    uint32_t ditherState = 0x9E3779B9U;
    double sampleRate = 48000.0;
    size_t bypassFadeRemaining = 0;
    bool lastBypass = false;

    std::atomic<int32_t> modeId{static_cast<int32_t>(MasteringPreset::Auto)};
    std::atomic<int32_t> deviceClassId{
        static_cast<int32_t>(soundbrain::dsp::DeviceAcousticClass::GenericBluetoothFallback)
    };
    std::atomic<float> volumeFraction{0.7f};
    std::atomic<int32_t> trackEpoch{0};
    std::atomic<int32_t> ceilingMode{static_cast<int32_t>(OutputCeilingMode::BluetoothShield)};

    inline float nextTpdfLsb() noexcept {
        auto nextU = [&]() noexcept -> float {
            uint32_t x = ditherState;
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            ditherState = x;
            return static_cast<float>(x >> 8) * (1.0f / 16777216.0f);
        };
        return nextU() - nextU();
    }

    DspParamsSnapshot buildSnapshot() const noexcept {
        const int32_t rawMode = std::clamp(modeId.load(std::memory_order_acquire), 0, 6);
        DspParamsSnapshot p = DspParamsSnapshot::forPreset(static_cast<MasteringPreset>(rawMode));
        p.deviceClassId = std::clamp(deviceClassId.load(std::memory_order_acquire), 0, 6);
        p.volumeFraction = std::clamp(volumeFraction.load(std::memory_order_acquire), 0.0f, 1.0f);
        p.trackEpoch = std::max(0, trackEpoch.load(std::memory_order_acquire));
        p.ceilingMode = static_cast<OutputCeilingMode>(
            std::clamp(ceilingMode.load(std::memory_order_acquire), 0, 2)
        );
        p.sanitize();
        return p;
    }
};

inline EmbeddedDspHandle* fromHandle(jlong handle) noexcept {
    return reinterpret_cast<EmbeddedDspHandle*>(static_cast<uintptr_t>(handle));
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeCreate(JNIEnv*, jobject) {
    auto* handle = new (std::nothrow) EmbeddedDspHandle();
    if (handle == nullptr) return 0L;
    handle->core.prepare(48000.0);
    return static_cast<jlong>(reinterpret_cast<uintptr_t>(handle));
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativePrepare(JNIEnv*, jobject, jlong handle, jint sampleRate) {
    auto* h = fromHandle(handle);
    if (h == nullptr) return;
    const double sr = (sampleRate >= 8000 && sampleRate <= 192000) ? static_cast<double>(sampleRate) : 48000.0;
    h->sampleRate = sr;
    h->bypassFadeRemaining = 0;
    h->core.prepare(sr);
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeReset(JNIEnv*, jobject, jlong handle) {
    auto* h = fromHandle(handle);
    if (h == nullptr) return;
    h->core.resetStates();
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    delete fromHandle(handle);
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeSetParams(
    JNIEnv*,
    jobject,
    jlong handle,
    jint modeId,
    jint deviceClassId,
    jfloat volumeFraction,
    jint trackEpoch,
    jint ceilingMode
) {
    auto* h = fromHandle(handle);
    if (h == nullptr) return;
    h->modeId.store(std::clamp(static_cast<int32_t>(modeId), 0, 6), std::memory_order_release);
    h->deviceClassId.store(std::clamp(static_cast<int32_t>(deviceClassId), 0, 6), std::memory_order_release);
    const float safeVol = std::isfinite(volumeFraction) ? std::clamp(volumeFraction, 0.0f, 1.0f) : 0.7f;
    h->volumeFraction.store(safeVol, std::memory_order_release);
    h->trackEpoch.store(std::max<int32_t>(0, static_cast<int32_t>(trackEpoch)), std::memory_order_release);
    h->ceilingMode.store(std::clamp(static_cast<int32_t>(ceilingMode), 0, 2), std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeProcessFloat(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray buffer,
    jint numFrames,
    jint channels
) {
    auto* h = fromHandle(handle);
    if (h == nullptr || buffer == nullptr || numFrames <= 0 || (channels != 1 && channels != 2)) return;
    const DspParamsSnapshot params = h->buildSnapshot();
    const size_t totalFrames = static_cast<size_t>(numFrames);
    const jint ch = channels;

    size_t offset = 0;
    while (offset < totalFrames) {
        const size_t n = std::min(kChunkFrames, totalFrames - offset);
        const jsize srcStart = static_cast<jsize>(offset * static_cast<size_t>(ch));
        const jsize srcCount = static_cast<jsize>(n * static_cast<size_t>(ch));

        env->GetFloatArrayRegion(buffer, srcStart, srcCount, h->scratch.data());
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return;
        }
        if (ch == 1) {
            for (size_t i = n; i-- > 0;) {
                const float s = h->scratch[i];
                h->scratch[i * 2] = s;
                h->scratch[i * 2 + 1] = s;
            }
        }
        (void)h->core.processBlock(h->scratch.data(), n, params);
        if (ch == 1) {
            for (size_t i = 0; i < n; ++i) {
                h->scratch[i] = 0.5f * (h->scratch[i * 2] + h->scratch[i * 2 + 1]);
            }
        }
        env->SetFloatArrayRegion(buffer, srcStart, srcCount, h->scratch.data());
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return;
        }
        offset += n;
    }
}

JNIEXPORT void JNICALL
Java_com_aurawave_dsp_NativeAuraWaveDsp_nativeProcessPcm16(
    JNIEnv* env,
    jobject,
    jlong handle,
    jshortArray buffer,
    jint numFrames,
    jint channels
) {
    auto* h = fromHandle(handle);
    if (h == nullptr || buffer == nullptr || numFrames <= 0 || (channels != 1 && channels != 2)) return;
    const DspParamsSnapshot params = h->buildSnapshot();
    const bool bypass = params.bypass;
    const size_t totalFrames = static_cast<size_t>(numFrames);
    const jint ch = channels;
    constexpr float kInvPcm16 = 1.0f / 32768.0f;
    constexpr float kPcm16Scale = 32767.0f;

    size_t offset = 0;
    while (offset < totalFrames) {
        const size_t n = std::min(kChunkFrames, totalFrames - offset);
        const jsize srcStart = static_cast<jsize>(offset * static_cast<size_t>(ch));
        const jsize srcCount = static_cast<jsize>(n * static_cast<size_t>(ch));

        env->GetShortArrayRegion(buffer, srcStart, srcCount, h->pcm16Scratch.data());
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return;
        }
        if (bypass && !h->lastBypass) {
            h->bypassFadeRemaining = static_cast<size_t>(std::ceil(h->sampleRate * 0.030));
        }
        h->lastBypass = bypass;
        if (bypass && h->bypassFadeRemaining == 0) {
            // Bit-exact Pure Direct pass-through once the 30 ms fade-out settles.
            offset += n;
            continue;
        }
        if (bypass) {
            h->bypassFadeRemaining = (n >= h->bypassFadeRemaining) ? 0 : (h->bypassFadeRemaining - n);
        }
        if (ch == 1) {
            for (size_t i = 0; i < n; ++i) {
                const float s = static_cast<float>(h->pcm16Scratch[i]) * kInvPcm16;
                h->scratch[i * 2] = s;
                h->scratch[i * 2 + 1] = s;
            }
        } else {
            for (size_t i = 0; i < n * 2; ++i) {
                h->scratch[i] = static_cast<float>(h->pcm16Scratch[i]) * kInvPcm16;
            }
        }

        (void)h->core.processBlock(h->scratch.data(), n, params);

        if (ch == 1) {
            for (size_t i = 0; i < n; ++i) {
                const float m = 0.5f * (h->scratch[i * 2] + h->scratch[i * 2 + 1]);
                const float scaled = std::clamp(m * kPcm16Scale + h->nextTpdfLsb(), -32768.0f, 32767.0f);
                h->pcm16Scratch[i] = static_cast<int16_t>(std::lrintf(scaled));
            }
        } else {
            for (size_t i = 0; i < n * 2; ++i) {
                const float scaled = std::clamp(h->scratch[i] * kPcm16Scale + h->nextTpdfLsb(), -32768.0f, 32767.0f);
                h->pcm16Scratch[i] = static_cast<int16_t>(std::lrintf(scaled));
            }
        }
        env->SetShortArrayRegion(buffer, srcStart, srcCount, h->pcm16Scratch.data());
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return;
        }
        offset += n;
    }
}

} // extern "C"
