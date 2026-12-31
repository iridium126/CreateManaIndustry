// Shared by both lighting grids, shadow integration and the camera. Channel semantics
// match LAUNCH. The plasma spectrum persists as the hot mineral continuum takes over.
float impactExtinction(vec4 g){
    return dot(g.yzw,vec3(.43,.79,1.64));
}
vec3 impactEmission(vec4 g){
    float t=g.x;
    float t2=t*t;
    vec3 arc=launchEmission(vec4(t,g.y,0.,0.));
    vec3 mineral=mix(vec3(1.,.032,.003),vec3(1.,.25,.019),smoothstep(.43,1.08,t));
    mineral=mix(mineral,vec3(1.,.70,.24),smoothstep(1.04,1.78,t));
    mineral=mix(mineral,vec3(1.,.95,.78),smoothstep(1.8,2.64,t));
    float glow=g.z*t2*(.68+.42*t2)*smoothstep(.2,.7,t);
    return arc*mix(1.,.22,smoothstep(.12,.85,g.z))+mineral*glow*1.14;
}
