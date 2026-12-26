// See ltots_dsp_core.h. Portable C++17: nothing platform-specific belongs in this file (Android's
// side of it is ltots_dsp_jni.cpp, thread placement is ltots_affinity_linux.cpp).

#include "ltots_dsp_core.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <new>
#include <vector>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {

constexpr double kPi = 3.14159265358979323846; // (M_PI isn't in the C++ standard)

std::atomic<int> g_blockFrames{1024};

// ---- EQ -------------------------------------------------------------------------------------

void cascadeScalar(double* x, int frames, int ch, double gain, const double* k, double* st, int nsec) {
    for (int f = 0; f < frames; ++f) {
        double* fr = x + (size_t)f * ch;
        for (int c = 0; c < ch; ++c) {
            double y = fr[c] * gain;
            for (int s = 0; s < nsec; ++s) {
                const double* q = k + s * 5;
                double* z = st + s * 2 * ch;
                const double in = y;
                y = q[0] * in + z[c];
                z[c] = q[1] * in - q[3] * y + z[ch + c];
                z[ch + c] = q[2] * in - q[4] * y;
            }
            fr[c] = y;
        }
    }
}

#if defined(__aarch64__)
// Stereo: left and right side by side in one 2-lane register, every section at once.
void cascadeStereoNeon(double* x, int frames, double gain, const double* k, double* st, int nsec) {
    // Keep the state in registers for the whole block (up to 64 sections).
    float64x2_t z1[64], z2[64];
    for (int s = 0; s < nsec; ++s) { z1[s] = vld1q_f64(st + s * 4); z2[s] = vld1q_f64(st + s * 4 + 2); }
    const float64x2_t g = vdupq_n_f64(gain);
    for (int f = 0; f < frames; ++f) {
        float64x2_t y = vmulq_f64(vld1q_f64(x + 2 * f), g);
        for (int s = 0; s < nsec; ++s) {
            const double* q = k + s * 5;
            const float64x2_t in = y;
            y = vaddq_f64(vmulq_n_f64(in, q[0]), z1[s]);
            z1[s] = vaddq_f64(vsubq_f64(vmulq_n_f64(in, q[1]), vmulq_n_f64(y, q[3])), z2[s]);
            z2[s] = vsubq_f64(vmulq_n_f64(in, q[2]), vmulq_n_f64(y, q[4]));
        }
        vst1q_f64(x + 2 * f, y);
    }
    for (int s = 0; s < nsec; ++s) { vst1q_f64(st + s * 4, z1[s]); vst1q_f64(st + s * 4 + 2, z2[s]); }
}
#endif

// ---- Resampler: windowed sinc, for tape-style speed (pitch and speed move together) ----------
//
// Output frame n is the input at time n * speed (in input frames), so a whole song comes out
// exactly speed times shorter, starting at the same instant (no added delay). When speeding up,
// the filter's cutoff drops to keep what would alias out.

double besselI0(double x) {
    double sum = 1, term = 1, k = 1;
    while (term > 1e-12 * sum) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k += 1; }
    return sum;
}

} // namespace

struct ltots_resampler {
    int ch;
    double speed;
    int half;          // filter half-width in input frames
    int phases;        // table resolution between input frames
    std::vector<float> table; // (phases + 1) rows of 2 * half taps
    std::vector<float> buf;   // interleaved input not yet used up
    int64_t base;      // input frame index of buf[0]
    double t;          // input time of the next output frame
    int64_t inTotal;
    int64_t outTotal;

    ltots_resampler(int channels, double sp) : ch(channels), speed(sp) {
        const double cutoff = 0.97 * std::min(1.0, 1.0 / speed);
        half = (int)std::ceil(24.0 / cutoff);
        phases = 256;
        const double beta = 8.6;
        const double i0b = besselI0(beta);
        table.assign((size_t)(phases + 1) * 2 * half, 0.f);
        for (int p = 0; p <= phases; ++p) {
            const double frac = (double)p / phases;
            for (int j = 0; j < 2 * half; ++j) {
                const double d = (j - half + 1) - frac; // distance from the output time, input frames
                const double r = d / half;
                const double w = std::fabs(r) >= 1 ? 0 : besselI0(beta * std::sqrt(1 - r * r)) / i0b;
                const double xx = kPi * cutoff * d;
                const double s = std::fabs(xx) < 1e-9 ? 1.0 : std::sin(xx) / xx;
                table[(size_t)p * 2 * half + j] = (float)(cutoff * s * w);
            }
        }
        reset();
    }

    void reset() {
        // Silence before the start, so the first output frame can look back.
        buf.assign((size_t)half * ch, 0.f);
        base = -half;
        t = 0;
        inTotal = 0;
        outTotal = 0;
    }

    // Appends input; writes as many output frames as are ready (up to outCap). With last, the
    // song's end: pads with silence and finishes at exactly inTotal / speed frames.
    int process(const float* in, int frames, float* out, int outCap, bool last) {
        buf.insert(buf.end(), in, in + (size_t)frames * ch);
        inTotal += frames;
        const int64_t wantTotal = last ? (int64_t)std::floor(inTotal / speed) : INT64_MAX;
        if (last) buf.insert(buf.end(), (size_t)(half + 2) * ch, 0.f);
        const int64_t avail = base + (int64_t)(buf.size() / ch); // input frames held: [base, avail)
        int written = 0;
        while (written < outCap && outTotal < wantTotal) {
            const int64_t i0 = (int64_t)std::floor(t);
            if (i0 + half >= avail) break; // needs input that hasn't come yet
            const double frac = t - (double)i0;
            const double pf = frac * phases;
            const int p = (int)pf;
            const float a = (float)(pf - p);
            const float* r0 = table.data() + (size_t)p * 2 * half;
            const float* r1 = r0 + 2 * half;
            const float* src = buf.data() + (size_t)(i0 - half + 1 - base) * ch;
            for (int c = 0; c < ch; ++c) {
                float acc = 0.f;
                for (int j = 0; j < 2 * half; ++j) {
                    const float w = r0[j] + (r1[j] - r0[j]) * a;
                    acc += w * src[(size_t)j * ch + c];
                }
                out[(size_t)written * ch + c] = acc;
            }
            ++written;
            ++outTotal;
            t = outTotal * speed;
        }
        // Drop input that no future output frame will reach. Erasing shifts everything after
        // it down, so it's done once a whole block has been used up rather than on every call:
        // with the screen off (big blocks) the buffer is compacted several times less often.
        const int64_t keepFrom = (int64_t)std::floor(t) - half + 1;
        const int64_t usedUp = keepFrom - base;
        const int block = g_blockFrames.load(std::memory_order_relaxed);
        if (usedUp > 0 && (usedUp >= block || last)) {
            const int64_t drop = std::min<int64_t>(usedUp, (int64_t)(buf.size() / ch));
            buf.erase(buf.begin(), buf.begin() + (size_t)drop * ch);
            base += drop;
        }
        // Room for the next call without growing (no allocation on the audio thread).
        const size_t want = (size_t)(2 * half + 2 * block + frames) * ch;
        if (buf.capacity() < want) buf.reserve(want);
        return written;
    }
};

// ---- FFT ------------------------------------------------------------------------------------
//
// One plan per size: power-of-two sizes in float (the live spectrum), sizes made of 2s and 3s in
// double (fingerprints, beats, moods, the music separator), the same algorithms as the Kotlin
// versions they replace.

struct ltots_fft {
    int n;
    bool pow2;
    int levels;
    std::vector<float> cosF, sinF;   // pow2, float: cos/sin(2*pi*k/n)
    std::vector<int> rev;
    std::vector<double> cosD, sinD;  // mixed radix, double: cos/sin(-2*pi*k/n)
    std::vector<int> factors;
    std::vector<double> sre, sim;    // scratch
    std::vector<float> fre, fim;

    explicit ltots_fft(int size) : n(size) {
        levels = 0;
        while ((1 << levels) < n) ++levels;
        pow2 = (1 << levels) == n;
        if (pow2) {
            cosF.resize(n / 2); sinF.resize(n / 2); rev.resize(n);
            for (int k = 0; k < n / 2; ++k) { cosF[k] = (float)std::cos(2 * kPi * k / n); sinF[k] = (float)std::sin(2 * kPi * k / n); }
            for (int i = 0; i < n; ++i) {
                int r = 0;
                for (int b = 0; b < levels; ++b) if (i & (1 << b)) r |= 1 << (levels - 1 - b);
                rev[i] = r;
            }
            fre.resize(n); fim.resize(n);
        }
        // Mixed radix (2s and 3s), double.
        int m = n;
        std::vector<int> twos, threes;
        while (m % 2 == 0) { twos.push_back(2); m /= 2; }
        while (m % 3 == 0) { threes.push_back(3); m /= 3; }
        if (m == 1 && n > 1) {
            factors = threes; factors.insert(factors.end(), twos.begin(), twos.end());
            cosD.resize(n); sinD.resize(n);
            for (int k = 0; k < n; ++k) { cosD[k] = std::cos(-2 * kPi * k / n); sinD[k] = std::sin(-2 * kPi * k / n); }
            sre.resize(n); sim.resize(n);
        }
    }
};

namespace {

void recMixed(ltots_fft* P, const double* inRe, const double* inIm, int i0, int stride,
              double* outRe, double* outIm, int o0, int len, int fi) {
    if (len == 1) { outRe[o0] = inRe[i0]; outIm[o0] = inIm[i0]; return; }
    const int p = P->factors[fi];
    const int m = len / p;
    for (int q = 0; q < p; ++q) recMixed(P, inRe, inIm, i0 + q * stride, stride * p, outRe, outIm, o0 + q * m, m, fi + 1);
    const int tw = P->n / len;
    const double* cosT = P->cosD.data();
    const double* sinT = P->sinD.data();
    if (p == 2) {
        for (int k = 0; k < m; ++k) {
            const int a = o0 + k, b = a + m;
            const double c = cosT[k * tw], s = sinT[k * tw];
            const double br = outRe[b] * c - outIm[b] * s;
            const double bi = outRe[b] * s + outIm[b] * c;
            const double ar = outRe[a], ai = outIm[a];
            outRe[a] = ar + br; outIm[a] = ai + bi;
            outRe[b] = ar - br; outIm[b] = ai - bi;
        }
    } else {
        const double c3 = -0.5;
        const double s3 = -std::sin(2 * kPi / 3);
        for (int k = 0; k < m; ++k) {
            const int i0k = o0 + k, i1 = i0k + m, i2 = i1 + m;
            const int w1 = k * tw, w2 = 2 * k * tw;
            const double x1r = outRe[i1] * cosT[w1] - outIm[i1] * sinT[w1];
            const double x1i = outRe[i1] * sinT[w1] + outIm[i1] * cosT[w1];
            const double x2r = outRe[i2] * cosT[w2] - outIm[i2] * sinT[w2];
            const double x2i = outRe[i2] * sinT[w2] + outIm[i2] * cosT[w2];
            const double x0r = outRe[i0k], x0i = outIm[i0k];
            const double sr = x1r + x2r, si = x1i + x2i;
            const double dr = x1r - x2r, di = x1i - x2i;
            const double mr = x0r + c3 * sr, mi = x0i + c3 * si;
            const double rr = -s3 * di, ri = s3 * dr;
            outRe[i0k] = x0r + sr; outIm[i0k] = x0i + si;
            outRe[i1] = mr + rr; outIm[i1] = mi + ri;
            outRe[i2] = mr - rr; outIm[i2] = mi - ri;
        }
    }
}

void fftPow2(ltots_fft* P, float* re, float* im) {
    const int n = P->n;
    for (int i = 0; i < n; ++i) {
        const int j = P->rev[i];
        if (j > i) { std::swap(re[i], re[j]); std::swap(im[i], im[j]); }
    }
    const float* cosT = P->cosF.data();
    const float* sinT = P->sinF.data();
    for (int size = 2; size <= n; size *= 2) {
        const int half = size / 2, step = n / size;
        for (int i = 0; i < n; i += size) {
            int k = 0;
            for (int j = i; j < i + half; ++j, k += step) {
                const int l = j + half;
                const float tre = re[l] * cosT[k] + im[l] * sinT[k];
                const float tim = -re[l] * sinT[k] + im[l] * cosT[k];
                re[l] = re[j] - tre; im[l] = im[j] - tim;
                re[j] += tre; im[j] += tim;
            }
        }
    }
}

} // namespace

// ---- The C interface --------------------------------------------------------------------------

void ltots_biquad_cascade_scalar(double* x, int frames, int channels, double gain,
                                 const double* coefs, double* state, int sections) {
    if (frames <= 0 || channels <= 0 || sections < 0) return;
    cascadeScalar(x, frames, channels, gain, coefs, state, sections);
}

void ltots_biquad_cascade(double* x, int frames, int channels, double gain,
                          const double* coefs, double* state, int sections) {
    if (frames <= 0 || channels <= 0 || sections < 0) return;
#if defined(__aarch64__)
    if (channels == 2 && sections <= 64) {
        cascadeStereoNeon(x, frames, gain, coefs, state, sections);
        return;
    }
#endif
    cascadeScalar(x, frames, channels, gain, coefs, state, sections);
}

ltots_resampler* ltots_resampler_create(int channels, double speed) {
    if (channels <= 0 || !(speed > 0 && speed <= 1000)) return nullptr;
    // An exception must not get out into C or Swift.
    try {
        return new ltots_resampler(channels, speed);
    } catch (...) {
        return nullptr;
    }
}

void ltots_resampler_destroy(ltots_resampler* r) { delete r; }

void ltots_resampler_reset(ltots_resampler* r) {
    if (r) r->reset();
}

int ltots_resampler_channels(const ltots_resampler* r) { return r ? r->ch : 0; }

int ltots_resampler_process(ltots_resampler* r, const float* in, int frames,
                            float* out, int out_capacity, int last) {
    if (!r || frames < 0 || out_capacity <= 0) return 0;
    return r->process(in, frames, out, out_capacity, last != 0);
}

void ltots_dsp_set_block_frames(int frames) {
    g_blockFrames.store(std::max(64, std::min(frames, 1 << 16)), std::memory_order_relaxed);
}

int ltots_dsp_block_frames(void) { return g_blockFrames.load(std::memory_order_relaxed); }

ltots_fft* ltots_fft_create(int n) {
    if (n < 1 || n > 1 << 30) return nullptr;
    try {
        return new ltots_fft(n);
    } catch (...) {
        return nullptr;
    }
}

void ltots_fft_destroy(ltots_fft* p) { delete p; }

int ltots_fft_size(const ltots_fft* p) { return p ? p->n : 0; }
int ltots_fft_has_float(const ltots_fft* p) { return p && p->pow2; }
int ltots_fft_has_double(const ltots_fft* p) { return p && !p->factors.empty(); }

void ltots_fft_forward_float(ltots_fft* p, float* re, float* im) {
    if (ltots_fft_has_float(p)) fftPow2(p, re, im);
}

void ltots_fft_forward_double(ltots_fft* p, double* re, double* im) {
    if (!ltots_fft_has_double(p)) return;
    recMixed(p, re, im, 0, 1, p->sre.data(), p->sim.data(), 0, p->n, 0);
    std::memcpy(re, p->sre.data(), sizeof(double) * p->n);
    std::memcpy(im, p->sim.data(), sizeof(double) * p->n);
}

void ltots_fft_spectrum(ltots_fft* p, const float* ring, int mask, int64_t start,
                        const float* window, float* mags, int bin_from, int bin_to, float norm) {
    if (!ltots_fft_has_float(p)) return;
    float* re = p->fre.data();
    float* im = p->fim.data();
    for (int i = 0; i < p->n; ++i) {
        re[i] = ring[(start + i) & mask] * window[i];
        im[i] = 0.f;
    }
    fftPow2(p, re, im);
    for (int k = bin_from; k < bin_to; ++k) mags[k] = std::sqrt(re[k] * re[k] + im[k] * im[k]) * norm;
}
