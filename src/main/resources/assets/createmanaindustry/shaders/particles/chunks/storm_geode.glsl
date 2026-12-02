// Member records are stable across a flight. Only the 64 Sable transforms change each frame.
layout(binding=CMI_RESOURCE_SAMPLER_STORM_GEODE) uniform usamplerBuffer uStormGeodeData;
uniform bool uStormGeodeEnabled;
uniform bool uStormGeodeReport;
const uint CMI_GEODE_MEMBER_COUNT = 131072u;
const uint CMI_GEODE_SITE_OFFSET = CMI_GEODE_MEMBER_COUNT * 4u;
const uint CMI_GEODE_SITE_WORDS = 28u;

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
uint cmiGeodeSiteAt(uint slot) { return CMI_GEODE_SITE_OFFSET+(slot-1u)*CMI_GEODE_SITE_WORDS; }
uint cmiGeodeIdentity(uint member) {
    uint slot = cmiGeodeSlot(member);
    return slot == 0u ? 0u : cmiGeodeWord(cmiGeodeSiteAt(slot)+11u);
}
// Stable seat ordinal: the ring staging slot of a crew member never changes.
uint cmiGeodeLane(uint member) { return cmiGeodeWord(member*4u+3u) >> 16u; }
vec3 cmiGeodeCenterOf(uint member) {
    uint slot=cmiGeodeSlot(member);
    return slot==0u?vec3(0):cmiGeodeRow(cmiGeodeSiteAt(slot)).xyz;
}
uint cmiGeodePhaseOf(uint member) {
    uint slot=cmiGeodeSlot(member);
    return slot==0u?0u:uint(cmiGeodeRow(cmiGeodeSiteAt(slot)+4u).w);
}
#pragma cmi_include chunks/storm_geode_target.glsl

bool cmiGeodeSeatCenterOf(uint member,out vec3 seatCenter,out vec3 velocity) {
    uint slot=cmiGeodeSlot(member);
    if(slot==0u)return false;
    uint at=cmiGeodeSiteAt(slot);
    vec3 offset=cmiGeodeOffset(cmiGeodeRow(member*4u).xyz,cmiGeodeRow(at+12u));
    seatCenter=cmiGeodeRow(at+8u).xyz+offset;
    velocity=cmiGeodeRow(at+16u).xyz+cross(cmiGeodeRow(at+20u).xyz,offset);
    return true;
}
bool cmiGeodeSeatEligible(uint at,uint phase,float seatY,bool classify) {
    if(phase!=uint(CMI_RESOURCE_STORM_GEODE_LIFT))return phase==uint(CMI_RESOURCE_STORM_GEODE_CARRY);
    float centerY=uintBitsToFloat(cmiGeodeWord(at+1u));
    return cmiGeodeSeatOpens(phase,classify&&seatY>centerY,centerY,
            uintBitsToFloat(cmiGeodeWord(at+27u)));
}
// Display attachment only once the body is a moving rigid body.
bool cmiGeodeSeat(uint member,out vec3 seat,out vec3 velocity) {
    uint slot=cmiGeodeSlot(member);
    if(slot==0u)return false;
    uint at=cmiGeodeSiteAt(slot);
    uint phase=uint(cmiGeodeRow(at+4u).w);
    if(phase<uint(CMI_RESOURCE_STORM_GEODE_LIFT)||phase>uint(CMI_RESOURCE_STORM_GEODE_CARRY))return false;
    vec3 seatCenter;
    if(!cmiGeodeSeatCenterOf(member,seatCenter,velocity))return false;
    seat=cmiGeodeFeet(seatCenter);
    return true;
}
// Ring arrival during GATHER signals that the crew is assembled and the geode may lift.
// The shared cmiGeodeGather keeps the GLSL path byte-identical to the native kernels.
bool cmiGeodeTarget(uint member, vec3 position, bool hasSeat, vec3 seat, vec3 seatVelocity,
        bool seatOpen, float sinceSeat, inout bool passedMouth,
        out vec3 target, out vec3 reference, out bool arrived, out bool entering) {
    uint slot = cmiGeodeSlot(member);
    if (slot == 0u) return false;
    uint at = cmiGeodeSiteAt(slot);
    vec4 ring = cmiGeodeRow(at+4u);
    uint phase = uint(ring.w);
    if (phase == 0u) return false;
    float mouthY = cmiGeodeRow(at+16u).w, shaftRadius = cmiGeodeRow(at+20u).w;
    bool needsMouth = phase <= uint(CMI_RESOURCE_STORM_GEODE_LIFT) && !passedMouth;
    target = cmiGeodeGather(cmiGeodeLane(member), position, seat, seatVelocity,
            ring.xyz, shaftRadius, cmiGeodeRow(at+8u).xyz, cmiGeodeRow(at+12u),
            hasSeat && seatOpen, needsMouth ? 99. : sinceSeat, uTimeSec,
            phase == uint(CMI_RESOURCE_STORM_GEODE_GATHER) ? mouthY - .8 : 1e9, reference, arrived);
    entering = false;
    if (needsMouth && target.y < mouthY) {
        vec3 entry;
        entering = cmiGeodeEntry(cmiGeodeRow(at).xyz, shaftRadius, mouthY, position, target, entry);
        if (entering) { target = entry; reference.y = 0.; arrived = false; }
        else passedMouth = true;
    }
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
