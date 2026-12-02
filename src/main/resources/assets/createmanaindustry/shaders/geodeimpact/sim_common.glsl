// Shared layout and helpers for the geode impact gas simulation.
// Box is fixed in world space; gas runs at uGrid, velocity at uVelGrid.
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

uint cmiMix(uint v){v=(v^(v>>16u))*0x7feb352du;v=(v^(v>>15u))*0x846ca68bu;return v^(v>>16u);}
float cmiRand(uint seed){seed=cmiMix(seed);return float(seed&0xffffffu)/16777215.;}
vec3 cmiRand3(uint seed){return vec3(cmiRand(seed),cmiRand(seed+0x9e3779b9u),cmiRand(seed+0x85ebca6bu));}

vec3 cmiWorldOf(ivec3 c,ivec3 grid){return uOrigin+(vec3(c)+vec3(.5))/vec3(grid)*uBox;}
vec3 cmiUvw(vec3 world){return (world-uOrigin)/uBox;}
vec3 cmiFlow(vec3 world,float period,vec3 shift){return texture(uFlow,world/period+shift).xyz*2.-1.;}
ivec3 cmiGridTop(ivec3 grid){return grid-1;}

bool cmiSolidCell(ivec3 c){
    if(any(lessThan(c,ivec3(0)))||any(greaterThanEqual(c,uVelGrid)))return true;
    return texelFetch(uSolidMask,c,0).r>127u;
}
bool cmiSolidWorld(vec3 world){
    return cmiSolidCell(ivec3(floor(cmiUvw(world)*vec3(uVelGrid))));
}

// Art swatches converted from display sRGB to linear before scattering and compositing.
const vec3 CMI_WARM_WHITE=vec3(1.,.8963,.9387);
const vec3 CMI_ROSE=vec3(.8796,.3231,.6584);
const vec3 CMI_MAGENTA=vec3(.5776,.1912,.8308);
const vec3 CMI_BLUE_VIOLET=vec3(.1912,.0802,.5520);
const vec3 CMI_SOOT_SHADE=vec3(.0423,.0242,.0630);
const vec3 CMI_SOOT_LIGHT=vec3(.4233,.2423,.4342);
const vec3 CMI_DUST=vec3(.3515,.2542,.3663);
const vec3 CMI_STEAM_WHITE=vec3(.9216,.7913,.9047);
const vec3 CMI_STEAM_SHADE=vec3(.4678,.3515,.5333);
const vec3 CMI_KEY_DIR=vec3(-.55,.65,.5);

float cmiPeak(vec3 v){return max(max(v.r,v.g),v.b);}
vec3 cmiHoldHue(vec3 v){return v/(cmiPeak(v)*.22+1.);}
vec3 cmiFireColor(float T,float white){
    vec3 c=mix(CMI_BLUE_VIOLET,CMI_MAGENTA,smoothstep(.16,.5,T));
    c=mix(c,CMI_ROSE,smoothstep(.75,1.25,T));
    c=mix(c,mix(CMI_ROSE,CMI_WARM_WHITE,white),smoothstep(1.4,2.1,T));
    return c*pow(max(T-.2,0.),1.9);
}
float cmiExtinction(vec4 gas){return gas.y*1.9+gas.z*.7+gas.x*.4;}
