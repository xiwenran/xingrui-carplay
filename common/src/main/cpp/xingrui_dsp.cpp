#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

#if defined(__ANDROID__) || defined(XINGRUI_DSP_BUILD_JNI)
#include <jni.h>
#endif

#if defined(__aarch64__) || defined(_M_ARM64)
#include <arm_neon.h>
#define XINGRUI_HAS_ARM64_NEON 1
#else
#define XINGRUI_HAS_ARM64_NEON 0
#endif

namespace xingrui::dsp {

constexpr int kEqBandCount = 10;
constexpr int kPresetCount = 12;
constexpr int kBlockFrames = 64;
constexpr float kPi = 3.14159265358979323846f;
constexpr float kInvS16Scale = 1.0f / 32768.0f;
constexpr float kS16MaxFloat = 32767.0f;
constexpr float kLimiterThreshold = 0.85f;
constexpr float kLimiterHeadroom = 1.0f - kLimiterThreshold;
constexpr float kInvLimiterHeadroom = 1.0f / kLimiterHeadroom;
constexpr float kDenormalThreshold = 1.0e-20f;

constexpr float kEqCenterFrequencies[kEqBandCount] = {
    32.0f, 64.0f, 125.0f, 250.0f, 500.0f,
    1000.0f, 2000.0f, 4000.0f, 8000.0f, 16000.0f
};

// 12 FineTune 10-band parametric EQ presets (32/64/125/250/500/1k/2k/4k/8k/16k Hz, in dB):
//  0 = FLAT_BYPASS, 1 = LOUDNESS, 2 = MOVIE, 3 = LATE_NIGHT,
//  4 = POP, 5 = BASS_BOOST, 6 = ROCK, 7 = ELECTRONIC,
//  8 = RNB, 9 = ACOUSTIC, 10 = VOCAL_CLARITY, 11 = PODCAST
constexpr float kPresetBandGainsDb[kPresetCount][kEqBandCount] = {
    {  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f }, // 0: FLAT_BYPASS
    {  5.0f,  4.0f,  2.0f,  0.0f, -2.0f, -2.0f,  0.0f,  2.0f,  4.0f,  5.0f }, // 1: LOUDNESS
    {  4.0f,  4.0f,  3.0f, -1.0f, -1.0f,  1.0f,  3.0f,  3.0f,  2.0f,  1.0f }, // 2: MOVIE
    { -6.0f, -4.0f, -2.0f,  0.0f,  0.0f,  1.0f,  2.0f,  2.0f,  1.0f,  0.0f }, // 3: LATE_NIGHT
    {  3.0f,  3.0f,  2.0f,  0.0f, -1.0f,  1.0f,  2.0f,  3.0f,  3.0f,  4.0f }, // 4: POP
    {  6.0f,  6.0f,  5.0f, -1.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f,  0.0f }, // 5: BASS_BOOST
    {  4.0f,  3.0f,  2.0f,  0.0f, -1.0f,  0.0f,  2.0f,  3.0f,  2.0f,  1.0f }, // 6: ROCK
    {  7.0f,  6.0f,  4.0f,  0.0f, -2.0f, -2.0f,  1.0f,  3.0f,  4.0f,  3.0f }, // 7: ELECTRONIC
    {  4.0f,  4.0f,  3.0f,  1.0f, -1.0f,  0.0f,  2.0f,  3.0f,  3.0f,  2.0f }, // 8: RNB
    {  0.0f,  1.0f,  2.0f,  2.0f,  1.0f,  0.0f,  1.0f,  2.0f,  2.0f,  1.0f }, // 9: ACOUSTIC
    { -4.0f, -2.0f, -1.0f, -3.0f,  0.0f,  2.0f,  4.0f,  4.0f,  1.0f,  0.0f }, // 10: VOCAL_CLARITY
    { -6.0f, -4.0f, -2.0f, -1.0f,  0.0f,  2.0f,  4.0f,  3.0f,  1.0f,  0.0f }  // 11: PODCAST
};

inline float clampFloat(float v, float lo, float hi) noexcept {
    if (!std::isfinite(v)) return lo;
    return v < lo ? lo : (v > hi ? hi : v);
}

inline float flushDenormal(float v) noexcept {
    return std::fabs(v) < kDenormalThreshold ? 0.0f : v;
}

// Smooth C1-continuous rational soft-tanh approximation:
// f(0)=0, f'(0)=1, f(+-3)=+-1, f'(+-3)=0, strictly monotonic on [-3, 3].
inline float softTanhScalar(float u) noexcept {
    if (u >= 3.0f) return 1.0f;
    if (u <= -3.0f) return -1.0f;
    const float u2 = u * u;
    return (u * (27.0f + u2)) / (27.0f + 9.0f * u2);
}

inline float softClipScalar(float x) noexcept {
    const float ax = std::fabs(x);
    if (ax <= kLimiterThreshold) {
        return x;
    }
    const float excess = (ax - kLimiterThreshold) * kInvLimiterHeadroom;
    const float compressed = kLimiterThreshold + kLimiterHeadroom * softTanhScalar(excess);
    return x >= 0.0f ? compressed : -compressed;
}

#if XINGRUI_HAS_ARM64_NEON
inline float32x4_t softClipNeon(float32x4_t x) noexcept {
    const float32x4_t vThresh = vdupq_n_f32(kLimiterThreshold);
    const float32x4_t vHeadroom = vdupq_n_f32(kLimiterHeadroom);
    const float32x4_t vInvHeadroom = vdupq_n_f32(kInvLimiterHeadroom);
    const float32x4_t vThree = vdupq_n_f32(3.0f);
    const float32x4_t vOne = vdupq_n_f32(1.0f);
    const float32x4_t v27 = vdupq_n_f32(27.0f);
    const float32x4_t v9 = vdupq_n_f32(9.0f);
    const float32x4_t vZero = vdupq_n_f32(0.0f);

    const float32x4_t ax = vabsq_f32(x);
    const uint32x4_t overMask = vcgtq_f32(ax, vThresh);

    // Compute excess = max(0, ax - T) / (1 - T), clamped to 3.0
    const float32x4_t rawExcess = vmulq_f32(vmaxq_f32(vsubq_f32(ax, vThresh), vZero), vInvHeadroom);
    const float32x4_t u = vminq_f32(rawExcess, vThree);
    const float32x4_t u2 = vmulq_f32(u, u);
    const float32x4_t num = vmulq_f32(u, vaddq_f32(v27, u2));
    const float32x4_t den = vfmaq_f32(v27, v9, u2);
    const float32x4_t t = vdivq_f32(num, den);
    const float32x4_t satT = vminq_f32(t, vOne);

    const float32x4_t magOut = vfmaq_f32(vThresh, vHeadroom, satT);
    const uint32x4_t negMask = vcltq_f32(x, vZero);
    const float32x4_t signedOut = vbslq_f32(negMask, vnegq_f32(magOut), magOut);
    return vbslq_f32(overMask, signedOut, x);
}
#endif

struct BiquadCoeffs {
    float b0 = 1.0f;
    float b1 = 0.0f;
    float b2 = 0.0f;
    float a1 = 0.0f;
    float a2 = 0.0f;
    bool active = false;
};

struct BiquadState {
    float z1 = 0.0f;
    float z2 = 0.0f;

    void reset() noexcept {
        z1 = 0.0f;
        z2 = 0.0f;
    }

    inline float process(float x, const BiquadCoeffs& c) noexcept {
        const float y = c.b0 * x + z1;
        z1 = flushDenormal(c.b1 * x - c.a1 * y + z2);
        z2 = flushDenormal(c.b2 * x - c.a2 * y);
        return y;
    }
};

enum class FilterKind {
    Peaking,
    LowShelf,
    HighShelf
};

inline BiquadCoeffs designBiquad(FilterKind kind, float sampleRate, float freqHz, float qOrSlope, float gainDb) noexcept {
    BiquadCoeffs out;
    if (std::fabs(gainDb) < 0.01f || sampleRate <= 0.0f) {
        return out;
    }
    const float nyquist = sampleRate * 0.49f;
    const float fc = clampFloat(freqHz, 10.0f, nyquist);
    const float w0 = 2.0f * kPi * fc / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float a = std::pow(10.0f, gainDb / 40.0f);

    float b0 = 1.0f;
    float b1 = 0.0f;
    float b2 = 0.0f;
    float a0 = 1.0f;
    float a1 = 0.0f;
    float a2 = 0.0f;

    if (kind == FilterKind::Peaking) {
        const float alpha = sinW0 / (2.0f * qOrSlope);
        b0 = 1.0f + alpha * a;
        b1 = -2.0f * cosW0;
        b2 = 1.0f - alpha * a;
        a0 = 1.0f + alpha / a;
        a1 = -2.0f * cosW0;
        a2 = 1.0f - alpha / a;
    } else if (kind == FilterKind::LowShelf) {
        const float sqrtA = std::sqrt(a);
        const float alpha = sinW0 * 0.5f * std::sqrt((a + 1.0f / a) * (1.0f / qOrSlope - 1.0f) + 2.0f);
        const float twoSqrtAAlpha = 2.0f * sqrtA * alpha;
        b0 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha);
        b1 = 2.0f * a * ((a - 1.0f) - (a + 1.0f) * cosW0);
        b2 = a * ((a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha);
        a0 = (a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha;
        a1 = -2.0f * ((a - 1.0f) + (a + 1.0f) * cosW0);
        a2 = (a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha;
    } else {
        const float sqrtA = std::sqrt(a);
        const float alpha = sinW0 * 0.5f * std::sqrt((a + 1.0f / a) * (1.0f / qOrSlope - 1.0f) + 2.0f);
        const float twoSqrtAAlpha = 2.0f * sqrtA * alpha;
        b0 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 + twoSqrtAAlpha);
        b1 = -2.0f * a * ((a - 1.0f) + (a + 1.0f) * cosW0);
        b2 = a * ((a + 1.0f) + (a - 1.0f) * cosW0 - twoSqrtAAlpha);
        a0 = (a + 1.0f) - (a - 1.0f) * cosW0 + twoSqrtAAlpha;
        a1 = 2.0f * ((a - 1.0f) - (a + 1.0f) * cosW0);
        a2 = (a + 1.0f) - (a - 1.0f) * cosW0 - twoSqrtAAlpha;
    }

    const float invA0 = 1.0f / a0;
    out.b0 = b0 * invA0;
    out.b1 = b1 * invA0;
    out.b2 = b2 * invA0;
    out.a1 = a1 * invA0;
    out.a2 = a2 * invA0;
    out.active = true;
    return out;
}

// 65Hz bandpass/low-shelf helper for dynamic sub-bass extraction
inline BiquadCoeffs designSubBassBandpass(float sampleRate) noexcept {
    BiquadCoeffs out;
    const float fc = clampFloat(65.0f, 20.0f, sampleRate * 0.45f);
    const float q = 0.707f;
    const float w0 = 2.0f * kPi * fc / sampleRate;
    const float cosW0 = std::cos(w0);
    const float sinW0 = std::sin(w0);
    const float alpha = sinW0 / (2.0f * q);

    const float b0 = alpha;
    const float b1 = 0.0f;
    const float b2 = -alpha;
    const float a0 = 1.0f + alpha;
    const float a1 = -2.0f * cosW0;
    const float a2 = 1.0f - alpha;
    const float invA0 = 1.0f / a0;

    out.b0 = b0 * invA0;
    out.b1 = b1 * invA0;
    out.b2 = b2 * invA0;
    out.a1 = a1 * invA0;
    out.a2 = a2 * invA0;
    out.active = true;
    return out;
}

struct DspConfig {
    bool enabled = true;
    int presetId = 0;
    float gainLinear = 1.0f;
    float stereoWidth = 1.0f;
    float bassBoostDb = 0.0f;
    float customBandOffsetsDb[kEqBandCount] = {0};
};

class BoomDspCore {
public:
    explicit BoomDspCore(int sampleRate) noexcept
        : sampleRate_(clampSampleRate(sampleRate)) {
        configDirty_.store(false, std::memory_order_relaxed);
        pendingConfig_ = DspConfig{};
        activeConfig_ = pendingConfig_;
        subBassFilter_ = designSubBassBandpass(static_cast<float>(sampleRate_));
        rebuildDerivedParams();
        resetState();
    }

    void configure(bool enabled, int presetId, float gainLinear, float stereoWidth, float bassBoostDb) noexcept {
        acquireConfigWriteLock();
        pendingConfig_.enabled = enabled;
        pendingConfig_.presetId = (presetId >= 0 && presetId < kPresetCount) ? presetId : 0;
        pendingConfig_.gainLinear = clampFloat(gainLinear, 1.0f, 2.5f);
        pendingConfig_.stereoWidth = clampFloat(stereoWidth, 0.5f, 1.8f);
        pendingConfig_.bassBoostDb = clampFloat(bassBoostDb, 0.0f, 9.0f);
        configDirty_.store(true, std::memory_order_release);
        releaseConfigWriteLock();
    }

    void setCustomBandOffset(int bandIndex, float gainDb) noexcept {
        if (bandIndex < 0 || bandIndex >= kEqBandCount) return;
        acquireConfigWriteLock();
        pendingConfig_.customBandOffsetsDb[bandIndex] = clampFloat(gainDb, -12.0f, 12.0f);
        configDirty_.store(true, std::memory_order_release);
        releaseConfigWriteLock();
    }

    void resetState() noexcept {
        acquireProcessLock();
        resetStateUnlocked();
        releaseProcessLock();
    }

    // In-place zero-allocation stereo 16-bit little-endian PCM processing.
    // Returns number of processed stereo frames.
    int processPcm16Stereo(uint8_t* bytes, int byteCount) noexcept {
        if (bytes == nullptr || byteCount < 4) return 0;
        acquireProcessLock();
        syncConfigIfNeeded();

        const int totalFrames = byteCount / 4;
        if (isPureBypass_) {
            releaseProcessLock();
            return totalFrames;
        }

        alignas(16) int16_t blockPcm[kBlockFrames * 2];
        alignas(16) float bufL[kBlockFrames];
        alignas(16) float bufR[kBlockFrames];

        int processed = 0;
        while (processed < totalFrames) {
            const int n = std::min(kBlockFrames, totalFrames - processed);
            uint8_t* chunkPtr = bytes + processed * 4;
            const std::size_t chunkBytes = static_cast<std::size_t>(n) * 4u;
            std::memcpy(blockPcm, chunkPtr, chunkBytes);

            // 1. Deinterleave S16LE -> float [-1, 1]
            deinterleaveS16ToFloat(blockPcm, bufL, bufR, n);

            // 2. Stage 1: 65Hz Dynamic Sub-Bass Compensation
            if (bassBoostLinearMax_ > 0.001f) {
                for (int i = 0; i < n; ++i) {
                    const float subL = subBassStateL_.process(bufL[i], subBassFilter_);
                    const float subR = subBassStateR_.process(bufR[i], subBassFilter_);
                    const float energy = 0.5f * (std::fabs(subL) + std::fabs(subR));
                    const float coeff = energy > subBassEnvelope_ ? envAttack_ : envRelease_;
                    subBassEnvelope_ = flushDenormal(subBassEnvelope_ + coeff * (energy - subBassEnvelope_));
                    // Dynamic attenuation prevents cabin door rattle on heavy sub-bass peaks
                    const float dynScale = 1.0f / (1.0f + 2.5f * subBassEnvelope_);
                    const float boost = bassBoostLinearMax_ * dynScale;
                    bufL[i] += subL * boost;
                    bufR[i] += subR * boost;
                }
            }

            // 3. Stage 2: 10-band Biquad Parametric EQ (Geely Xingrui 8-speaker)
            if (hasActiveEq_) {
                for (int band = 0; band < kEqBandCount; ++band) {
                    const BiquadCoeffs& c = eqCoeffs_[band];
                    if (!c.active) continue;
                    BiquadState& sL = eqStateL_[band];
                    BiquadState& sR = eqStateR_[band];
                    for (int i = 0; i < n; ++i) {
                        bufL[i] = sL.process(bufL[i], c);
                        bufR[i] = sR.process(bufR[i], c);
                    }
                }
            }

            // 4. Stage 3 + 4: Mid/Side 3D stereo widening + 1.0x~2.5x loudness gain + soft-clipping limiter
            applyStereoGainAndSoftLimiter(bufL, bufR, n);

            // 5. Interleave float -> S16LE in-place
            interleaveFloatToS16(bufL, bufR, blockPcm, n);
            std::memcpy(chunkPtr, blockPcm, chunkBytes);

            processed += n;
        }
        releaseProcessLock();
        return totalFrames;
    }

private:
    void resetStateUnlocked() noexcept {
        subBassStateL_.reset();
        subBassStateR_.reset();
        subBassEnvelope_ = 0.0f;
        for (int i = 0; i < kEqBandCount; ++i) {
            eqStateL_[i].reset();
            eqStateR_[i].reset();
        }
    }

    static int clampSampleRate(int sr) noexcept {
        if (sr < 8000) return 48000;
        if (sr > 192000) return 192000;
        return sr;
    }

    void syncConfigIfNeeded() noexcept {
        if (!configDirty_.load(std::memory_order_acquire)) {
            return;
        }
        acquireConfigWriteLock();
        activeConfig_ = pendingConfig_;
        configDirty_.store(false, std::memory_order_relaxed);
        releaseConfigWriteLock();
        rebuildDerivedParams();
    }

    void rebuildDerivedParams() noexcept {
        const float sr = static_cast<float>(sampleRate_);
        envAttack_ = 1.0f - std::exp(-1.0f / (sr * 0.008f));   // 8ms attack
        envRelease_ = 1.0f - std::exp(-1.0f / (sr * 0.120f));  // 120ms release

        const float bassDb = activeConfig_.bassBoostDb;
        bassBoostLinearMax_ = (bassDb > 0.01f) ? (std::pow(10.0f, bassDb / 20.0f) - 1.0f) : 0.0f;

        bool anyEqActive = false;
        const int pid = activeConfig_.presetId;
        for (int i = 0; i < kEqBandCount; ++i) {
            const float totalDb = clampFloat(
                kPresetBandGainsDb[pid][i] + activeConfig_.customBandOffsetsDb[i],
                -15.0f,
                15.0f
            );
            FilterKind kind = FilterKind::Peaking;
            float q = 1.414f;
            if (i == 0) {
                kind = FilterKind::LowShelf;
                q = 1.0f;
            } else if (i == kEqBandCount - 1) {
                kind = FilterKind::HighShelf;
                q = 1.0f;
            }
            eqCoeffs_[i] = designBiquad(kind, sr, kEqCenterFrequencies[i], q, totalDb);
            if (eqCoeffs_[i].active) {
                anyEqActive = true;
            }
        }
        hasActiveEq_ = anyEqActive;

        const bool neutralGain = std::fabs(activeConfig_.gainLinear - 1.0f) < 1.0e-4f;
        const bool neutralWidth = std::fabs(activeConfig_.stereoWidth - 1.0f) < 1.0e-4f;
        const bool neutralBass = bassBoostLinearMax_ <= 0.001f;
        isPureBypass_ = (!activeConfig_.enabled) || (!hasActiveEq_ && neutralGain && neutralWidth && neutralBass);
    }

    static void deinterleaveS16ToFloat(const int16_t* src, float* dstL, float* dstR, int frames) noexcept {
        int i = 0;
#if XINGRUI_HAS_ARM64_NEON
        const float32x4_t vScale = vdupq_n_f32(kInvS16Scale);
        for (; i + 8 <= frames; i += 8) {
            const int16x8x2_t lr = vld2q_s16(src + i * 2);
            const int32x4_t lLo = vmovl_s16(vget_low_s16(lr.val[0]));
            const int32x4_t lHi = vmovl_high_s16(lr.val[0]);
            const int32x4_t rLo = vmovl_s16(vget_low_s16(lr.val[1]));
            const int32x4_t rHi = vmovl_high_s16(lr.val[1]);
            vst1q_f32(dstL + i, vmulq_f32(vcvtq_f32_s32(lLo), vScale));
            vst1q_f32(dstL + i + 4, vmulq_f32(vcvtq_f32_s32(lHi), vScale));
            vst1q_f32(dstR + i, vmulq_f32(vcvtq_f32_s32(rLo), vScale));
            vst1q_f32(dstR + i + 4, vmulq_f32(vcvtq_f32_s32(rHi), vScale));
        }
#endif
        for (; i < frames; ++i) {
            dstL[i] = static_cast<float>(src[i * 2]) * kInvS16Scale;
            dstR[i] = static_cast<float>(src[i * 2 + 1]) * kInvS16Scale;
        }
    }

    void applyStereoGainAndSoftLimiter(float* bufL, float* bufR, int frames) const noexcept {
        const float width = activeConfig_.stereoWidth;
        const float gain = activeConfig_.gainLinear;
        int i = 0;
#if XINGRUI_HAS_ARM64_NEON
        const float32x4_t vHalf = vdupq_n_f32(0.5f);
        const float32x4_t vWidth = vdupq_n_f32(width);
        const float32x4_t vGain = vdupq_n_f32(gain);
        for (; i + 4 <= frames; i += 4) {
            const float32x4_t l = vld1q_f32(bufL + i);
            const float32x4_t r = vld1q_f32(bufR + i);
            const float32x4_t mid = vmulq_f32(vaddq_f32(l, r), vHalf);
            const float32x4_t side = vmulq_f32(vmulq_f32(vsubq_f32(l, r), vHalf), vWidth);
            const float32x4_t outL = softClipNeon(vmulq_f32(vaddq_f32(mid, side), vGain));
            const float32x4_t outR = softClipNeon(vmulq_f32(vsubq_f32(mid, side), vGain));
            vst1q_f32(bufL + i, outL);
            vst1q_f32(bufR + i, outR);
        }
#endif
        for (; i < frames; ++i) {
            const float l = bufL[i];
            const float r = bufR[i];
            const float mid = 0.5f * (l + r);
            const float side = 0.5f * (l - r) * width;
            bufL[i] = softClipScalar((mid + side) * gain);
            bufR[i] = softClipScalar((mid - side) * gain);
        }
    }

    static void interleaveFloatToS16(const float* srcL, const float* srcR, int16_t* dst, int frames) noexcept {
        int i = 0;
#if XINGRUI_HAS_ARM64_NEON
        const float32x4_t vScale = vdupq_n_f32(kS16MaxFloat);
        const float32x4_t vMin = vdupq_n_f32(-kS16MaxFloat);
        const float32x4_t vMax = vdupq_n_f32(kS16MaxFloat);
        for (; i + 8 <= frames; i += 8) {
            const float32x4_t l0 = vminq_f32(vmaxq_f32(vmulq_f32(vld1q_f32(srcL + i), vScale), vMin), vMax);
            const float32x4_t l1 = vminq_f32(vmaxq_f32(vmulq_f32(vld1q_f32(srcL + i + 4), vScale), vMin), vMax);
            const float32x4_t r0 = vminq_f32(vmaxq_f32(vmulq_f32(vld1q_f32(srcR + i), vScale), vMin), vMax);
            const float32x4_t r1 = vminq_f32(vmaxq_f32(vmulq_f32(vld1q_f32(srcR + i + 4), vScale), vMin), vMax);

            const int16x4_t l0s = vqmovn_s32(vcvtnq_s32_f32(l0));
            const int16x4_t l1s = vqmovn_s32(vcvtnq_s32_f32(l1));
            const int16x4_t r0s = vqmovn_s32(vcvtnq_s32_f32(r0));
            const int16x4_t r1s = vqmovn_s32(vcvtnq_s32_f32(r1));

            int16x8x2_t out;
            out.val[0] = vcombine_s16(l0s, l1s);
            out.val[1] = vcombine_s16(r0s, r1s);
            vst2q_s16(dst + i * 2, out);
        }
#endif
        for (; i < frames; ++i) {
            const float fl = clampFloat(srcL[i] * kS16MaxFloat, -kS16MaxFloat, kS16MaxFloat);
            const float fr = clampFloat(srcR[i] * kS16MaxFloat, -kS16MaxFloat, kS16MaxFloat);
            dst[i * 2] = static_cast<int16_t>(std::lrintf(fl));
            dst[i * 2 + 1] = static_cast<int16_t>(std::lrintf(fr));
        }
    }

    void acquireConfigWriteLock() noexcept {
        while (configWriteLock_.test_and_set(std::memory_order_acquire)) {
        }
    }

    void releaseConfigWriteLock() noexcept {
        configWriteLock_.clear(std::memory_order_release);
    }

    void acquireProcessLock() noexcept {
        while (processLock_.test_and_set(std::memory_order_acquire)) {
        }
    }

    void releaseProcessLock() noexcept {
        processLock_.clear(std::memory_order_release);
    }

    int sampleRate_;
    std::atomic_flag configWriteLock_ = ATOMIC_FLAG_INIT;
    std::atomic_flag processLock_ = ATOMIC_FLAG_INIT;
    std::atomic<bool> configDirty_{false};
    DspConfig pendingConfig_{};
    DspConfig activeConfig_{};

    BiquadCoeffs subBassFilter_{};
    BiquadState subBassStateL_{};
    BiquadState subBassStateR_{};
    float subBassEnvelope_{0.0f};
    float envAttack_{0.0f};
    float envRelease_{0.0f};
    float bassBoostLinearMax_{0.0f};

    BiquadCoeffs eqCoeffs_[kEqBandCount]{};
    BiquadState eqStateL_[kEqBandCount]{};
    BiquadState eqStateR_[kEqBandCount]{};
    bool hasActiveEq_{false};
    bool isPureBypass_{false};
};

} // namespace xingrui::dsp

#if defined(__ANDROID__) || defined(XINGRUI_DSP_BUILD_JNI)

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeCreate(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jint sampleRate
) {
    auto* core = new xingrui::dsp::BoomDspCore(static_cast<int>(sampleRate));
    return reinterpret_cast<jlong>(core);
}

JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeDestroy(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return;
    auto* core = reinterpret_cast<xingrui::dsp::BoomDspCore*>(handle);
    delete core;
}

JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeConfigure(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jboolean enabled,
    jint presetId,
    jfloat gainLinear,
    jfloat stereoWidth,
    jfloat bassBoostDb
) {
    if (handle == 0) return;
    auto* core = reinterpret_cast<xingrui::dsp::BoomDspCore*>(handle);
    core->configure(
        enabled == JNI_TRUE,
        static_cast<int>(presetId),
        static_cast<float>(gainLinear),
        static_cast<float>(stereoWidth),
        static_cast<float>(bassBoostDb)
    );
}

JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeSetEqBandGain(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle,
    jint bandIndex,
    jfloat gainDb
) {
    if (handle == 0) return;
    auto* core = reinterpret_cast<xingrui::dsp::BoomDspCore*>(handle);
    core->setCustomBandOffset(static_cast<int>(bandIndex), static_cast<float>(gainDb));
}

JNIEXPORT void JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeResetState(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return;
    auto* core = reinterpret_cast<xingrui::dsp::BoomDspCore*>(handle);
    core->resetState();
}

JNIEXPORT jint JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeProcessPcm16(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jbyteArray buffer,
    jint offset,
    jint byteCount
) {
    if (handle == 0 || buffer == nullptr || offset < 0 || byteCount <= 0) {
        return 0;
    }
    const jsize arrayLen = env->GetArrayLength(buffer);
    if (offset > arrayLen || byteCount > arrayLen - offset) {
        return 0;
    }
    auto* core = reinterpret_cast<xingrui::dsp::BoomDspCore*>(handle);
    auto* raw = static_cast<uint8_t*>(env->GetPrimitiveArrayCritical(buffer, nullptr));
    if (raw == nullptr) {
        return 0;
    }
    const int processedFrames = core->processPcm16Stereo(raw + offset, static_cast<int>(byteCount));
    env->ReleasePrimitiveArrayCritical(buffer, raw, 0);
    return static_cast<jint>(processedFrames);
}

JNIEXPORT jboolean JNICALL
Java_com_shilapi_xcertplay_xingrui_audio_BoomDspNative_nativeIsNeonCompiled(
    JNIEnv* /*env*/,
    jclass /*clazz*/
) {
    return XINGRUI_HAS_ARM64_NEON ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"

#endif
