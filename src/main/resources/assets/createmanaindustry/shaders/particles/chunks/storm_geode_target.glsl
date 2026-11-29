#ifndef CMI_GEODE_FN
#define CMI_GEODE_FN
#define CMI_GEODE_OUT(T) out T
#define CMI_GEODE_SHADER
#endif

CMI_GEODE_FN vec3 cmiGeodeOffset(vec3 local,vec4 rotation) {
    vec3 q=vec3(rotation.x,rotation.y,rotation.z);
    return local+cross(q,cross(q,local)+local*rotation.w)*2.f;
}

CMI_GEODE_FN vec3 cmiGeodeWaypoint(uint member, uint sector, uint phase, vec3 position, vec3 local,
        vec4 body, vec3 entrance, float gatherHeight, vec3 anchor, vec4 rotation, CMI_GEODE_OUT(bool) arrived) {
    float angle = float(sector)*.7853981634f + .07f*(float(member%7u)-3.f);
    vec3 radial = vec3(cos(angle),0.f,sin(angle));
    vec3 center = vec3(body.x,body.y,body.z);
    float radius = body.w;
    arrived = false;
    if (phase == CMI_RESOURCE_STORM_GEODE_GATHER) {
        // The mouth and ledge share a sector's descent lane. Once aligned horizontally,
        // the crew can leave the mouth waypoint even while still above the rim.
        vec3 mouth = entrance + vec3(0.f,1.f,0.f) + radial*min(radius*.48f,6.f);
        vec3 ledge = vec3(mouth.x,gatherHeight+.3f+float(member%5u)*.27f,mouth.z);
        arrived = length(position-ledge) < 1.5f;
        vec3 laneError = vec3(position.x-mouth.x,0.f,position.z-mouth.z);
        if (dot(laneError,laneError) <= .75f*.75f) return ledge;
        if (position.y < mouth.y-2.f) {
            float shaftDistance = length(vec3(position.x-entrance.x,0.f,position.z-entrance.z));
            if (shaftDistance <= max(2.f,radius*.72f)) return ledge;
            return vec3(position.x,mouth.y,position.z);
        }
        return mouth;
    }
    vec3 seat = anchor + cmiGeodeOffset(local,rotation);
    if (phase == 2u && seat.y < body.y) {
        return center + radial*min(radius*.83f,13.f) + vec3(0.f,2.f,0.f);
    }
    if (seat.y < body.y-1.f && position.y > body.y
            && length(vec3(position.x-center.x,0.f,position.z-center.z)) < radius*.68f) {
        return center + radial*(radius*.83f) + vec3(0.f,1.f,0.f);
    }
    return seat;
}

#ifdef CMI_GEODE_SHADER
#undef CMI_GEODE_SHADER
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#endif
