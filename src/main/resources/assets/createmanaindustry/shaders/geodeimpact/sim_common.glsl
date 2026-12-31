// Impact fields are world-aligned. Launch fields are in an orthonormal body frame.
uniform int uFlight;
uniform int uBreaking, uStage;
uniform vec4 uBody; // centre relative to contact, visual radius, in simulation units
uniform vec3 uIncoming;
layout(binding=9) uniform usampler3D uRock;
uniform vec4 uWind; // aft speed, heat input, change of aft axis in the local YZ plane
uniform vec3 uSpin;
uniform vec3 uOrigin;
uniform vec3 uBox;
uniform ivec3 uGrid;
uniform ivec3 uVelGrid;
uniform ivec3 uLightGrid;
uniform ivec3 uFarGrid;
uniform float uDt;
uniform float uTime;
uniform uint uSeed;
uniform vec3 uBlast;
uniform float uDissipate;
uniform vec4 uShape; // fire radius, flame height, smoke height, dust radius
uniform float uStrength;
uniform float uPeak;

layout(binding=4) uniform sampler3D uFlow;
layout(binding=5) uniform sampler3D uNoise;
layout(binding=11) uniform usampler3D uSolidMask;

// A launch keeps the original integer plot texture. Impact masks are already in velocity cells.
uniform vec4 uPlotX,uPlotY,uPlotZ; // rotation rows and pivot relative to the minimum plot corner
uniform vec3 uPitch; // block size along each plot axis in tunnel units
mat3 plotToTunnel(){return mat3(uPlotX.xyz,uPlotY.xyz,uPlotZ.xyz);}
vec3 plotVector(vec3 v){return (v*plotToTunnel())/uPitch;}
vec3 plotCoord(vec3 p){return plotVector(p)+vec3(uPlotX.w,uPlotY.w,uPlotZ.w);}
// Pressure.w stores the blocked links in -X,+X,-Y,+Y,-Z,+Z order.
const int X0=1,X1=2,Y0=4,Y1=8,Z0=16,Z1=32;
bool plotOccupied(vec3 q){
    if(any(lessThan(q,vec3(0.)))||any(greaterThanEqual(q,vec3(textureSize(uSolidMask,0)))))return false;
    return texelFetch(uSolidMask,ivec3(q),0).r!=0u;
}

uint cmiMix(uint v){v=(v^(v>>16u))*0x7feb352du;v=(v^(v>>15u))*0x846ca68bu;return v^(v>>16u);}
float cmiRand(uint seed){seed=cmiMix(seed);return float(seed&0xffffffu)/16777215.;}
vec3 cmiRand3(uint seed){return vec3(cmiRand(seed),cmiRand(seed+0x9e3779b9u),cmiRand(seed+0x85ebca6bu));}

vec3 cmiWorldOf(ivec3 c,ivec3 grid){return uOrigin+(vec3(c)+vec3(.5))/vec3(grid)*uBox;}
vec3 cmiUvw(vec3 world){return (world-uOrigin)/uBox;}
vec3 cmiFlow(vec3 world,float period,vec3 shift){return texture(uFlow,world/period+shift).xyz*2.-1.;}
ivec3 cmiGridTop(ivec3 grid){return grid-1;}

uint mineralAt(vec3 q){
    if(any(lessThan(q,vec3(0.)))||any(greaterThanEqual(q,vec3(textureSize(uRock,0)))))return 0u;
    return texelFetch(uRock,ivec3(q),0).r;
}
vec3 blockCentre(vec3 q){
    return uBody.xyz+plotToTunnel()*((floor(q)+.5-vec3(uPlotX.w,uPlotY.w,uPlotZ.w))*uPitch);
}
// The contact wave advances block by block. Thin crystals fracture before basalt.
float breakTime(vec3 q,uint mineral){
    vec3 p=blockCentre(q);
    vec3 into=-uIncoming/max(length(uIncoming),.001);
    float wave=(length(p)*.71+max(0.,dot(p,into))*.29)/max(.1,2.*uBody.w);
    float delay=min(1.,wave)*mix(.34,.185,smoothstep(5.,34.,length(uIncoming)));
    uvec3 cell=uvec3(floor(q));
    float variation=.80+.32*cmiRand(uSeed^cell.x^cell.y*0x85ebca6bu^cell.z*0xc2b2ae35u);
    return .012+delay*variation*(mineral==4u?.62:mineral==1u?1.13:1.);
}
bool intact(vec3 p){
    if(uBreaking==0)return false;
    vec3 q=plotCoord(p-uBody.xyz);
    uint m=mineralAt(q);
    return m!=0u&&uTime<breakTime(q,m);
}

bool cmiSolidCell(ivec3 c){
    if(any(lessThan(c,ivec3(0)))||any(greaterThanEqual(c,uVelGrid)))return uFlight==0;
    if(uFlight==1)return plotOccupied(plotCoord(cmiWorldOf(c,uVelGrid)-uBlast));
    return texelFetch(uSolidMask,c,0).r>127u||intact(cmiWorldOf(c,uVelGrid)-uBlast);
}
bool cmiSolidWorld(vec3 world){
    if(uFlight==1)return plotOccupied(plotCoord(world-uBlast));
    vec3 uvw=cmiUvw(world);
    if(any(lessThan(uvw,vec3(0.)))||any(greaterThanEqual(uvw,vec3(1.))))return true;
    return texelFetch(uSolidMask,ivec3(uvw*vec3(uVelGrid)),0).r>127u||intact(world-uBlast);
}

// Art swatches converted from display sRGB to linear before scattering and compositing.
const vec3 CMI_WARM_WHITE=vec3(1.,.8963,.9387);
const vec3 CMI_STEAM_WHITE=vec3(.9216,.7913,.9047);
const vec3 CMI_STEAM_SHADE=vec3(.4678,.3515,.5333);
const vec3 CMI_KEY_DIR=vec3(-.55,.65,.5);

float cmiPeak(vec3 v){return max(max(v.r,v.g),v.b);}
vec3 cmiHoldHue(vec3 v){return v/(cmiPeak(v)*.58+1.);}
