#ifndef CMI_GEODE_FN
#define CMI_GEODE_FN
#define CMI_GEODE_OUT(T) out T
#define CMI_GEODE_OWN
#endif

CMI_GEODE_FN vec3 cmiGeodeOffset(vec3 local,vec4 rotation) {
    vec3 q=vec3(rotation.x,rotation.y,rotation.z);
    return local+cross(q,cross(q,local)+local*rotation.w)*2.f;
}

// Seats are authored at the centres of exterior air blocks. Simulation and
// display positions are feet, even when the geode rotates under the upright body.
CMI_GEODE_FN vec3 cmiGeodeFeet(vec3 center) { return center-vec3(0.f,.3f,0.f); }

CMI_GEODE_FN bool cmiGeodeSeatOpens(uint phase,bool upper,float centerY,float lowerSeatOpenY) {
    return phase==uint(CMI_RESOURCE_STORM_GEODE_CARRY)
        ||(phase==uint(CMI_RESOURCE_STORM_GEODE_LIFT)&&(upper||centerY>=lowerSeatOpenY));
}

CMI_GEODE_FN bool cmiGeodeCanAttach(vec3 position,vec3 velocity,vec3 seat,vec3 reference) {
    vec3 gap=position-seat,relative=velocity-reference;
    return dot(gap,gap)<=.45f*.45f&&dot(relative,relative)<=1.8f*1.8f;
}

// Ring-staged members blocked by the raised shell pass around its exterior
// before approaching lower seats. Keep distinct lanes as the shell turns.
CMI_GEODE_FN bool cmiGeodeDockWaypoint(uint lane,uint stage,vec3 position,vec3 seat,vec3 center,float radius,
        CMI_GEODE_OUT(vec3) waypoint) {
    vec3 radial=vec3(seat.x-center.x,0.f,seat.z-center.z);
    float span=length(radial);
    if(span<.25f){
        float angle=float(lane%144u)*2.39996323f;
        radial=vec3(cos(angle),0.f,sin(angle));
    }else radial=radial*(1.f/span);
    waypoint=center+radial*(radius+1.25f+float(lane%5u)*.17f);
    vec3 horizontal=vec3(position.x-waypoint.x,0.f,position.z-waypoint.z);
    waypoint.y=stage==1u?max(position.y,center.y+radius+.65f):seat.y;
    return stage==1u?dot(horizontal,horizontal)>.8f*.8f:abs(position.y-seat.y)>.65f;
}

// Each lane crosses the mouth at its destination's horizontal coordinates.
// A member outside the shaft and below the rim first clears the wall vertically.
CMI_GEODE_FN bool cmiGeodeEntry(vec3 center,float shaftRadius,float mouthY,vec3 position,vec3 destination,
        CMI_GEODE_OUT(vec3) target) {
    vec3 radial=vec3(position.x-center.x,0.f,position.z-center.z);
    float innerRadius=max(.5f,shaftRadius-.85f);
    if(position.y<mouthY-.4f&&dot(radial,radial)>innerRadius*innerRadius){
        target=vec3(position.x,mouthY,position.z);
        return true;
    }
    target=vec3(destination.x,mouthY,destination.z);
    vec3 delta=target-position;
    // Continue toward the seat or ring as soon as the member reaches its lane.
    return abs(delta.y)>.45f||delta.x*delta.x+delta.z*delta.z>.45f*.45f;
}

// Shared gather math for the GLSL simulation, the OptiX kernel and the DXR
// kernel. No uniforms are read here: the caller supplies its own clock.
//
// Until its seat opens, the crew waits on concentric rings inside the carved shaft.
// Ring = stable seat ordinal;
// the ring/plane split is fixed so a member never migrates while it waits.
// base is the ring origin in world space (anchor + rotated body-relative offset),
// so the whole pattern follows the body once it starts to lift.
CMI_GEODE_FN vec3 cmiGeodeRing(uint lane,vec3 base,float shaftRadius,float ceiling,float time,vec3 position,
        CMI_GEODE_OUT(vec3) reference,CMI_GEODE_OUT(bool) arrived) {
    uint plane = lane / 144u;
    if (plane > 31u) plane = 31u;
    uint within = lane % 144u;
    uint ring = within < 9u ? 0u : within < 24u ? 1u : within < 45u ? 2u : within < 72u ? 3u : within < 105u ? 4u : 5u;
    uint ringBase = ring == 0u ? 0u : ring == 1u ? 9u : ring == 2u ? 24u : ring == 3u ? 45u : ring == 4u ? 72u : 105u;
    uint capacity = ring == 0u ? 9u : ring == 1u ? 15u : ring == 2u ? 21u : ring == 3u ? 27u : ring == 4u ? 33u : 39u;
    uint slot = within - ringBase;
    float omega = .16f + .012f * float(ring);
    float angle = (float(slot) + .5f) * 6.28318530718f / float(capacity)
            + time * omega + float(plane) * .31f;
    // Radii stay inside the carved column and shrink with a narrow shaft.
    float scale = clamp(shaftRadius / 6.4f, .5f, 1.3f);
    float radius = min((1.15f + .92f * float(ring)) * scale, max(1.f, shaftRadius - .75f));
    vec3 radial = vec3(cos(angle), 0.f, sin(angle));
    vec3 target = base + vec3(0.f, float(plane) * 1.05f, 0.f) + radial * radius;
    target.y = min(target.y, ceiling);
    reference = vec3(-radial.z, 0.f, radial.x) * (omega * radius);
    arrived = length(position - target) < 1.1f;
    return target;
}

// Seat or ring target. seatVelocity is the seat's rigid-body velocity; sinceSeat
// is the seconds elapsed since the seat became reachable (large = settled), used
// for the soft ring->seat hand-off.
CMI_GEODE_FN vec3 cmiGeodeGather(uint lane,vec3 position,vec3 seat,vec3 seatVelocity,
        vec3 ringOffset,float shaftRadius,vec3 anchor,vec4 rotation,bool seatOpen,float sinceSeat,float time,float ceiling,
        CMI_GEODE_OUT(vec3) reference,CMI_GEODE_OUT(bool) arrived) {
    if (!seatOpen) {
        vec3 base = anchor + cmiGeodeOffset(ringOffset, rotation);
        return cmiGeodeRing(lane, base, shaftRadius, ceiling, time, position, reference, arrived);
    }
    reference = seatVelocity;
    arrived = length(position - seat) < .55f;
    if (sinceSeat < .35f) {
        vec3 base = anchor + cmiGeodeOffset(ringOffset, rotation);
        vec3 ringReference = vec3(0.f,0.f,0.f);
        bool ringArrived = false;
        vec3 ringTarget = cmiGeodeRing(lane, base, shaftRadius, ceiling, time, position, ringReference, ringArrived);
        float u = clamp(sinceSeat / .35f, 0.f, 1.f);
        u = u*u*(3.f-2.f*u);
        arrived = arrived && u > .9f;
        reference = ringReference + (seatVelocity - ringReference) * u;
        return ringTarget + (seat - ringTarget) * u;
    }
    return seat;
}

CMI_GEODE_FN vec3 cmiGeodeDesired(vec3 position,vec3 target,vec3 reference,bool entering,
        CMI_GEODE_OUT(float) cap) {
    vec3 delta=target-position;
    float remaining=length(delta);
    // Leave speed in reserve for the turn at the mouth. Only the final target brakes to a hover.
    float passSpeed=entering?3.f:0.f;
    float approach=min(13.f,sqrt(passSpeed*passSpeed+36.f*max(0.f,remaining-.15f)));
    cap=approach+length(reference);
    float speed=min(approach,max(3.2f*remaining,passSpeed));
    return reference+delta*(speed/max(remaining,.000001f));
}

CMI_GEODE_FN vec3 cmiGeodeVelocity(vec3 velocity,vec3 desired,float dt) {
    vec3 change=desired-velocity;
    return velocity+change*min(1.f,18.f*dt/max(length(change),.000001f));
}

#ifdef CMI_GEODE_OWN
#undef CMI_GEODE_OWN
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#endif
