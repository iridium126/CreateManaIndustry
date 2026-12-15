#pragma once
#include <cstdint>

// Refit only consecutive Storm ticks. Periodic reconstruction limits traversal
// cost when members disperse. Callers invalidate on static geometry replacement.
struct StormTopology {
    uint64_t identity{}, tick{};
    unsigned members{}, age{};

    bool advance(uint64_t nextIdentity, uint64_t nextTick, unsigned population) {
        bool reuse = age && age < 4 && identity == nextIdentity &&
                     nextTick == tick + 1 && members == population;
        age = reuse ? age + 1 : 1;
        identity = nextIdentity;
        tick = nextTick;
        members = population;
        return reuse;
    }
};
