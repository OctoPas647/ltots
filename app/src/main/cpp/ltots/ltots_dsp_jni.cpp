// The bridge between NativeDsp.kt and LToTS's native code: the signal processing itself is
// ltots_dsp_core (portable, shared with iOS), which cores a thread runs on is
// ltots_affinity_linux. Here: checking and pinning the Java arrays, and the screen-off power
// governor (which non-essential DSP is suspended).

#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <vector>
#include "ltots_affinity_linux.h"
#include "ltots_dsp_core.h"

namespace {

// ---- Power governor ---------------------------------------------------------------------------
//
// Screen off, nothing but the sound matters:
//  - Suspension: the live spectrum (VISUALS) and beat analysis (BEATS) stop at this level, so
//    no FFT for them runs whatever the Kotlin side asks for. A visual FFT returns at once with
//    silent bins; a beat FFT on a non-essential thread throws CancellationException, so a beat
//    map that was half worked out is dropped (never saved wrong) and redone with the screen on.
//  - Block size: the processors work in bigger blocks (fewer native calls, and the tape
//    resampler compacts its input far less often).
//  - Efficiency cores: the audio thread is pinned to the phone's lowest-capacity cluster.

constexpr int SUSPEND_VISUALS = 1;
constexpr int SUSPEND_BEATS = 2;
constexpr int THREAD_BACKGROUND = 1;    // always on the efficiency cores (pre-render, indexing)
constexpr int THREAD_NON_ESSENTIAL = 2; // its FFTs stop while BEATS is suspended

std::atomic<int> g_suspend{0};
std::atomic<int64_t> g_skipped{0};
thread_local int t_flags = 0;

bool beatsSuspendedHere() {
    return (t_flags & THREAD_NON_ESSENTIAL) && (g_suspend.load(std::memory_order_relaxed) & SUSPEND_BEATS);
}

void throwSuspended(JNIEnv* env) {
    g_skipped.fetch_add(1, std::memory_order_relaxed);
    jclass c = env->FindClass("java/util/concurrent/CancellationException");
    if (c) env->ThrowNew(c, "LToTS: non-essential DSP is suspended while the screen is off");
}

ltots_resampler* resampler(jlong h) { return (ltots_resampler*)(intptr_t)h; }
ltots_fft* fft(jlong h) { return (ltots_fft*)(intptr_t)h; }

} // namespace

extern "C" {

// ---- EQ ---------------------------------------------------------------------------------------

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_cascade(
        JNIEnv* env, jclass, jdoubleArray jx, jint frames, jint ch, jdouble gain,
        jdoubleArray jk, jdoubleArray jst, jint nsec) {
    if (frames <= 0 || ch <= 0 || nsec < 0) return;
    if (env->GetArrayLength(jx) < (jsize)((size_t)frames * ch) || env->GetArrayLength(jk) < nsec * 5 ||
        env->GetArrayLength(jst) < nsec * 2 * ch) return;
    double* x = (double*)env->GetPrimitiveArrayCritical(jx, nullptr);
    double* k = (double*)env->GetPrimitiveArrayCritical(jk, nullptr);
    double* st = (double*)env->GetPrimitiveArrayCritical(jst, nullptr);
    if (x && k && st) ltots_biquad_cascade(x, frames, ch, gain, k, st, nsec);
    if (st) env->ReleasePrimitiveArrayCritical(jst, st, 0);
    if (k) env->ReleasePrimitiveArrayCritical(jk, k, JNI_ABORT);
    if (x) env->ReleasePrimitiveArrayCritical(jx, x, 0);
}

// ---- Resampler --------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_ltots_app_audio_NativeDsp_resamplerCreate(JNIEnv*, jclass, jint ch, jdouble speed) {
    return (jlong)(intptr_t)ltots_resampler_create(ch, speed);
}

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_resamplerDestroy(JNIEnv*, jclass, jlong h) {
    ltots_resampler_destroy(resampler(h));
}

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_resamplerReset(JNIEnv*, jclass, jlong h) {
    ltots_resampler_reset(resampler(h));
}

JNIEXPORT jint JNICALL Java_com_ltots_app_audio_NativeDsp_resamplerProcess(
        JNIEnv* env, jclass, jlong h, jfloatArray jin, jint frames, jfloatArray jout, jint outCap, jboolean last) {
    // A released (or never made) resampler: nothing out, rather than a crash in native code.
    if (h == 0 || frames < 0 || outCap <= 0) return 0;
    ltots_resampler* r = resampler(h);
    const size_t ch = (size_t)ltots_resampler_channels(r);
    if (env->GetArrayLength(jin) < (jsize)((size_t)frames * ch)) return 0;
    if (env->GetArrayLength(jout) < (jsize)((size_t)outCap * ch)) return 0;
    float* in = (float*)env->GetPrimitiveArrayCritical(jin, nullptr);
    float* out = (float*)env->GetPrimitiveArrayCritical(jout, nullptr);
    int n = 0;
    if (in && out) n = ltots_resampler_process(r, in, frames, out, outCap, last);
    if (out) env->ReleasePrimitiveArrayCritical(jout, out, 0);
    if (in) env->ReleasePrimitiveArrayCritical(jin, in, JNI_ABORT);
    return n;
}

// ---- FFT --------------------------------------------------------------------------------------

JNIEXPORT jlong JNICALL Java_com_ltots_app_audio_NativeDsp_fftCreate(JNIEnv*, jclass, jint n) {
    return (jlong)(intptr_t)ltots_fft_create(n);
}

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_fftDestroy(JNIEnv*, jclass, jlong h) {
    ltots_fft_destroy(fft(h));
}

// Float, power of two, in place (the same convention as the Kotlin Fft class).
JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_fftFloat(JNIEnv* env, jclass, jlong h, jfloatArray jre, jfloatArray jim) {
    if (beatsSuspendedHere()) { throwSuspended(env); return; }
    if (h == 0) return;
    ltots_fft* P = fft(h);
    if (env->GetArrayLength(jre) < ltots_fft_size(P) || env->GetArrayLength(jim) < ltots_fft_size(P)) return;
    float* re = (float*)env->GetPrimitiveArrayCritical(jre, nullptr);
    float* im = (float*)env->GetPrimitiveArrayCritical(jim, nullptr);
    if (re && im) ltots_fft_forward_float(P, re, im);
    if (im) env->ReleasePrimitiveArrayCritical(jim, im, 0);
    if (re) env->ReleasePrimitiveArrayCritical(jre, re, 0);
}

// The live spectrum's whole step: window the samples out of the ring, FFT, magnitudes for the
// bins the bars use.
JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_spectrum(
        JNIEnv* env, jclass, jlong h, jfloatArray jring, jint mask, jlong start, jfloatArray jwin,
        jfloatArray jmags, jint binFrom, jint binTo, jfloat norm) {
    if (h == 0) return;
    ltots_fft* P = fft(h);
    if (!ltots_fft_has_float(P)) return;
    // Never read or write past the arrays (a wrong size would be a native crash, no report).
    if (binFrom < 0 || binTo > env->GetArrayLength(jmags) || binFrom > binTo) return;
    if (env->GetArrayLength(jwin) < ltots_fft_size(P) || env->GetArrayLength(jring) <= mask) return;
    if (g_suspend.load(std::memory_order_relaxed) & SUSPEND_VISUALS) {
        // Screen off: no window, no FFT, no square roots. The bars read silence and fall.
        g_skipped.fetch_add(1, std::memory_order_relaxed);
        float* mags = (float*)env->GetPrimitiveArrayCritical(jmags, nullptr);
        if (mags) {
            for (int k = binFrom; k < binTo; ++k) mags[k] = 0.f;
            env->ReleasePrimitiveArrayCritical(jmags, mags, 0);
        }
        return;
    }
    float* ring = (float*)env->GetPrimitiveArrayCritical(jring, nullptr);
    float* win = (float*)env->GetPrimitiveArrayCritical(jwin, nullptr);
    float* mags = (float*)env->GetPrimitiveArrayCritical(jmags, nullptr);
    if (ring && win && mags) ltots_fft_spectrum(P, ring, mask, start, win, mags, binFrom, binTo, norm);
    if (mags) env->ReleasePrimitiveArrayCritical(jmags, mags, 0);
    if (win) env->ReleasePrimitiveArrayCritical(jwin, win, JNI_ABORT);
    if (ring) env->ReleasePrimitiveArrayCritical(jring, ring, JNI_ABORT);
}

// Double, sizes of 2s and 3s, forward, in place (the same convention as MixedFft.forward).
JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_fftDouble(JNIEnv* env, jclass, jlong h, jdoubleArray jre, jdoubleArray jim) {
    if (beatsSuspendedHere()) { throwSuspended(env); return; }
    if (h == 0) return;
    ltots_fft* P = fft(h);
    if (!ltots_fft_has_double(P)) return;
    if (env->GetArrayLength(jre) < ltots_fft_size(P) || env->GetArrayLength(jim) < ltots_fft_size(P)) return;
    double* re = (double*)env->GetPrimitiveArrayCritical(jre, nullptr);
    double* im = (double*)env->GetPrimitiveArrayCritical(jim, nullptr);
    if (re && im) ltots_fft_forward_double(P, re, im);
    if (im) env->ReleasePrimitiveArrayCritical(jim, im, 0);
    if (re) env->ReleasePrimitiveArrayCritical(jre, re, 0);
}

// ---- Power governor ---------------------------------------------------------------------------

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_setSuspendMask(JNIEnv*, jclass, jint mask) {
    g_suspend.store(mask & (SUSPEND_VISUALS | SUSPEND_BEATS), std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL Java_com_ltots_app_audio_NativeDsp_suspendMask(JNIEnv*, jclass) {
    return g_suspend.load(std::memory_order_relaxed);
}

JNIEXPORT jlong JNICALL Java_com_ltots_app_audio_NativeDsp_skippedCount(JNIEnv*, jclass) {
    return (jlong)g_skipped.load(std::memory_order_relaxed);
}

// The calling thread: background work (pinned to the efficiency cores for good) and/or
// non-essential (its FFTs stop while beats are suspended).
JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_markThread(JNIEnv*, jclass, jint flags) {
    t_flags |= flags & (THREAD_BACKGROUND | THREAD_NON_ESSENTIAL);
    if (flags & THREAD_BACKGROUND) ltots::setThreadEfficiency(true);
}

JNIEXPORT void JNICALL Java_com_ltots_app_audio_NativeDsp_setBlockFrames(JNIEnv*, jclass, jint frames) {
    ltots_dsp_set_block_frames(frames);
}

JNIEXPORT jint JNICALL Java_com_ltots_app_audio_NativeDsp_blockFrames(JNIEnv*, jclass) {
    return ltots_dsp_block_frames();
}

JNIEXPORT jint JNICALL Java_com_ltots_app_audio_NativeDsp_setThreadEfficiency(JNIEnv*, jclass, jboolean efficient) {
    // A background thread asked to leave stays where it is.
    if (efficient != JNI_TRUE && (t_flags & THREAD_BACKGROUND)) return 0;
    return ltots::setThreadEfficiency(efficient == JNI_TRUE);
}

// Off the efficiency cores for a moment, a background thread too. True if it was on them.
JNIEXPORT jboolean JNICALL Java_com_ltots_app_audio_NativeDsp_liftPin(JNIEnv*, jclass) {
    return ltots::liftPin() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL Java_com_ltots_app_audio_NativeDsp_pickEfficiencyCores(JNIEnv* env, jclass, jlongArray jcap, jlong allowed) {
    const jsize n = std::min<jsize>(env->GetArrayLength(jcap), 64);
    std::vector<jlong> in((size_t)n);
    env->GetLongArrayRegion(jcap, 0, n, in.data());
    const std::vector<long> cap(in.begin(), in.end());
    return (jlong)ltots::pickEfficiencyCores(cap.data(), (int)n, (uint64_t)allowed);
}

// Whether a thread allowed only these cores is kept off the fast ones by Android itself (for tests).
JNIEXPORT jboolean JNICALL Java_com_ltots_app_audio_NativeDsp_alreadyEfficient(JNIEnv* env, jclass, jlongArray jcap, jlong allowed, jlong online) {
    const jsize n = std::min<jsize>(env->GetArrayLength(jcap), 64);
    std::vector<jlong> in((size_t)n);
    env->GetLongArrayRegion(jcap, 0, n, in.data());
    const std::vector<long> cap(in.begin(), in.end());
    return ltots::alreadyEfficient(cap.data(), (int)n, (uint64_t)allowed, (uint64_t)online) ? JNI_TRUE : JNI_FALSE;
}

// Whether the calling thread was on the efficiency cores before it was asked to be.
JNIEXPORT jboolean JNICALL Java_com_ltots_app_audio_NativeDsp_restrictedBySystem(JNIEnv*, jclass) {
    return ltots::restrictedBySystem() ? JNI_TRUE : JNI_FALSE;
}

// How many efficiency cores the phone has (0: all its cores are the same kind).
JNIEXPORT jint JNICALL Java_com_ltots_app_audio_NativeDsp_efficiencyCoreCount(JNIEnv*, jclass) {
    return ltots::efficiencyCores();
}

} // extern "C"
