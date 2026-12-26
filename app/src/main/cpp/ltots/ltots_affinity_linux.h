// Which processor cores a thread may run on: the efficiency cores while nobody's looking, its own
// again afterwards (see EfficiencyCores.kt). Linux and Android only; elsewhere everything here
// answers "nothing to do", as on a phone with one kind of core. (iOS has no thread affinity: there
// a thread's quality of service says how much it matters.)
#pragma once

#include <cstdint>

namespace ltots {

// Which cores are the efficiency ones, as a bit per core: the slowest kind among the [allowed]
// ones, and the next kind up as well while that makes fewer than two (one small core on its own
// is too little for heavy processing). 0 when that's every core whose speed is known, or none is.
// capacity: how fast each of the n cores is (<= 0: unknown).
uint64_t pickEfficiencyCores(const long* capacity, int n, uint64_t allowed);

// Pins the calling thread to the efficiency cores, or gives it back every core it had before that.
// Returns how many cores it may now use, 0 when there's nothing to do (one kind of core, or a
// thread that wasn't pinned), or -errno.
int setThreadEfficiency(bool efficient);

// Gives the calling thread its own cores back. True if it was pinned.
bool liftPin();

// How many efficiency cores the calling thread could use (0: all cores are the same kind).
int efficiencyCores();

} // namespace ltots
