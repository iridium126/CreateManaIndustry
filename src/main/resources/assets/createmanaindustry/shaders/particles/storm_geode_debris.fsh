#version 430 core
uniform sampler2D uAtlas;
uniform vec4 uBasalt, uCalcite, uAmethyst;
uniform float uAge;
uniform bool uWet;
uniform int uMode;
in vec3 vNormal;
in vec3 vRelative;
in vec2 vUv;
in vec3 vBarycentric;
in float vFade;
flat in int vMaterial;
layout(location=0) out vec4 outColor;
void main(){
    if(vFade<.012)discard;
    if(vMaterial>=3){
        vec3 tint=uWet?vec3(.19,.53,.99):vMaterial==3?vec3(.62,.36,1.):vec3(.32,.62,1.);
        outColor=vec4(tint*vFade, vFade);
        return;
    }
    vec3 normal=normalize(vNormal)*(gl_FrontFacing?1.:-1.);
    float light=.38+.62*max(0.,dot(normal,normalize(vec3(.35,.85,.22))));
    float edge=min(vBarycentric.x,min(vBarycentric.y,vBarycentric.z));
    vec4 rect=vMaterial==0?uBasalt:vMaterial==1?uCalcite:uAmethyst;
    vec3 surface=texture(uAtlas,mix(rect.xy,rect.zw,vUv)).rgb;
    if(uMode==2){
        float line=1.-smoothstep(.012,.067,edge);
        float flash=exp(-uAge*5.);
        vec3 emission=mix(vec3(.39,.14,.92),vec3(.9,.73,1.),flash)*(flash+.52*line)*vFade;
        outColor=vec4(emission, vFade);
        return;
    }
    if(vMaterial==2)surface=mix(surface*.51,vec3(.65,.35,.89),1.-smoothstep(0.,.18,edge));
    else surface=mix(surface, vMaterial==0?vec3(.19,.18,.21):vec3(.74,.69,.64),.24);
    vec3 color=surface*light*vFade;
    if(uWet)color=mix(color,vec3(.07,.24,.34),clamp(length(vRelative)/95.,.2,.7));
    outColor=vec4(color,1);
}

