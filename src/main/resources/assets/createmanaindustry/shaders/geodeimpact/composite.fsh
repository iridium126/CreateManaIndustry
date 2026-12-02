#version 450 core
// Premultiplied volume over the scene, plus fire light spilling onto visible surfaces.
layout(binding=3) uniform sampler2D uVolume;
layout(binding=4) uniform sampler2D uDepth;
layout(binding=5) uniform sampler3D uLightFar[2];
uniform mat4 uInvViewProj;
uniform vec4 uOriginGain[2];
uniform vec3 uBox;
uniform vec3 uBlast[2];
in vec2 vUv;
out vec4 fragColor;

vec3 surfaceSpill(sampler3D field,vec4 originGain,vec3 blast,vec3 position,vec3 normal){
    if(originGain.w<=0.)return vec3(0.);
    vec3 uvw=(position-originGain.xyz)/uBox;
    vec3 lf=texture(field,clamp(uvw,vec3(0.),vec3(1.))).xyz;
    vec3 delta=blast-position;
    vec3 toFire=delta*inversesqrt(max(dot(delta,delta),1e-6));
    float diff=clamp(dot(normal,toFire)*.75+.25,0.,1.);
    vec3 outside=uvw-clamp(uvw,vec3(0.),vec3(1.));
    return (lf/(1.+lf.r))*diff*originGain.w*exp(-dot(outside,outside)*10.);
}

void main(){
    vec4 vol=texture(uVolume,vUv);
    float trans=clamp(vol.a,0.,1.);
    vec3 spill=vec3(0.);
    float depth=texelFetch(uDepth,ivec2(gl_FragCoord.xy),0).r;
    vec4 wp4=uInvViewProj*vec4(vUv*2.-1.,min(depth,.999999)*2.-1.,1.);
    vec3 wp=wp4.xyz/wp4.w;
    vec3 area=cross(dFdx(wp),dFdy(wp));
    float area2=dot(area,area);
    if(depth<1.&&area2>1e-12){
        vec3 normal=area*inversesqrt(area2);
        spill=surfaceSpill(uLightFar[0],uOriginGain[0],uBlast[0],wp,normal)
            +surfaceSpill(uLightFar[1],uOriginGain[1],uBlast[1],wp,normal);
    }
    vec3 radiance=vol.rgb+spill*trans;
    // Keep bright rose highlights distinct on the vanilla LDR target.
    float peak=max(max(radiance.r,radiance.g),radiance.b);
    if(peak>.62)radiance*=(.62+.38*(1.-exp(-(peak-.62)/.65)))/peak;
    fragColor=vec4(radiance,1.-trans);
}
