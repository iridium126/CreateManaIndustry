#include "storm_probe.glsl"
void storeInstance(uint index,float3 position,float3 half,uint mask,uint2 blas) {
    uint offset=index*64u;
    instances.Store4(offset,asuint(float4(half.x,0,0,position.x)));
    instances.Store4(offset+16u,asuint(float4(0,half.y,0,position.y)));
    instances.Store4(offset+32u,asuint(float4(0,0,half.z,position.z)));
    instances.Store4(offset+48u,uint4(index|(mask<<24u),0u,blas));
}

[numthreads(128,1,1)]
void prepareInstances(uint index:SV_DispatchThreadID) {
    StormTick tick=tickInput[0];
    if(index<tick.population) {
        StormStepMember member=members[index];
        bool alive=member.identity==tick.identity&&member.state==StormAlive;
        float3 motion=alive?member.velocity.xyz*.05f:0;
        storeInstance(index,alive?member.position.xyz+motion:0,.34f+abs(motion),alive?1u:0u,unitBlas);
    } else if(index==tick.population&&terrainBoxes) {

        storeInstance(index,0,1,2u,terrainBlas);
    }
}

static const float3 faceNormal[6] = {
    float3(0,0,-1),float3(0,0,1),float3(-1,0,0),
    float3(1,0,0),float3(0,-1,0),float3(0,1,0)
};
static const float circleCos[3]={1.f,-.5f,-.5f};
static const float circleSin[3]={0.f,.866025404f,-.866025404f};

bool editedProbe(float3 start,float3 end){
    if(!terrainEdited)return false;
    int3 lo=voxelSection(voxelBlock(min(start,end))),hi=voxelSection(voxelBlock(max(start,end)));
    for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++)
        if(stormEditPage(int3(x,y,z))>=0)return true;
    return false;
}
bool editedProbeHit(RayDesc ray,inout float distance,inout float3 normal){
    float3 start=ray.Origin+ray.Direction*.0001f;
    int3 cell=voxelBlock(start),step=int3(sign(ray.Direction));
    float3 stride=1.f/max(abs(ray.Direction),.000001f);
    float3 edge=(float3(cell)+float3(step.x>0,step.y>0,step.z>0)-start)*float3(step)*stride;
    for(uint axis=0;axis<3;axis++)if(step[axis]==0)edge[axis]=1e9f;
    StormCollision terrain=(StormCollision)0;
    for(uint i=0;i<16;i++){
        uint axis=edge.x<=edge.y&&edge.x<=edge.z?0:edge.y<=edge.z?1:2;
        float at=edge[axis]+.0001f;
        if(at>distance)break;
        cell[axis]+=step[axis];edge[axis]+=stride[axis];
        if(terrain.solid(cell,terrain.lookup(voxelSection(cell)))){
            distance=at;normal=0;normal[axis]=-float(step[axis]);return true;
        }
    }
    return false;
}

[numthreads(128,1,1)]
void queryMotion(uint index:SV_DispatchThreadID) {
    StormTick tick=tickInput[0];
    if(index>=tick.population)return;
    StormStepMember member=members[index];
    float4 steering=member.spatialSteering;
    float speed=length(steering.xyz);
    if(member.identity!=tick.identity||member.state!=StormAlive||member.birthSequence==tick.sequence||steering.w<=0||speed<.01f) {
        hints[index]=0;
        return;
    }
    float3 forward=steering.xyz/speed;
    float3 axis=abs(forward.y)<.9f?float3(0,1,0):float3(1,0,0);
    float3 right=normalize(cross(forward,axis)),up=cross(right,forward);
    float reach=max(.05f,min(speed,steering.w)*.1f+.34f),clearance=reach;
    float3 hint=0;
    for(uint probe=0;probe<simulationProbes;++probe) {
        uint sourceTick=tick.tick==0?0u:uint(tick.tick-1);
        uint rayId=CMI_STORM_RAY(simulationProbes,probe,sourceTick,index);
        uint side=max(1u,rayId)-1u;
        RayDesc ray;
        ray.Origin=member.position.xyz;
        ray.Direction=rayId==0?forward:forward*.906307787f+(right*circleCos[side]+up*circleSin[side])*.422618262f;
        ray.TMin=0.f;
        ray.TMax=reach;
        RayQuery<RAY_FLAG_FORCE_OPAQUE|RAY_FLAG_CULL_BACK_FACING_TRIANGLES|RAY_FLAG_SKIP_PROCEDURAL_PRIMITIVES> query;
        bool edited=editedProbe(ray.Origin,ray.Origin+ray.Direction*reach);
        query.TraceRayInline(scene,RAY_FLAG_NONE,edited?1u:3u,ray);
        while(query.Proceed()) {}
        bool hit=query.CommittedStatus()==COMMITTED_TRIANGLE_HIT;
        float distance=hit?query.CommittedRayT():reach;
        float3 normal=hit?faceNormal[query.CommittedPrimitiveIndex()%12u/2u]:0;
        if(edited&&editedProbeHit(ray,distance,normal))hit=true;
        if(movingActive!=0u){
            CmiMovingResult moving=cmiMovingQuery(ray.Origin,ray.Origin+ray.Direction*distance,vec3(0.f),1.f,1.f,false);
            if(moving.hit){hit=true;distance*=moving.time;normal=moving.normal;}
        }
        if(hit) {
            hint+=normal*(max(0.f,1.f-distance/reach)/simulationProbes);
            clearance=min(clearance,distance);
        }
    }
    hints[index]=float4(hint,clearance);
}
