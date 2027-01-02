#include "StormLayout.hlsli"

cbuffer StormDispatch : register(b0) {
    uint capacity, terrainMask, terrainRevision, terrainOverflow;
    uint commandFirst, commandCount, commandMode, featherEnabled;
    uint publishDisplay, simulationProbes, terrainBoxes, hasRegional;
    uint2 unitBlas,terrainBlas;
    uint terrainEdited,movingActive;
    uint2 editPad;
};

StructuredBuffer<StormTick> tickInput : register(t0);
StructuredBuffer<StormControl> controls : register(t1);
StructuredBuffer<float4> players : register(t2);
StructuredBuffer<int4> terrainRows : register(t3);
StructuredBuffer<uint> terrainCells : register(t4);
StructuredBuffer<float> domeRecords : register(t5);
StructuredBuffer<uint> domeKeys : register(t6);
StructuredBuffer<uint> domeFlowsDevice : register(t7);
RaytracingAccelerationStructure scene : register(t8);
StructuredBuffer<uint> terrainEdits : register(t9);
StructuredBuffer<uint> movingTerrain : register(t10);
StructuredBuffer<uint> shaftGrid : register(t11);

RWStructuredBuffer<StormStepMember> members : register(u0);
RWStructuredBuffer<StormDomeMember> assignments : register(u1);
RWStructuredBuffer<StormRoute> routes : register(u2);
RWStructuredBuffer<StormDome> attacks : register(u3);
RWStructuredBuffer<StormHelix> helixes : register(u4);
RWStructuredBuffer<StormColumn> columns : register(u5);
RWStructuredBuffer<StormColumnMember> columnStates : register(u6);
RWStructuredBuffer<StormColumnRestore> restores : register(u7);
RWByteAddressBuffer batches : register(u8);
globallycoherent RWStructuredBuffer<StormFeatherCell> featherCells : register(u9);
RWByteAddressBuffer feathers : register(u10);
RWStructuredBuffer<uint> attempts : register(u11);
RWByteAddressBuffer snapshot : register(u12);
RWByteAddressBuffer receipt : register(u13);
RWByteAddressBuffer instances : register(u14);
RWStructuredBuffer<float4> hints : register(u15);
RWStructuredBuffer<uint> domePauseBits : register(u16);
RWStructuredBuffer<StormFormation> formations : register(u17);

uint domeBitmapOffset(uint base,uint slot,uint word) { return base+(slot*domeBitmapWords+word)*4u; }
uint domeContactOffset(uint slot) { return CMI_RESOURCE_STORM_DOME_CONTACT_OFFSET+slot*CMI_RESOURCE_STORM_DOME_CONTACT_BYTES; }
uint columnBatchOffset(uint slot) { return CMI_RESOURCE_STORM_COLUMN_BATCH_OFFSET+slot*CMI_RESOURCE_STORM_COLUMN_BATCH_STRIDE; }
uint geodeBatchOffset(uint slot) { return CMI_RESOURCE_STORM_FORMATION_BATCH_OFFSET+slot*8u; }

#define CMI_NAV_FUNCTION
#define CMI_NAV_PARAMETER
#define CMI_NAV_ARGUMENT
#define CMI_NAV_READ(at) attempts[at]
#define CMI_NAV_WRITE(at,value) attempts[at]=value
#define CMI_NAV_LSB(mask) uint(firstbitlow(mask))
#define CMI_NAV_MEMBER_GRANTS
#include "../particle_common/StormNavigationQueue.h"
#undef CMI_NAV_MEMBER_GRANTS
#undef CMI_NAV_FUNCTION
#undef CMI_NAV_PARAMETER
#undef CMI_NAV_ARGUMENT
#undef CMI_NAV_READ
#undef CMI_NAV_WRITE
#undef CMI_NAV_LSB
bool requestStormSearch(uint kind,uint member) {
    uint word=kind*CMI_NAV_WORDS+(member>>5u), flag=1u<<(member&31u);
    if((attempts[CMI_NAV_GRANTS+word]&flag)!=0u)return true;
    uint old;
    InterlockedOr(attempts[CMI_NAV_REQUESTS+word],flag,old);
    if((old&flag)==0u)InterlockedAdd(attempts[CMI_NAV_KINDS+kind],1u);
    return false;
}
void cancelStormSearch(uint kind,uint member) {
    uint word=CMI_NAV_REQUESTS+kind*CMI_NAV_WORDS+(member>>5u), flag=1u<<(member&31u);
    if((attempts[word]&flag)==0u)return;
    uint old;
    InterlockedAnd(attempts[word],~flag,old);
    if((old&flag)!=0u)InterlockedAdd(attempts[CMI_NAV_KINDS+kind],0xffffffffu);
}

typedef float3 vec3;
float3 stormVec3(float x) { return x.xxx; }
float3 stormVec3(float4 x) { return x.xyz; }
float3 stormVec3(float x,float y,float z) { return float3(x,y,z); }
#define vec3(...) stormVec3(__VA_ARGS__)
#define fract frac
#define CMI_STORM_FN
#define CMI_STORM_OUT(T) out T
#include "storm_home.glsl"
#include "helix_spear.glsl"
#define vec4 float4
#define CMI_GEODE_FN
#define CMI_GEODE_OUT(T) out T
#include "storm_seat_target.glsl"
#define CMI_GRID_PARAM
#define CMI_GRID_ARG
#define CMI_GRID_READ(i) shaftGrid[i]
#include "storm_shaft_navigation.glsl"
#undef CMI_GRID_READ
#undef CMI_GRID_ARG
#undef CMI_GRID_PARAM
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#undef vec4
#undef CMI_STORM_FN
#undef CMI_STORM_OUT

#define CMI_MOVING_FN
#define CMI_MOVING_PARAMETER
#define CMI_MOVING_ARGUMENT
#define CMI_MOVING_OUT(T) out T
#define CMI_MOVING_Q float4
#define CMI_MOVING_QUAT(x,y,z,w) float4(x,y,z,w)
#define CMI_MOVING_FLOAT(v) asfloat(v)
#define CMI_MOVING_ON (movingActive!=0u)
#define CMI_MOVING_WORD(at) movingTerrain[at]
#include "storm_moving_collision.glsl"
#undef CMI_MOVING_FN
#undef CMI_MOVING_PARAMETER
#undef CMI_MOVING_ARGUMENT
#undef CMI_MOVING_OUT
#undef CMI_MOVING_Q
#undef CMI_MOVING_QUAT
#undef CMI_MOVING_FLOAT
#undef CMI_MOVING_ON
#undef CMI_MOVING_WORD

#include "StormCollision.hlsli"
#include "StormNavigation.hlsli"
#include "StormDome.hlsli"
#include "StormHelix.hlsli"
#define CMI_PARTITION_FN
#define CMI_PARTITION_PARAMETERS , uint first
#define CMI_PARTITION_LOW(i) controls[first + uint(i)].a.xyz
#define CMI_PARTITION_HIGH(i) controls[first + uint(i)].b.xyz
#include "storm_partition.glsl"
#undef CMI_PARTITION_HIGH
#undef CMI_PARTITION_LOW
#undef CMI_PARTITION_PARAMETERS
#undef CMI_PARTITION_FN

bool resolvePartitionMotion(StormTick tick, vec3 before, float scale, inout vec3 position, inout vec3 velocity) {
    if(tick.partitionCount==0)return false;
    vec3 clipped=cmiPartitionMove(before,position,scale,int(tick.partitionCount),tick.controls-tick.partitionCount);
    vec3 difference=abs(clipped-position);
    if(difference.x+difference.y+difference.z<.0001f)return false;
    position=clipped;
    if(difference.x>.0001f)velocity.x=0.f;
    if(difference.y>.0001f)velocity.y=0.f;
    if(difference.z>.0001f)velocity.z=0.f;
    return true;
}

#include "StormContact.hlsli"
#include "StormColumn.hlsli"
#include "StormMotion.hlsli"
#include "StormControls.hlsli"
#include "StormAdvance.hlsli"

#include "StormSpatial.hlsli"
#include "StormPublication.hlsli"
