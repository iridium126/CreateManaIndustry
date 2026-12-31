#version 450 core
// Iris native composite for the geode impact volume. The gas, light and
// raymarch passes run in compute; this shader only resolves the prepared
// half-resolution volume into the scene buffer with the pack's own exposure,
// gamma and bloom downstream.
#pragma cmi_include world_effect_space.glsl

uniform sampler2D DiffuseSampler0;
uniform sampler2D DiffuseDepthSampler;
uniform sampler2D CmiVolume;
uniform sampler3D CmiLightFar[2];
uniform vec4 CmiOriginGain[2];
uniform vec3 CmiBox[2];
uniform vec3 CmiBlast[2];
uniform int CmiVolumeReady;
uniform int OutputMode;
uniform int ExposureMode;
uniform sampler2D ExposureSampler;
uniform int ExposureBound;
uniform vec4 ExposureParams;
uniform vec2 ExposureRange;

in vec2 texCoord;
out vec4 fragColor;

vec3 surfaceSpill(sampler3D field,vec4 originGain,vec3 blast,vec3 box,vec3 position,vec3 normal){
    if(originGain.w<=0.)return vec3(0.);
    vec3 uvw=(position-originGain.xyz)/box;
    vec3 lf=texture(field,clamp(uvw,vec3(0.),vec3(1.))).xyz;
    vec3 delta=blast-position;
    vec3 toFire=delta*inversesqrt(max(dot(delta,delta),1e-6));
    float diff=clamp(dot(normal,toFire)*.75+.25,0.,1.);
    vec3 outside=uvw-clamp(uvw,vec3(0.),vec3(1.));
    return (lf/(1.+lf.r))*diff*originGain.w*exp(-dot(outside,outside)*10.);
}

void main(){
    vec4 scene=OutputMode==3?vec4(0.0):texture(DiffuseSampler0,texCoord);
    float sceneDepth=texture(DiffuseDepthSampler,texCoord*CmiSceneRaster.xy).r;
    gl_FragDepth=sceneDepth;
    if(CmiVolumeReady==0){
        if(OutputMode==3)discard;
        fragColor=scene;
        return;
    }
    vec4 vol=texture(CmiVolume,texCoord);
    float trans=clamp(vol.a,0.,1.);
    vec4 view=CmiWorldCamera.IProjMat*vec4((texCoord-CmiSceneRaster.zw)*2.-1.,min(sceneDepth,.999999)*2.-1.,1.);
    vec3 world=(CmiWorldCamera.IViewMat*(view/view.w)).xyz;
    vec3 area=cross(dFdx(world),dFdy(world));
    float area2=dot(area,area);
    vec3 spill=vec3(0.);
    if(sceneDepth<1.&&area2>1e-12){
        vec3 normal=area*inversesqrt(area2);
        spill=surfaceSpill(CmiLightFar[0],CmiOriginGain[0],CmiBlast[0],CmiBox[0],world,normal)
            +surfaceSpill(CmiLightFar[1],CmiOriginGain[1],CmiBlast[1],CmiBox[1],world,normal);
    }
    if(trans==1.&&all(equal(vol.rgb+spill,vec3(0.)))){
        if(OutputMode==3)discard;
        fragColor=scene;
        return;
    }
    if(OutputMode==3){
        fragColor=vec4((vol.rgb+spill*trans)*CmiRadianceScale,1.-trans);
        return;
    }
    if(OutputMode==2){
        fragColor=vec4(vol.rgb+scene.rgb*trans,(1.-trans)+scene.a*trans);
        return;
    }
    if(OutputMode==1){
        float covA=clamp(scene.a,0.,1.);
        float impactAlpha=1.-trans;
        float scale=1.;
        if(ExposureBound==1){
            float exposure=texelFetch(ExposureSampler,min(ivec2(int(ExposureParams.x),int(ExposureParams.y)),textureSize(ExposureSampler,0)-1),0).r;
            if(exposure>.001)scale=clamp(1./exposure,ExposureRange.x,ExposureRange.y);
        }
        vec3 outRGB=scene.rgb+(vol.rgb+spill*trans)*scale*ExposureParams.z*(1.-covA);
        fragColor=vec4(outRGB,covA+impactAlpha*(1.-covA));
        return;
    }
    vec3 radiance=vol.rgb+spill*trans;
    if(ExposureMode==2)radiance*=ExposureParams.x;
    fragColor=vec4(cmiEncodeScene(cmiDecodeScene(scene.rgb)*trans+radiance),scene.a);
}
