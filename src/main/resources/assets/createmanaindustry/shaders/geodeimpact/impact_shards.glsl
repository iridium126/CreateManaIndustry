// Local positions relative to the contact. age < 0 means spent, radius == 0 means dormant.
struct Shard {
    vec4 centre;   // xyz, radius
    vec4 velocity; // xyz, age
    vec4 previous; // xyz, mineral
    vec4 rotation; // spin axis, angle
};
layout(std430,binding=1) buffer Shards { Shard shard[]; };
uniform int uShardCount;
float incandescent(Shard s){
    float span=.48+min(s.centre.w*2.35,.72);
    return (1.-smoothstep(.06,span,s.velocity.w))*(s.previous.w==1.?.54:1.);
}
