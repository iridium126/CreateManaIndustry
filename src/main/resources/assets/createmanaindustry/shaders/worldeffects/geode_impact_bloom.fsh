#version 450 core
// Read bloom energy from the impact so activating the effect never blooms terrain or sky.
uniform sampler2D CmiVolume;
uniform float CmiBloomAspect = 0.5625;
in vec2 texCoord;
out vec4 fragColor;

void main(){
    vec2 px=vec2(CmiBloomAspect,1.)/1080.;
    vec3 sum=vec3(0.);
    float weight=0.;
    for(int i=0;i<16;i++){
        float a=float(i)*2.39996323;
        float r=5.+float(i%4)*10.;
        vec2 o=vec2(cos(a),sin(a))*px*r;
        vec3 tap=texture(CmiVolume,texCoord+o).rgb;
        float w=1./(1.+float(i)*.22);
        float peak=max(max(tap.r,tap.g),tap.b);
        sum+=tap*smoothstep(.85,1.65,peak)*w;
        weight+=w;
    }
    vec3 bright=sum/max(weight,1e-4);
    vec3 glow=bright*.48;
    glow/=1.+max(max(glow.r,glow.g),glow.b);
    fragColor=vec4(glow,0.0);
}
