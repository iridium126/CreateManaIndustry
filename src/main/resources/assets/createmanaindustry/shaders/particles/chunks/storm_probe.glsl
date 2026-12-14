// Shared by GL, DXR and both OptiX ray and terrain kernels.
// Ray 0 is forward. Over six ticks each member samples F, side 0, F,
// side 1, F, side 2, staggered by stable member index. Keep the 2/4
// probe reference modes for comparisons. Only the low tick word is used.
#define CMI_STORM_RAY(COUNT, K, TICK, MEMBER) ((COUNT)==1u ? ((((TICK)+(MEMBER))&1u)==0u ? 0u : 1u+(((TICK)+(MEMBER))>>1u)%3u) : ((COUNT)==2u && (K)!=0u ? 1u+(TICK)%3u : (K)))
