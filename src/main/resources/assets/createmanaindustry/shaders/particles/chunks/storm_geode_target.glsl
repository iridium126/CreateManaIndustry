#ifndef CMI_GEODE_FN
#define CMI_GEODE_FN
#define CMI_GEODE_OUT(T) out T
#define CMI_GEODE_SHADER
#endif

CMI_GEODE_FN vec3 cmiGeodeWaypoint(uint member, uint sector, uint phase, vec3 position, vec3 local,
        vec4 body, vec3 entrance, float gatherHeight, vec3 anchor, vec4 rotation, CMI_GEODE_OUT(bool) arrived) {
    float angle = float(sector)*.7853981634f + .07f*(float(member%7u)-3.f);
    vec3 radial = vec3(cos(angle),0.f,sin(angle));
    vec3 center = vec3(body.x,body.y,body.z);
    float radius = body.w;
    float radialDistance = length(vec3(position.x-center.x,0.f,position.z-center.z));
    arrived = false;
    if (phase == CMI_RESOURCE_STORM_GEODE_GATHER) {
        vec3 ledge = vec3(body.x,gatherHeight,body.z)
                + radial*min(radius*.55f,8.f) + vec3(0.f,.3f+float(member%5u)*.27f,0.f);
        vec3 mouth = entrance + vec3(0.f,1.f,0.f) + radial*min(radius*.48f,6.f);
        bool outside = radialDistance > max(2.f,radius*.72f);
        arrived = length(position-ledge) < 1.5f;
        if (outside && position.y < mouth.y-2.f) return vec3(position.x,mouth.y,position.z);
        return position.y > entrance.y+.5f || outside ? mouth : ledge;
    }
    vec3 q = vec3(rotation.x,rotation.y,rotation.z);
    vec3 seat = anchor + local + cross(q, cross(q,local)+local*rotation.w)*2.f;
    if (phase == 2u && seat.y < body.y) {
        return center + radial*min(radius*.83f,13.f) + vec3(0.f,2.f,0.f);
    }
    if (seat.y < body.y-1.f && position.y > body.y && radialDistance < radius*.68f) {
        return center + radial*(radius*.83f) + vec3(0.f,1.f,0.f);
    }
    return seat;
}

#ifdef CMI_GEODE_SHADER
#undef CMI_GEODE_SHADER
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#endif
