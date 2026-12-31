// See ltots_affinity_linux.h.

#ifndef _GNU_SOURCE
#define _GNU_SOURCE // cpu_set_t and its macros
#endif
#include "ltots_affinity_linux.h"

#include <algorithm>
#include <vector>
#ifdef __linux__ // Android too
#include <cerrno>
#include <cstdio>
#include <mutex>
#include <sched.h>
#include <unistd.h>
#endif

namespace ltots {

uint64_t pickEfficiencyCores(const long* capacity, int n, uint64_t allowed) {
    n = std::min(n, 64);
    std::vector<long> kinds;
    for (int c = 0; c < n; ++c) if ((allowed >> c & 1) && capacity[c] > 0) kinds.push_back(capacity[c]);
    std::sort(kinds.begin(), kinds.end());
    if (kinds.size() < 3 || kinds.front() == kinds.back()) return 0; // two or fewer, or all alike
    const long top = kinds[1]; // the second slowest core: its kind and everything below
    if (top == kinds.back()) return 0;
    uint64_t out = 0;
    for (int c = 0; c < n; ++c) if ((allowed >> c & 1) && capacity[c] > 0 && capacity[c] <= top) out |= uint64_t(1) << c;
    return out;
}

bool alreadyEfficient(const long* capacity, int n, uint64_t allowed, uint64_t online) {
    n = std::min(n, 64);
    const uint64_t shut = online & ~allowed; // cores that are on, but not for this thread
    if (allowed == 0 || shut == 0) return false;
    long mine = 0, others = 0;
    for (int c = 0; c < n; ++c) {
        if (capacity[c] <= 0) continue;
        if (allowed >> c & 1) mine = std::max(mine, capacity[c]);
        else if (shut >> c & 1) others = std::max(others, capacity[c]);
    }
    if (mine == 0 || others == 0) return true;
    return mine < others;
}

#ifdef __linux__
namespace {

long readSysLong(const char* path) {
    FILE* f = std::fopen(path, "r");
    if (!f) return -1;
    long v = -1;
    if (std::fscanf(f, "%ld", &v) != 1) v = -1;
    std::fclose(f);
    return v;
}

int coreCount() {
    static const int n = (int)std::max(1L, std::min(sysconf(_SC_NPROCESSORS_CONF), 64L));
    return n;
}

// How fast each core is. Three places say so and an app may not be let into all of them
// (SELinux), so whichever answers for the most of the [allowed] cores is used; never a mix, their
// units differ. Remembered once it's known for every core; until then (a core was off, its
// frequency files gone with it) it's looked up again at the next change, which is rare.
std::vector<long> coreCapacities(uint64_t allowed) {
    static std::mutex lock;
    static std::vector<long> known;
    std::lock_guard<std::mutex> hold(lock);
    if (!known.empty()) return known;
    static const char* const kPlaces[] = {
        "cpu_capacity",              // the scheduler's own ranking (kernels with EAS)
        "cpufreq/cpuinfo_max_freq",  // the core's top clock speed
        "cpufreq/scaling_max_freq",  // the same as limited right now
    };
    const int n = coreCount();
    std::vector<long> best;
    int bestCount = 0;
    for (const char* place : kPlaces) {
        std::vector<long> cap((size_t)n, -1);
        int count = 0, all = 0;
        for (int c = 0; c < n; ++c) {
            char path[128];
            std::snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/%s", c, place);
            cap[(size_t)c] = readSysLong(path);
            if (cap[(size_t)c] <= 0) continue;
            ++all;
            if (allowed >> c & 1) ++count;
        }
        if (count > bestCount) { bestCount = count; best = cap; }
        if (all == n) {
            // The last place moves with the phone's temperature: not to be remembered.
            if (place != kPlaces[2]) known = cap;
            return cap;
        }
    }
    return best;
}

// The cores that are switched on right now ("0-5,7"); all of them if that can't be read.
uint64_t onlineBits() {
    const int n = coreCount();
    const uint64_t all = n >= 64 ? ~uint64_t(0) : (uint64_t(1) << n) - 1;
    FILE* f = std::fopen("/sys/devices/system/cpu/online", "r");
    if (!f) return all;
    uint64_t bits = 0;
    int from = 0;
    while (std::fscanf(f, "%d", &from) == 1) {
        int to = from;
        int sep = std::fgetc(f);
        if (sep == '-') {
            if (std::fscanf(f, "%d", &to) != 1) break;
            sep = std::fgetc(f);
        }
        for (int c = std::max(from, 0); c <= to && c < 64; ++c) bits |= uint64_t(1) << c;
        if (sep != ',') break;
    }
    std::fclose(f);
    return bits != 0 ? bits : all;
}

uint64_t toBits(const cpu_set_t& s) {
    uint64_t b = 0;
    for (int c = 0; c < 64; ++c) if (CPU_ISSET(c, &s)) b |= uint64_t(1) << c;
    return b;
}

cpu_set_t toSet(uint64_t bits) {
    cpu_set_t s;
    CPU_ZERO(&s);
    for (int c = 0; c < 64; ++c) if (bits >> c & 1) CPU_SET(c, &s);
    return s;
}

// The cores the calling thread had before it was pinned, and whether it's pinned now.
thread_local cpu_set_t t_original;
thread_local bool t_haveOriginal = false;
thread_local bool t_pinned = false;
// Android keeps it off the fast cores by itself: nothing was pinned.
thread_local bool t_restricted = false;

// Takes note of the cores this thread has of its own accord (never while it's pinned). Android
// narrows them while the app is out of sight, and that may be when we first look: cores seen at
// any time are kept, so a thread never comes back with fewer than it once had.
bool noteOriginal() {
    if (t_pinned) return t_haveOriginal;
    cpu_set_t now;
    CPU_ZERO(&now);
    if (sched_getaffinity(0, sizeof(cpu_set_t), &now) != 0) return t_haveOriginal;
    if (t_haveOriginal) CPU_OR(&t_original, &t_original, &now);
    else t_original = now;
    t_haveOriginal = true;
    return true;
}

// Gives the calling thread its own cores back. Returns how many, 0 if it wasn't pinned, or -errno.
int restoreCores() {
    if (!t_pinned) { noteOriginal(); return 0; }
    if (sched_setaffinity(0, sizeof(cpu_set_t), &t_original) != 0) {
        // None of them may be used now (the app was moved to other cores meanwhile): any core,
        // which the system narrows down to the ones it allows. Better than staying pinned.
        const int err = errno;
        const int n = coreCount();
        const cpu_set_t any = toSet(n >= 64 ? ~uint64_t(0) : (uint64_t(1) << n) - 1);
        if (sched_setaffinity(0, sizeof(cpu_set_t), &any) != 0) return -err;
    }
    t_pinned = false;
    return CPU_COUNT(&t_original);
}

// The efficiency cores for the calling thread. [restricted]: it's on them as it is.
uint64_t efficiencyBits(bool& restricted) {
    restricted = false;
    if (!noteOriginal()) return 0;
    const uint64_t allowed = toBits(t_original);
    const std::vector<long> cap = coreCapacities(allowed);
    const uint64_t bits = pickEfficiencyCores(cap.data(), (int)cap.size(), allowed);
    if (bits != 0) return bits;
    restricted = alreadyEfficient(cap.data(), (int)cap.size(), allowed, onlineBits());
    return restricted ? allowed : 0;
}

} // namespace

// (pid 0 means just the calling thread: Linux affinity is per thread.)
int setThreadEfficiency(bool efficient) {
    if (!efficient) { t_restricted = false; return restoreCores(); }
    const uint64_t bits = efficiencyBits(t_restricted);
    if (bits == 0) return 0;
    const cpu_set_t set = toSet(bits);
    if (t_restricted) return CPU_COUNT(&set);
    if (sched_setaffinity(0, sizeof(cpu_set_t), &set) != 0) return -errno;
    t_pinned = true;
    return CPU_COUNT(&set);
}

bool restrictedBySystem() { return t_restricted; }

bool liftPin() { return t_pinned && restoreCores() > 0; }

int efficiencyCores() {
    bool restricted = false;
    const cpu_set_t set = toSet(efficiencyBits(restricted));
    return CPU_COUNT(&set);
}
#else
// Not Linux (the desktop build for the tests, on Windows): as on a phone with one kind of core,
// there's nothing to pin to.
int setThreadEfficiency(bool) { return 0; }
bool restrictedBySystem() { return false; }
bool liftPin() { return false; }
int efficiencyCores() { return 0; }
#endif

} // namespace ltots
