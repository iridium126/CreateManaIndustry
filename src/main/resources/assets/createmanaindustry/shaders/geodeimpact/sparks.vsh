#version 450 core
#pragma cmi_include sim_common.glsl
#pragma cmi_include launch_voxels.glsl
// Screen-stretched streaks: a quad from the previous to the current position.
layout(std430,binding=0) readonly buffer Sparks { vec4 sparkData[]; };
uniform mat4 uViewProjection;
uniform vec3 uCamera;
uniform ivec2 uSize;
uniform vec4 uRaster;
uniform int uPreview;
uniform float uScale;
uniform vec3 uAft,uUp;
out float vHeat;
out vec2 vStreak;

void main(){
    int i=gl_InstanceID*2;
    vec4 pl=sparkData[i];
    vec4 vs=sparkData[i+1];
    if(pl.w<=0.){
        gl_Position=vec4(2.,2.,2.,1.);
        vHeat=0.;
        return;
    }
    vec3 pos=pl.xyz*uScale-uCamera;
    vec3 streak=vs.xyz*(.038*uScale);
    if(uFlight==1){
        mat3 basis=mat3(uAft,uUp,cross(uAft,uUp));
        pos=basis*pl.xyz*uScale-uCamera;
        streak=basis*vs.xyz*uScale*(.014+.044*vs.w*vs.w);
        if(uPreview==1){
            vec3 eye=transpose(basis)*uCamera/uScale;
            vec3 face;
            if(tracePlot(plotCoord(eye),plotVector(pl.xyz-eye),face)<1.){
                gl_Position=vec4(2.,2.,2.,1.);
                return;
            }
        }
    }
    vec4 a=uViewProjection*vec4(pos,1.);
    vec4 b=uViewProjection*vec4(pos-streak,1.);
    const float nearW=.001;
    if(max(a.w,b.w)<=nearW){
        gl_Position=vec4(2.,2.,2.,1.);
        vHeat=0.;
        return;
    }
    if(a.w<nearW)a=mix(a,b,(nearW-a.w)/(b.w-a.w));
    if(b.w<nearW)b=mix(b,a,(nearW-b.w)/(a.w-b.w));
    int corner=gl_VertexID%6;
    float along=(corner==1||corner==2||corner==4)?1.:0.;
    float sgn=(corner==2||corner==4||corner==5)?1.:-1.;
    vec2 na=a.xy/a.w,nb=b.xy/b.w;
    vec2 aspect=vec2(float(uSize.x)/float(uSize.y),1.);
    vec2 d=(nb-na)*aspect;
    vec2 dir=d/max(length(d),1e-5);
    vec2 side=vec2(-dir.y,dir.x);
    vec4 clip=mix(a,b,along);
    float width=.0032*mix(.65,1.2,vs.w)*mix(1.,.26,along);
    if(uFlight==1)width*=.72;
    clip.xy+=side/aspect*sgn*width*clip.w;
    clip.xy+=uRaster.zw*2.0*clip.w;
    gl_Position=clip;
    vHeat=uFlight==1?smoothstep(0.,.53,pl.w)*vs.w:clamp(pl.w/1.15,0.,1.);
    vStreak=vec2(along,sgn);
}
