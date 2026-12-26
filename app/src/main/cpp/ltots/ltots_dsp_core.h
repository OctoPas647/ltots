/*
 * ltots_dsp_core: LToTS's own signal processing as a plain C library, the same code on every
 * platform. No JNI, no Android, no Linux: it needs a C++17 compiler and nothing else, and uses
 * NEON by itself on 64-bit ARM (phones, iPhones, Apple silicon).
 *
 *  - Android reaches it through ltots_dsp_jni.cpp (NativeDsp.kt).
 *  - iOS includes this header straight from Swift (bridging header or module map) or
 *    Objective-C++. See CMakeLists.txt next to this file for the static library.
 *
 * Nothing here locks or, once an object is made, logs or throws. One object (a resampler, an FFT
 * plan) belongs to one thread at a time. Sizes are the caller's promise: buffers have to be as
 * long as each function says. Functions taking an object accept NULL and then do nothing.
 */
#ifndef LTOTS_DSP_CORE_H
#define LTOTS_DSP_CORE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ---- EQ: a cascade of biquads (transposed direct form II), double precision ----------------- */

/*
 * Runs interleaved x (frames * channels samples, in place) through gain and then every section.
 *   coefs: 5 per section: b0, b1, b2, a1, a2 (a0 = 1).
 *   state: 2 * channels per section: z1 of each channel, then z2 of each channel. Zero it to
 *          start; it's updated, so the next block carries on where this one ended.
 * Stereo with up to 64 sections uses NEON on 64-bit ARM (left and right in one register).
 */
void ltots_biquad_cascade(double* x, int frames, int channels, double gain,
                          const double* coefs, double* state, int sections);

/* The same without NEON: what other processors run, and the reference to compare NEON with. */
void ltots_biquad_cascade_scalar(double* x, int frames, int channels, double gain,
                                 const double* coefs, double* state, int sections);

/* ---- Resampler: Kaiser-windowed sinc, for tape-style speed (pitch and speed together) ------- */

typedef struct ltots_resampler ltots_resampler;

/* For interleaved audio played speed times as fast (above 0, up to 1000). NULL if it can't be made. */
ltots_resampler* ltots_resampler_create(int channels, double speed);
void ltots_resampler_destroy(ltots_resampler* r);
/* Back to the start of a song. */
void ltots_resampler_reset(ltots_resampler* r);
int ltots_resampler_channels(const ltots_resampler* r);
/*
 * Takes frames of input and writes the output frames that are ready, at most out_capacity (in
 * frames); returns how many. Input that wasn't used yet is kept for the next call. last (not 0):
 * the end of the song, so the output finishes at exactly input / speed frames.
 */
int ltots_resampler_process(ltots_resampler* r, const float* in, int frames,
                            float* out, int out_capacity, int last);

/*
 * How many frames of used-up input a resampler gathers before it drops them, for all resamplers
 * (1024 unless set; kept within 64..65536). Bigger costs less work per second, smaller less
 * memory; the sound is the same. Any thread.
 */
void ltots_dsp_set_block_frames(int frames);
int ltots_dsp_block_frames(void);

/* ---- FFT ------------------------------------------------------------------------------------ */

typedef struct ltots_fft ltots_fft;

/*
 * A plan for size n (>= 1). Powers of two can be run in float, sizes made only of 2s and 3s
 * (n > 1) in double; ask with the two functions below. NULL if it can't be made.
 */
ltots_fft* ltots_fft_create(int n);
void ltots_fft_destroy(ltots_fft* p);
int ltots_fft_size(const ltots_fft* p);
/* Not 0: ltots_fft_forward_float and ltots_fft_spectrum work for this size. */
int ltots_fft_has_float(const ltots_fft* p);
/* Not 0: ltots_fft_forward_double works for this size. */
int ltots_fft_has_double(const ltots_fft* p);

/* Forward, unscaled, in place; re and im hold n values each. Does nothing for a size it can't do. */
void ltots_fft_forward_float(ltots_fft* p, float* re, float* im);
void ltots_fft_forward_double(ltots_fft* p, double* re, double* im);

/*
 * The live spectrum's whole step: n samples out of a ring (from start on, index & mask) times
 * window (n values), FFT, then magnitude * norm into mags[bin_from..bin_to). ring holds mask + 1
 * samples, a power of two.
 */
void ltots_fft_spectrum(ltots_fft* p, const float* ring, int mask, int64_t start,
                        const float* window, float* mags, int bin_from, int bin_to, float norm);

#ifdef __cplusplus
} /* extern "C" */
#endif

#endif /* LTOTS_DSP_CORE_H */
