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

CMI_GEODE_FN bool cmiGeodeCanAttach(vec3 position,vec3 velocity,vec3 seat,vec3 reference) {
    vec3 gap=position-seat,relative=velocity-reference;
    return dot(gap,gap)<=.08f*.08f&&dot(relative,relative)<=1.f;
}

// CARRY + APPROACH addresses a container centre, never a rigid seat.
// Both inputs are feet coordinates, so the common centre offset cancels.
CMI_GEODE_FN bool cmiGeodeInReach(vec3 position,vec3 port) {
    vec3 gap=position-port;
    return dot(gap,gap)<=64.f;
}

// Brake outside the machine while the asynchronous receipt is in flight.
CMI_GEODE_FN vec3 cmiGeodeStandOff(vec3 position,vec3 port) {
    vec3 delta=port-position;
    return port-delta*min(1.f,3.5f/max(length(delta),.000001f));
}

// The sampled transform is already the END pose of this tick. Correct the
// previous relative error, not the displacement the seat has already made.
CMI_GEODE_FN vec3 cmiGeodeIntercept(vec3 position,vec3 seat,vec3 reference,float dt) {
    vec3 error=seat-position-reference*dt;
    return reference+error*min(10.f,1.f/max(dt,.000001f));
}

CMI_GEODE_FN bool cmiGeodeSweptArrival(vec3 before,vec3 after,vec3 seat,vec3 reference,float dt) {
    vec3 start=before-seat+reference*dt;
    vec3 delta=after-seat-start;
    float along=min(1.f,max(0.f,-dot(start,delta)/max(dot(delta,delta),.00000001f)));
    vec3 gap=start+delta*along;
    // A moving seat can cross between ticks. Keep the final snap local even
    // when the sweep began inside the capture radius.
    vec3 end=after-seat;
    // A slide along the shell can miss the sweep indefinitely. Accept a
    // short final correction only after the caller verifies the whole path.
    float distance2=dot(end,end);
    return distance2<=.5f*.5f||(dot(gap,gap)<=.16f*.16f&&distance2<=.65f*.65f);
}

// Admission is evaluated only on a release edge. A latched waypoint never
// sends a member outside the cylinder horizontally back through the wall.
CMI_GEODE_FN float cmiShaftClearance(vec3 position, vec3 mouth, float radius, float bottom) {
    if (position.y < bottom || position.y >= mouth.y || radius <= 0.f) return -1.f;
    vec3 radial=vec3(position.x-mouth.x,0.f,position.z-mouth.z);
    return radius-length(radial);
}

CMI_GEODE_FN bool cmiShaftFinished(float height,float mouth,float elapsed) {
    // 1200 fp32 additions of .05 can fall just short of 60.
    return height>=mouth || elapsed>=60.f-.001f;
}

CMI_GEODE_FN vec3 cmiShaftWaypoint(vec3 position,vec3 mouth,float radius,float scale,uint seed) {
    seed=(seed^(seed>>16u))*0x7feb352du;
    seed=(seed^(seed>>15u))*0x846ca68bu;
    seed^=seed>>16u;
    float angle=float(seed&65535u)*(6.283185307f/65536.f);
    float safe=max(0.f,radius-(.5f+.2475f*scale)*1.414213562f);
    vec3 radial=vec3(position.x-mouth.x,0.f,position.z-mouth.z);
    radial=radial+vec3(cos(angle),0.f,sin(angle))*min(.35f,safe*.25f);
    return mouth+radial*min(1.f,safe/max(.000001f,length(radial)));
}

// Follow a short chord of the shell toward the seat. Recompute in the moving
// frame, so a low seat can be approached below the equator without a climb.
CMI_GEODE_FN bool cmiGeodeDockWaypoint(uint lane,uint stage,vec3 position,vec3 seat,vec3 center,float radius,
        CMI_GEODE_OUT(vec3) waypoint) {
    vec3 here=position-center,there=seat-center;
    vec3 normal=here*(1.f/max(length(here),.0001f));
    vec3 radial=there*(1.f/max(length(there),.0001f));
    float shell=radius+1.25f+float(lane%5u)*.17f;
    float facing=dot(normal,radial);
    vec3 tangent=radial-normal*facing;
    if(dot(tangent,tangent)<.0001f&&facing<0.f){
        float angle=float(lane%144u)*2.39996323f;
        vec3 side=vec3(cos(angle),0.f,sin(angle));
        tangent=side-normal*dot(side,normal);
        if(dot(tangent,tangent)<.0001f)tangent=vec3(0.f,1.f,0.f);
    }
    vec3 direction=normal+tangent*(min(.55f,4.f/shell)/max(length(tangent),.0001f));
    waypoint=center+(stage==1u?direction*(1.f/max(length(direction),.0001f)):radial)*shell;
    return stage==1u?facing<.90f:length(position-waypoint)>.8f;
}

// Clear the wall vertically before crossing the mandatory, seat-aligned mouth point.
CMI_GEODE_FN vec3 cmiGeodeMouthTarget(vec3 position,vec3 seat,vec3 mouth,float shaftRadius) {
    vec3 radial=vec3(position.x-mouth.x,0.f,position.z-mouth.z);
    float innerRadius=max(.5f,shaftRadius-.85f);
    if(position.y<mouth.y-.4f&&dot(radial,radial)>innerRadius*innerRadius)
        return vec3(position.x,mouth.y,position.z);
    return vec3(seat.x,mouth.y,seat.z);
}

// Static route knots are cell centers relative to the block containing the shaft mouth.
CMI_GEODE_FN vec3 cmiGeodeRoutePoint(uint knot,vec3 mouth) {
    int x=int(knot&1023u),y=int((knot>>10u)&1023u),z=int((knot>>20u)&1023u);
    return vec3(floor(mouth.x),floor(mouth.y),floor(mouth.z))+vec3(float((x^512)-512)+.5f,float((y^512)-512)+.2f,float((z^512)-512)+.5f);
}

CMI_GEODE_FN bool cmiGeodeAtWaypoint(vec3 position,vec3 waypoint) {
    vec3 gap=waypoint-position;
    return dot(gap,gap)<=.16f*.16f;
}

CMI_GEODE_FN float cmiGeodeBrakingCap(float remaining,float passSpeed,float maxSpeed) {
    return min(maxSpeed,sqrt(passSpeed*passSpeed+36.f*max(0.f,remaining-.01f)));
}

CMI_GEODE_FN vec3 cmiGeodeDesired(vec3 position,vec3 target,vec3 reference,bool entering,
        CMI_GEODE_OUT(float) cap) {
    vec3 delta=target-position;
    float remaining=length(delta);
    // Leave speed in reserve for the turn at the mouth. Only the final target brakes to a hover.
    float passSpeed=entering?1.5f:0.f;
    float approach=cmiGeodeBrakingCap(remaining,passSpeed,13.f);
    cap=approach+length(reference);
    float speed=min(approach,max(3.2f*remaining,passSpeed));
    return reference+delta*(speed/max(remaining,.000001f));
}

// Close in the moving seat's frame. Reserve acceleration for lateral
// corrections and brake before reaching the swept capture window.
CMI_GEODE_FN vec3 cmiGeodePursuit(vec3 position,vec3 target,vec3 reference,bool entering,
        CMI_GEODE_OUT(float) cap) {
    vec3 delta=target-position;
    float remaining=length(delta);
    float passThrough=entering?2.f:0.f;
    float approach=min(20.f,sqrt(passThrough*passThrough+60.f*max(0.f,remaining-.02f)));
    cap=approach+length(reference);
    float speed=min(approach,max(6.f*remaining,passThrough));
    return reference+delta*(speed/max(remaining,.000001f));
}

CMI_GEODE_FN vec3 cmiGeodePursuitVelocity(vec3 velocity,vec3 desired,float dt) {
    vec3 change=desired-velocity;
    return velocity+change*min(1.f,36.f*dt/max(length(change),.000001f));
}

CMI_GEODE_FN vec3 cmiGeodeVelocity(vec3 velocity,vec3 desired,float dt) {
    vec3 change=desired-velocity;
    return velocity+change*min(1.f,18.f*dt/max(length(change),.000001f));
}

CMI_GEODE_FN vec3 cmiGeodeReturnDesired(vec3 position,vec3 waypoint,float maxSpeed,CMI_GEODE_OUT(float) cap) {
    vec3 offset=waypoint-position;
    float remaining=length(offset);
    // Ease into the upward exit tangent and keep speed through the mouth.
    float u=min(1.f,remaining);
    offset.y+=.65f*(1.f-u*u*(3.f-2.f*u));
    cap=min(maxSpeed,sqrt(16.f+36.f*remaining));
    float speed=min(cap,4.f+3.2f*remaining);
    return offset*(speed/max(length(offset),.000001f));
}

CMI_GEODE_FN bool cmiGeodeHandoffDone(vec3 motion,vec3 desired,float cap,float elapsed) {
    vec3 error=motion-desired*min(1.f,cap/max(length(desired),.000001f));
    return dot(error,error)<.000001f||elapsed>=1.25f;
}

#ifdef CMI_GEODE_OWN
#undef CMI_GEODE_OWN
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#endif
