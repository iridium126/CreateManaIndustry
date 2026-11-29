#version 430 core
uniform mat4 uViewProjection;
uniform vec3 uOrigin;
uniform float uAge;
uniform float uPower;
uniform uint uSeed;
uniform int uMode;
uniform bool uWet;
uniform vec4 uBasalt, uCalcite, uAmethyst;
out vec3 vNormal;
out vec3 vRelative;
out vec2 vUv;
out vec3 vBarycentric;
out float vFade;
flat out int vMaterial;
out vec2 vAtlasUv;

float random(uint seed) {
    seed ^= seed >> 16u;
    seed *= 0x7feb352du;
    seed ^= seed >> 15u;
    seed *= 0x846ca68bu;
    seed ^= seed >> 16u;
    return float(seed & 65535u) / 65535.;
}
vec3 rotate(vec3 v, vec3 axis, float angle) {
    float c=cos(angle), s=sin(angle);
    return v*c + cross(axis,v)*s + axis*dot(axis,v)*(1.-c);
}
vec3 octa(int i, uint seed) {
    const vec3 corners[6] = vec3[6](vec3(1,0,0),vec3(0,0,1),vec3(-1,0,0),vec3(0,0,-1),vec3(0,1,0),vec3(0,-1,0));
    vec3 p = corners[i]*(.68+.58*random(seed+uint(i)*19u));
    p.y *= .66;
    if (i<4) p.y += random(seed+uint(i)*31u)*.28-.14;
    return p;
}
vec3 jewel(int i) {
    if (i == 12) return vec3(.12,1.25,.05);
    if (i == 13) return vec3(0,-.56,0);
    float a=float(i%6)*1.0471975512;
    return vec3(.41*cos(a), i<6?-.43:.51, .41*sin(a));
}
vec3 rockVertex(int face, int corner, uint seed) {
    int edge=face%4, next=(edge+1)%4;
    int index=corner==0?(face<4?4:5):corner==1?(face<4?next:edge):(face<4?edge:next);
    return octa(index,seed);
}
vec3 crystalVertex(int face,int corner) {
    int edge=face%6,next=(edge+1)%6;
    int i;
    if(face<6)i=corner==0?edge:corner==1?next:edge+6;
    else if(face<12)i=corner==0?next:corner==1?next+6:edge+6;
    else if(face<18)i=corner==0?edge+6:corner==1?next+6:12;
    else i=corner==0?next:corner==1?edge:13;
    return jewel(i);
}
void main() {
    int corner=gl_VertexID%3,face=gl_VertexID/3;
    vBarycentric=corner==0?vec3(1,0,0):corner==1?vec3(0,1,0):vec3(0,0,1);
    vUv=corner==0?vec2(.03,.06):corner==1?vec2(.94,.12):vec2(.45,.96);
    vAtlasUv=vec2(0);
    if (uMode>=3) {
        int step=gl_VertexID/6;
        int vert=gl_VertexID%6;
        float a=float(step+((vert==1||vert==4||vert==5)?1:0))*6.2831853/96.;
        float t=uAge*uAge;
        float radius=.6+uAge*(uMode==3?18.:10.)*uPower/16.;
        float width=.22+.46*uAge;
        float r=radius+((vert==2||vert==3||vert==5)?width:0.);
        vec3 p=vec3(sin(a)*r,.12+uAge*.26,cos(a)*r);
        vMaterial=uMode==3?3:4;
        vNormal=vec3(0,1,0);
        vRelative=uOrigin+p;
        vFade=pow(clamp(1.-uAge/.95,0.,1.),2.)*(.62+.38*cos(a*14.+7.*t));
        gl_Position=uViewProjection*vec4(vRelative,1);
        return;
    }

    bool crystal=uMode!=0;
    uint seed=uSeed+uint(gl_InstanceID)*0x9e3779b9u+(crystal?0x58f342bdu:0u);
    float angle=random(seed+1u)*6.2831853;
    float y=.18+.82*random(seed+2u);
    vec3 direction=vec3(cos(angle)*sqrt(1.-y*y),y,sin(angle)*sqrt(1.-y*y));
    vec3 velocity=direction*(crystal?11.+15.*random(seed+3u):5.+18.*random(seed+3u))*(uPower/16.);
    float gravity=uWet?8.:14.;
    float waterDrag=uWet?.62:1.;
    float t=uAge*waterDrag;
    vec3 center=velocity*t+vec3(0.,.4-.5*gravity*t*t,0.);
    if (!crystal && center.y<.04) {
        float landing=(velocity.y+sqrt(velocity.y*velocity.y+.8*gravity))/gravity;
        float elapsed=max(0.,t-landing);
        center.y=max(.04,elapsed*sqrt(velocity.y*velocity.y+.8*gravity)*.29-.5*gravity*elapsed*elapsed);
        center.xz=velocity.xz*(landing+.3*elapsed);
    }
    float size=crystal?mix(.08,.55,random(seed+4u)):gl_InstanceID<24
        ?mix(.77,1.1,random(seed+4u)):mix(.18,.76,pow(random(seed+4u),1.7));
    float fade=clamp((crystal?2.35:3.1)-uAge,0.,1.);
    center+=direction*1.7*random(seed+15u);
    vec3 axis=normalize(vec3(.2+random(seed+5u),.1+random(seed+6u),.3+random(seed+7u)));
    float spin=(4.+7.*random(seed+9u))*t;
    vec3 a=crystal?crystalVertex(face,0):rockVertex(face,0,seed);
    vec3 b=crystal?crystalVertex(face,1):rockVertex(face,1,seed);
    vec3 c=crystal?crystalVertex(face,2):rockVertex(face,2,seed);
    vec3 p=corner==0?a:corner==1?b:c;
    vNormal=rotate(normalize(cross(b-a,c-a)),axis,spin);
    vMaterial=crystal?2:(random(seed+13u)<.56?0:1);
    vec4 rect=vMaterial==0?uBasalt:vMaterial==1?uCalcite:uAmethyst;
    vAtlasUv=mix(rect.xy,rect.zw,vUv);
    vRelative=uOrigin+center+rotate(p,axis,spin)*size*fade;
    vFade=fade*(.72+.28*random(seed+8u));
    gl_Position=uViewProjection*vec4(vRelative,1);
}

