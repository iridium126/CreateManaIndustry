#version 450 core
#pragma cmi_include sim_common.glsl
in float vHeat;
in vec2 vStreak;
layout(binding=4) uniform sampler2D uDepth;
uniform ivec2 uSize;
uniform vec4 uRaster;
uniform float uVisibility;
out vec4 fragColor;
void main(){
    float depth=texture(uDepth,gl_FragCoord.xy*uRaster.xy/vec2(uSize)).r;
    if(gl_FragCoord.z>depth)discard;
    float along=smoothstep(0.,1.,vStreak.x);
    float coverage=(1.-smoothstep(.28,1.,abs(vStreak.y)))*(1.-along);
    vec3 head=mix(vec3(1.,.22,.045),CMI_WARM_WHITE,vHeat*.72);
    vec3 c=mix(head,vec3(.91,.13,.024),along);
    if(uFlight==1)c=mix(vec3(1.,.095,.012),vec3(1.,.76,.26),vHeat*(1.-along));
    fragColor=vec4(c*vHeat*vHeat*coverage*4.4*uVisibility,0.);
}
