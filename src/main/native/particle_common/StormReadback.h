#pragma once
#include "StormStep.h"
#include <cstring>
#include <cmath>
#include <stdexcept>

inline bool validStormQueries(const StormTick& tick) {
    if (tick.queryRegions > CMI_RESOURCE_STORM_INTERACTION_SLOTS ||
            tick.queryMembers > CMI_RESOURCE_STORM_INTERACTION_SLOTS - tick.queryRegions) return false;
    unsigned slots = tick.queryRegions + tick.queryMembers;
    return slots == 0 ? tick.queryBudget == 0 : (tick.active & 1u) && tick.queryBudget > 0
            && tick.queryBudget <= CMI_RESOURCE_STORM_INTERACTION_LIMIT / slots;
}
inline unsigned stormInputRows(const StormTick& tick) {
    return tick.playerCount + 2*tick.queryRegions + tick.queryMembers;
}
inline void validateStormQueries(const StormTick& tick, const unsigned char* players) {
    for (unsigned i=tick.playerCount;i<stormInputRows(tick);++i) {
        float4 v;
        std::memcpy(&v,players+i*sizeof(float4),sizeof(v));
        if (!std::isfinite(v.x)||!std::isfinite(v.y)||!std::isfinite(v.z)
                || (i>=tick.playerCount+2*tick.queryRegions && (v.x<0 || v.x>=131072 || std::floor(v.x)!=v.x)))
            throw std::runtime_error("Invalid Storm interaction query");
    }
}

// At most four contiguous spans. Retain the original ABI offsets in the pinned
// ring so a consumer never depends on a newer simulation tick's active channels.
struct StormReadback {
    struct Span { size_t offset, bytes; };
    Span ranges[4]{};
    unsigned count{};

    void add(size_t offset, size_t bytes) {
        if (count && ranges[count-1].offset + ranges[count-1].bytes == offset)
            ranges[count-1].bytes += bytes;
        else ranges[count++] = {offset,bytes};
    }
    void plan(const StormTick& tick, bool regional) {
        count = 0;
        if (tick.active & CMI_RESOURCE_STORM_FORMATION_WORK) add(0,offsetof(StormDomeBatch,positions));
        else if (regional) add(0,offsetof(StormDomeBatch,formations));
        if (tick.positionSnapshot) add(offsetof(StormDomeBatch,positions),sizeof(StormPositionBatch));
        if (tick.columnCaptureCount) add(offsetof(StormDomeBatch,columnCaptures),
                tick.columnCaptureCount*sizeof(StormDomeBatch::columnCaptures[0]));
        if (tick.queryBudget) add(offsetof(StormDomeBatch,queryCounts),sizeof(StormDomeBatch::queryCounts)
                + ((tick.queryRegions+tick.queryMembers-1)*tick.queryBudget+(tick.queryRegions && !tick.queryMembers ? tick.queryBudget : 1))
                *sizeof(StormInteractionRow));
    }
    template<typename Copy> void each(Copy copy) const {
        for (unsigned i=0; i<count; ++i) copy(ranges[i].offset,ranges[i].bytes);
    }
    void copyTo(void* destination, const void* source) const {
        // Java always inspects regional IDs, column IDs and outer count when a batch is returned.
        auto out=static_cast<unsigned char*>(destination);
        if (!count || ranges[0].offset) {
            std::memset(out,0,sizeof(StormDomeBatch::attackIds));
            std::memset(out+offsetof(StormDomeBatch,columns),0,sizeof(StormDomeBatch::columns));
            std::memset(out+offsetof(StormDomeBatch,outer),0,sizeof(uint32_t));
        }
        each([&](size_t at,size_t bytes) {
            std::memcpy(out+at,static_cast<const unsigned char*>(source)+at,bytes);
        });
    }
};
