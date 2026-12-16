// Shared CUDA / HLSL selection. Scratch follows the public batch on the device only.
// Each of 16 player lanes owns a priority queue and a fallback queue of member indices.
#define CMI_POS_LANES 16u
#define CMI_POS_CAP CMI_RESOURCE_STORM_POSITION_BATCH_LIMIT
#define CMI_POS_COUNTERS (2u * CMI_POS_LANES)
// Per-member history lives after the transient queue, never in a readback span.
#define CMI_POS_HISTORY_BYTES 40u
#define CMI_POS_REFRESH 8u
#define CMI_POS_ERROR_SQ 0.0064f
#define CMI_POS_SPEED_SQ 0.0625f
#define CMI_POS_WORDS (CMI_POS_COUNTERS * (1u + CMI_POS_CAP))

#ifdef CMI_SAMPLE_FN
CMI_SAMPLE_FN uint stormPositionQueue(uint member, uint player, uint rotation) {
    uint bucket = (member * 2654435761u) >> 29u;
    return (player % CMI_POS_LANES) * 2u + (bucket == (rotation & 7u) ? 0u : 1u);
}

// Round-robin across nonempty regions. Each lane draws priority members first.
// Search for the largest depth whose complete rounds fit before this output slot.
CMI_SAMPLE_FN uint stormPositionSource(uint rank, uint lanes, CMI_SAMPLE_COUNTS) {
    uint depth = 0u;
    for (uint step = CMI_POS_CAP / 2u; step != 0u; step >>= 1u) {
        uint total = 0u;
        for (uint i = 0u; i < lanes; ++i)
            total += min(depth + step, counts[i*2u] + counts[i*2u+1u]);
        if (total <= rank) depth += step;
    }
    for (uint i = 0u; i < lanes; ++i)
        rank -= min(depth, counts[i*2u] + counts[i*2u+1u]);
    for (uint i = 0u; i < lanes; ++i) {
        uint q = i * 2u;
        if (depth >= counts[q] + counts[q+1u]) continue;
        if (rank == 0u) {
            if (depth >= counts[q]) { depth -= counts[q]; ++q; }
            return CMI_POS_COUNTERS + q * CMI_POS_CAP + depth;
        }
        --rank;
    }
    return 0u;
}
#endif
