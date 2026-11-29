// Member records are stable across a flight. Only the 64 Sable transforms change each frame.
layout(binding=CMI_RESOURCE_SAMPLER_STORM_GEODE) uniform usamplerBuffer uStormGeodeData;
uniform bool uStormGeodeEnabled;
uniform bool uStormGeodeReport;
const uint CMI_GEODE_MEMBER_COUNT = 131072u;
const uint CMI_GEODE_SITE_OFFSET = CMI_GEODE_MEMBER_COUNT * 4u;

uint cmiGeodeWord(uint at) {
    return texelFetch(uStormGeodeData, int(at)).x;
}

vec4 cmiGeodeRow(uint at) {
    return uintBitsToFloat(uvec4(cmiGeodeWord(at), cmiGeodeWord(at+1u),
        cmiGeodeWord(at+2u), cmiGeodeWord(at+3u)));
}
uint cmiGeodeSlot(uint member) {
    if (!uStormGeodeEnabled || member >= CMI_GEODE_MEMBER_COUNT) return 0u;
    return cmiGeodeWord(member*4u+3u) & 255u;
}
uint cmiGeodeIdentity(uint member) {
    uint slot = cmiGeodeSlot(member);
    return slot == 0u ? 0u : uint(cmiGeodeRow(CMI_GEODE_SITE_OFFSET+(slot-1u)*20u+8u).w);
}
#pragma cmi_include chunks/storm_geode_target.glsl

bool cmiGeodeTarget(uint member, vec3 position, out vec3 target, out vec3 reference, out bool arrived) {
    uint slot = cmiGeodeSlot(member);
    if (slot == 0u) return false;
    uint at = CMI_GEODE_SITE_OFFSET+(slot-1u)*20u;
    vec4 entrance = cmiGeodeRow(at+4u), motion = cmiGeodeRow(at+16u);
    uint phase = uint(entrance.w);
    if (phase == 0u) return false;
    uint sector = cmiGeodeWord(member*4u+3u)>>8u;
    reference = motion.xyz;
    target = cmiGeodeWaypoint(member, sector, phase, position, cmiGeodeRow(member*4u).xyz,
        cmiGeodeRow(at), entrance.xyz, motion.w, cmiGeodeRow(at+8u).xyz, cmiGeodeRow(at+12u), arrived);
    return true;
}
#ifdef CMI_RING_REPORT
const uint CMI_GEODE_READY_OFFSET = CMI_RING_READY_OFFSET + CMI_RING_CAPACITY;
const uint CMI_GEODE_SEEN_OFFSET = CMI_GEODE_READY_OFFSET + 64u;
void cmiGeodeReport(uint member) {
    if (!uStormGeodeReport) return;
    uint slot = cmiGeodeSlot(member);
    if (slot == 0u) return;
    uint bit = 1u << (member & 31u);
    uint old = imageAtomicOr(cmiStormRing, int(CMI_GEODE_SEEN_OFFSET + member / 32u), bit);
    if ((old & bit) == 0u) imageAtomicAdd(cmiStormRing, int(CMI_GEODE_READY_OFFSET + slot - 1u), 1u);
}
#endif

