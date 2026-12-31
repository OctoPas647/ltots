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

// Whether a thread that may only use the [allowed] cores is kept off the phone's fastest ones as it
// is: Android narrows an app's cores itself while it's out of sight (on a 6+2 phone, to the six).
// There's nothing to pin then, and the thread is where it should be. online: the cores that are on.
// Speeds that can't be read (<= 0) say nothing either way: having fewer cores than are on counts.
bool alreadyEfficient(const long* capacity, int n, uint64_t allowed, uint64_t online);

// Pins the calling thread to the efficiency cores, or gives it back every core it had before that.
// Returns how many cores it may now use, 0 when there's nothing to do (one kind of core, or a
// thread that wasn't pinned), or -errno. A thread Android itself keeps off the fast cores isn't
// moved, and what it has is what's returned ([restrictedBySystem] tells the two apart).
int setThreadEfficiency(bool efficient);

// Whether the calling thread's last setThreadEfficiency(true) found it on the efficiency cores already.
bool restrictedBySystem();

// Gives the calling thread its own cores back. True if it was pinned.
bool liftPin();

// How many efficiency cores the calling thread could use (0: all cores are the same kind).
int efficiencyCores();

} // namespace ltots
