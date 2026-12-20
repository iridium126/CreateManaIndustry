// Member records are stable across a flight. Only the 64 Sable transforms change each frame.
layout(binding=CMI_RESOURCE_SAMPLER_STORM_GEODE) uniform usamplerBuffer uStormGeodeData;
uniform bool uStormGeodeEnabled;
uniform bool uStormGeodeReport;
uniform int uStormShaftCount;
const uint CMI_GEODE_MEMBER_COUNT = 131072u;
const uint CMI_GEODE_MEMBER_WORDS = 20u;
const uint CMI_GEODE_SITE_OFFSET = CMI_GEODE_MEMBER_COUNT * CMI_GEODE_MEMBER_WORDS;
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
    return cmiGeodeWord(member*CMI_GEODE_MEMBER_WORDS+3u) & 255u;
}
uint cmiGeodeSiteAt(uint slot) { return CMI_GEODE_SITE_OFFSET+(slot-1u)*CMI_GEODE_SITE_WORDS; }
uint cmiGeodeIdentity(uint member) {
    uint slot = cmiGeodeSlot(member);
    return slot == 0u ? 0u : cmiGeodeWord(cmiGeodeSiteAt(slot)+11u);
}
// Seat identity remains stable when an approaching member becomes occupied.
uint cmiGeodeLane(uint member) { return cmiGeodeWord(member*CMI_GEODE_MEMBER_WORDS+3u) >> 16u; }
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
    vec3 offset=cmiGeodeOffset(cmiGeodeRow(member*CMI_GEODE_MEMBER_WORDS).xyz,cmiGeodeRow(at+12u));
    seatCenter=cmiGeodeRow(at+8u).xyz+offset;
    velocity=cmiGeodeRow(at+16u).xyz+cross(cmiGeodeRow(at+20u).xyz,offset);
    return true;
}
uint cmiGeodeAssignment(uint member) { return cmiGeodeWord(member*CMI_GEODE_MEMBER_WORDS+3u); }
uint cmiGeodeGeneration(uint member) { return cmiGeodeWord(member*CMI_GEODE_MEMBER_WORDS+4u); }

// Display attachment only once the body is a moving rigid body.
bool cmiGeodeSeat(uint member,out vec3 seat,out vec3 velocity) {
    uint slot=cmiGeodeSlot(member);
    if(slot==0u)return false;
    uint at=cmiGeodeSiteAt(slot);
    uint phase=uint(cmiGeodeRow(at+4u).w);
    if(phase==0u)return false;
    vec3 seatCenter;
    if(!cmiGeodeSeatCenterOf(member,seatCenter,velocity))return false;
    seat=cmiGeodeFeet(seatCenter);
    return true;
}
vec3 cmiGeodeStaticTarget(uint member,uint at,vec3 position,vec3 seat,inout uint next,out bool entering) {
    vec3 mouth=cmiGeodeRow(at+4u).xyz;
    uint memberAt=member*CMI_GEODE_MEMBER_WORDS;
    uint count=cmiGeodeWord(memberAt+5u);
    vec3 target=seat;
    entering=false;
    if(cmiGeodeRow(at+20u).w==0.)return seat; // Free-space sphere assembly.
    if(next==0u){
        target=cmiGeodeMouthTarget(position,seat,mouth,cmiGeodeRow(at+20u).w);
        if(!cmiGeodeAtWaypoint(position,vec3(seat.x,mouth.y,seat.z))){entering=true;return target;}
        next=1u;
        target=seat;
    }
    if(next<=count){
        target=cmiGeodeRoutePoint(cmiGeodeWord(memberAt+7u+next),mouth);
        if(cmiGeodeAtWaypoint(position,target)){
            next++;
            target=next<=count?cmiGeodeRoutePoint(cmiGeodeWord(memberAt+7u+next),mouth):seat;
        }
        entering=next<=count;
    }
    return target;
}

#ifdef CMI_RING_REPORT
const uint CMI_GEODE_READY_OFFSET = CMI_RING_READY_OFFSET + CMI_RING_CAPACITY;
const uint CMI_GEODE_SEEN_OFFSET = CMI_GEODE_READY_OFFSET + 64u;
void cmiGeodeReport(uint member) {
    if (uStormGeodeReport)
        imageAtomicOr(cmiStormRing, int(CMI_GEODE_SEEN_OFFSET + member / 32u), 1u << (member & 31u));
}
#endif
