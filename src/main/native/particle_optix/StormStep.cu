#include <cuda_runtime.h>
#include "StormStep.h"
#define CMI_SAMPLE_FN __device__ inline
#define CMI_SAMPLE_COUNTS const unsigned* counts
#include "storm_probe.glsl"
#include "Spatial.h"
#include "StormTerrain.h"

namespace {
using uint=unsigned int;
#include "StormSampling.h"
#include "StormVector.cuh"
__device__ float length(vec3 v) { return sqrtf(v.x*v.x+v.y*v.y+v.z*v.z); }
__device__ float fract(float v) { return v-floorf(v); }
__device__ float sign(float v) { return float(v>0.f)-float(v<0.f); }
__device__ float max(float a,float b) { return fmaxf(a,b); }
__device__ float dot(vec3 a,vec3 b) { return a.x*b.x+a.y*b.y+a.z*b.z; }
__device__ vec3 cross(vec3 a,vec3 b) {
    return vec3(a.y*b.z-a.z*b.y,a.z*b.x-a.x*b.z,a.x*b.y-a.y*b.x);
}
#define CMI_MOVING_FN __device__
#define CMI_MOVING_NARROW __device__ __noinline__
#define CMI_MOVING_PARAMETER const uint* data,
#define CMI_MOVING_ARGUMENT data,
#define CMI_MOVING_OUT(T) T&
#define CMI_MOVING_Q float4
#define CMI_MOVING_QUAT(x,y,z,w) make_float4(x,y,z,w)
#define CMI_MOVING_FLOAT(v) __uint_as_float(v)
#define CMI_MOVING_ON (data!=nullptr)
#define CMI_MOVING_WORD(at) data[at]
#define min fminf
#define max fmaxf
#define abs fabsf
#define sqrt sqrtf
#define sin sinf
#include "storm_moving_collision.glsl"
#undef min
#undef max
#undef abs
#undef sqrt
#undef sin
#undef CMI_MOVING_FN
#undef CMI_MOVING_PARAMETER
#undef CMI_MOVING_ARGUMENT
#undef CMI_MOVING_OUT
#undef CMI_MOVING_Q
#undef CMI_MOVING_QUAT
#undef CMI_MOVING_FLOAT
#undef CMI_MOVING_ON
#undef CMI_MOVING_WORD
#include "StormCollision.cuh"

// Explicit float overloads keep both implementations in FP32. The build
// also disables FMA contraction to retain the member-seed hash sequence.
#define floor floorf
#define cos cosf
#define sin sinf
#define sqrt sqrtf
#define log logf
#define CMI_STORM_FN __device__
#define CMI_STORM_OUT(T) T&
#define precise
#include "storm_home.glsl"
#include "helix_spear.glsl"
#undef precise
#undef CMI_STORM_FN
#undef CMI_STORM_OUT
#undef log
#undef sqrt
#undef sin
#undef cos
#undef floor
#define CMI_NAV_FUNCTION __device__
#define CMI_NAV_PARAMETER uint* scheduler,
#define CMI_NAV_ARGUMENT scheduler,
#define CMI_NAV_READ(at) scheduler[at]
#define CMI_NAV_WRITE(at,value) scheduler[at]=value
#define CMI_NAV_LSB(mask) uint(__ffs(mask)-1)
#include "StormNavigationQueue.h"
#undef CMI_NAV_FUNCTION
#undef CMI_NAV_PARAMETER
#undef CMI_NAV_ARGUMENT
#undef CMI_NAV_READ
#undef CMI_NAV_WRITE
#undef CMI_NAV_LSB
__device__ bool requestStormSearch(uint* scheduler,uint kind,uint member) {
    uint word=kind*CMI_NAV_WORDS+(member>>5u), flag=1u<<(member&31u);
    if((scheduler[CMI_NAV_GRANTS+word]&flag)!=0u)return true;
    if((atomicOr(scheduler+CMI_NAV_REQUESTS+word,flag)&flag)==0u)atomicAdd(scheduler+CMI_NAV_KINDS+kind,1u);
    return false;
}
__device__ void cancelStormSearch(uint* scheduler,uint kind,uint member) {
    uint word=CMI_NAV_REQUESTS+kind*CMI_NAV_WORDS+(member>>5u), flag=1u<<(member&31u);
    if((scheduler[word]&flag)!=0u&&(atomicAnd(scheduler+word,~flag)&flag)!=0u)
        atomicSub(scheduler+CMI_NAV_KINDS+kind,1u);
}
#include "StormNavigation.cuh"
#include "StormDome.cuh"
#include "StormHelix.cuh"
#define CMI_PARTITION_FN __device__
#define CMI_PARTITION_PARAMETERS , const StormControl* partitions
#define CMI_PARTITION_LOW(i) vec3(partitions[i].a)
#define CMI_PARTITION_HIGH(i) vec3(partitions[i].b)
#include "storm_partition.glsl"
#undef CMI_PARTITION_HIGH
#undef CMI_PARTITION_LOW
#undef CMI_PARTITION_PARAMETERS
#undef CMI_PARTITION_FN

__device__ bool resolvePartitionMotion(vec3 before,float scale,vec3& position,vec3& velocity,
        int count,const StormControl* rows) {
    if(count==0)return false;
    vec3 clipped=cmiPartitionMove(before,position,scale,count,rows);
    vec3 difference=clipped-position;
    if(fabsf(difference.x)+fabsf(difference.y)+fabsf(difference.z)<.0001f)return false;
    position=clipped;
    if(fabsf(difference.x)>.0001f)velocity.x=0.f;
    if(fabsf(difference.y)>.0001f)velocity.y=0.f;
    if(fabsf(difference.z)>.0001f)velocity.z=0.f;
    return true;
}

#include "StormContact.cuh"
#include "StormColumn.cuh"
#define vec4 float4
#define CMI_GEODE_FN __device__
#define CMI_GEODE_OUT(T) T&
#define cos cosf
#define sin sinf
#define min fminf
#include "storm_seat_target.glsl"
#define CMI_GRID_PARAM const uint32_t* gridWords,
#define CMI_GRID_ARG gridWords,
#define CMI_GRID_READ(i) (gridWords?gridWords[i]:0u)
#include "storm_shaft_navigation.glsl"
#undef CMI_GRID_READ
#undef CMI_GRID_ARG
#undef CMI_GRID_PARAM
#undef min
#undef sin
#undef cos
#undef CMI_GEODE_OUT
#undef CMI_GEODE_FN
#undef vec4

__device__ vec3 center(StormTick tick) { return vec3(tick.centerX,tick.centerY,tick.centerZ); }
__device__ void home(StormTick tick,float seed,vec3& position,vec3& velocity) {
    cmiTyphoonHome(seed,tick.radius,tick.omega,tick.rotation,tick.conveyor,tick.conveyorRate,
        tick.speed,center(tick),position,velocity);
}
__device__ constexpr float dt=.05f;
__device__ void featherImpact(StormFeatherCell* cells,vec3 point,float incomingY){
    if(!cells)return;
    int x=__float2int_rd(point.x*.5f),y=__float2int_rd(point.y*.5f),z=__float2int_rd(point.z*.5f);
    unsigned hash=unsigned(x)*0x8da6b343u^unsigned(y)*0xd8163841u^unsigned(z)*0xcb1ab31fu;
    hash^=hash>>16u;
    float strength=clamp(.5f-incomingY*.25f,0.f,3.5f);
    for(unsigned probe=0;probe<8;probe++){
        auto& cell=cells[(hash+probe)&(featherImpactLimit-1)];
        int state=atomicCAS(&cell.state,0,1);
        if(state==1)return;
        if(state==2){
            if(cell.x!=x||cell.y!=y||cell.z!=z)continue;
            if(atomicCAS(&cell.state,2,1)!=2)return;
        }
        if(state==0||strength>cell.impact.w){
            cell.x=x;cell.y=y;cell.z=z;cell.impact=point.row(strength);
        }
        __threadfence();atomicExch(&cell.state,2);
        return;
    }
}
__device__ unsigned liveSweep(StormCollision& collision,StormFeatherCell* cells,vec3& position,vec3& velocity){
    float incomingY=velocity.y;
    unsigned flags=collision.sweep(position,velocity,dt);
    if(collision.hitDown)featherImpact(cells,collision.impactPoint,incomingY);
    return flags;
}

__device__ vec3 stormSpellMotion(vec3 velocity, float4 traits) {
    if(traits.w>.125f)velocity.y+=(traits.w-velocity.y)*.2f;
    if(velocity.y<0.f&&(traits.w==.125f||traits.y<1.f))
        velocity.y*=fmaxf(.8f,traits.w==.125f?.15f:traits.y);
    return velocity;
}
__device__ vec3 repelPlayers(vec3 position,const float4* players,unsigned count){
    constexpr float radius=3.f,weight=14.f;
    vec3 result(0.f);
    for(unsigned i=0;i<count;i++){
        auto delta=position-vec3(players[i]);
        float distanceSquared=dot(delta,delta);
        if(distanceSquared>1e-6f&&distanceSquared<radius*radius){
            float distance=sqrtf(distanceSquared);
            result=result+delta*(weight*(radius-distance)/(radius*distance));
        }
    }
    return result;
}
__device__ bool nearPlayer(vec3 position,const float4* players,unsigned count,bool feet){
    float radiusSquared=feet?36.f:16.f;
    for(unsigned i=0;i<count;i++){
        float4 player=players[i];
        vec3 delta=position-vec3(player.x,feet?player.w:player.y,player.z);
        if(dot(delta,delta)<=radiusSquared)return true;
    }
    return false;
}
constexpr unsigned outerArrived=1u, outerPublished=2u;
__device__ void publishOuterArrival(StormOuterBatch& batch,StormStepMember& member,unsigned index){
    unsigned row=atomicAdd(&batch.count,1u);
    if(row>=CMI_RESOURCE_STORM_OUTER_BATCH_LIMIT)return;
    batch.rows[row]={index,member.outerCycle};
    member.outerState|=outerPublished;
}
__device__ vec3 correctedVelocity(StormStepMember& member,StormTick tick,vec3 position,vec3 velocity,float cap,bool column) {
    auto correction=member.correctionVelocityStrength;
    float age=columnLocalClock(tick.seconds,member.correctionPositionTime.w);
    bool hit=correction.w>2.5f;
    if(correction.w<=.5f||age<0.f||age>(hit?.25f:.8f)||(column&&!hit))return velocity;
    vec3 reference=vec3(correction);
    // Keep hit impulses independent of visual history. A stale target must lose influence.
    float trust=hit?1.f:correction.w*clamp((.8f-age)/.6f,0.f,1.f);
    if(!hit){
        if((member.terrainState&StormEmbedded)!=0u)return velocity;
        if((member.terrainState&StormTerrainClipped)!=0u)trust*=.2f;
        else if((member.terrainState&StormCoverageUnknown)!=0u)trust*=.5f;
    }
    vec3 error=vec3(member.correctionPositionTime)+reference*fminf(age,.4f)-position;
    float distanceError=length(error);
    float gain=hit?24.f:12.f*clamp((distanceError-.05f)/.7f,0.f,1.f);
    if(!hit)gain*=fminf(1.f,2.f/fmaxf(distanceError,.001f));
    velocity=velocity+error*(trust*fminf(gain*dt,.5f));
    velocity=velocity+(reference-velocity)*(trust*fminf(2.5f*dt,.35f));
    float speed=length(velocity);
    return speed>cap?velocity*(cap/speed):velocity;
}

__device__ bool stepColumn(StormDomeView view,StormTick tick,StormStepMember& member,
        StormDomeMember& assignment,StormRoute& route,StormCollision& terrain,vec3 target,vec3 homeVelocity,
        const StormControl* partitionRows,bool& partitionSwept) {
    auto& column=view.columns[assignment.slot];
    if(column.identity!=tick.identity||column.id!=assignment.id||!column.state
        ||assignment.phase==DomeReleasePending)return false;
    unsigned rank=assignment.rank;
    unsigned row=assignment.slot*columnMembers+rank;
    auto& state=view.columnStates[row];
    auto& batch=view.batch->columns[assignment.slot];
    float now=domeElapsed(tick,column.start);
    auto position=vec3(member.position),velocity=vec3(member.velocity);
    if(column.restoreToken&&(state.identity!=tick.identity||state.id!=column.id||state.restoreToken!=column.restoreToken)){
        const auto& snapshot=view.columnRestores[row];
        if(snapshot.identity!=tick.identity||snapshot.id!=column.id||snapshot.token!=column.restoreToken
            ||snapshot.parts!=(1u<<CMI_RESOURCE_STORM_COLUMN_RESTORE_PARTS)-1u){
            member.previous=member.position;
            member.velocity=vec3(0.f).row(0.f);
            member.terrainState=StormDiscontinuity;
            return true;
        }
        restoreColumn(state,column,rank,snapshot,position,velocity);
    }
    if(state.identity==tick.identity&&state.id==column.id&&state.replaying){
        for(int i=0;i<4&&state.replayCursor<now-.0001f;i++){
            float step=fminf(dt,now-state.replayCursor);
            auto motion=advanceColumn(state,column,rank,terrain,position,velocity,target,homeVelocity,state.replayCursor+step,step);
            velocity=motion.engaged?motion.velocity:
                velocity+((target-position)*24.f+(homeVelocity-velocity)*6.f)*step;
            float speed=length(velocity);
            if(speed>motion.speedCap)velocity=velocity*(motion.speedCap/speed);
            terrain.sweep(position,velocity,step);
            state.replayCursor+=step;
        }
        state.replaying=state.replayCursor<now-.0001f;
        if(!state.replaying)atomicOr(&batch.installed[rank/32],1u<<(rank&31));
        member.previous=member.position=position.row(0.f);
        member.velocity=velocity.row(0.f);
        member.terrainState=StormDiscontinuity;
        return true;
    }
    auto move=advanceColumn(state,column,rank,terrain,position,velocity,target,homeVelocity,now,dt);
    if(!move.engaged)return false;
    velocity=move.velocity;
    float speed=length(velocity);
    if(speed>move.speedCap)velocity=velocity*(move.speedCap/speed);
    velocity=correctedVelocity(member,tick,position,velocity,move.speedCap,true);
    auto before=position;
    float impactY=move.bloomStarted?fminf(member.velocity.y,velocity.y):velocity.y;
    unsigned flags=terrain.sweep(position,velocity,dt);
    if(move.bloomStarted)featherImpact(view.featherCells,move.bloomPoint,impactY);
    else if(terrain.hitDown)featherImpact(view.featherCells,terrain.impactPoint,impactY);
    if((flags&StormCoverageUnknown)!=0u&&state.phase==columnBloom){
        state.phase=columnExit;
        state.release=now;
        move.marker=5.f;
    }
    if(move.exited&&(flags&StormCoverageUnknown)==0u)velocity=move.exitVelocity;
    if(resolvePartitionMotion(before,terrain.bodyScale,position,velocity,int(tick.partitionCount),partitionRows))
        flags|=StormTerrainClipped;
    partitionSwept=true;
    columnContact(batch,column,state,tick,before,position,now,dt,flags,partitionRows);
    if((move.bloomStarted||state.phase==columnBloom)&&__float_as_uint(tick.targetAfter.w)!=0u
        &&length(position-vec3(tick.targetAfter))<32.f&&atomicCAS(&column.soundPlayed,0u,1u)==0u)
        batch.sound=position.row(1.f);
    if(move.exited||now>=column.end){
        atomicOr(&batch.completed[rank/32],1u<<(rank&31));
        assignment.phase=DomeReturn;assignment.progressSeconds=0.f;
        route={};
    }
    member.previous=before.row(0.f);member.position=position.row(0.f);member.velocity=velocity.row(move.marker);
    member.terrainState=flags;
    return true;
}
}

extern "C" __global__ void compactStormFeatherImpacts(const StormFeatherCell* cells,StormFeatherReceipt* receipt) {
    unsigned index=blockIdx.x*blockDim.x+threadIdx.x;
    if(index<featherImpactLimit&&cells[index].state==2)receipt->rows[atomicAdd(&receipt->count,1u)]=cells[index].impact;
}

__device__ void applyStormControlRow(StormStepMember* members,StormTick tick,StormControl command,StormDomeView dome,unsigned rank) {
    if(command.op==CMI_RESOURCE_STORM_CONTROL_PARTITION)return;
    unsigned index=command.member+rank;
    unsigned id=unsigned(command.scope),slot=unsigned(command.scope>>32);
    if(command.op>=CMI_RESOURCE_STORM_CONTROL_FORMATION_STATE&&command.op<=CMI_RESOURCE_STORM_CONTROL_FORMATION_SEAT){
        auto& body=dome.formations[slot];
        bool same=body.identity==tick.identity&&body.id==id;
        if(command.op==CMI_RESOURCE_STORM_CONTROL_FORMATION_STATE){
            if(!command.flags){if(same)body.phase=0;return;}
            body.identity=tick.identity;body.id=id;body.phase=command.flags;
            body.centerRadius=command.a;body.entranceHeight=command.b;
        }else if(same&&body.phase){
            if(command.op==CMI_RESOURCE_STORM_CONTROL_FORMATION_POSE){
                body.anchor=command.a;body.rotation=command.b;
            }else if(command.op==CMI_RESOURCE_STORM_CONTROL_FORMATION_MOTION){
                body.velocity=command.a;
                body.angularVelocity=command.b;
            }else{
                StormDomeMember seat=dome.assignments[index];
                bool current=seat.identity==tick.identity&&seat.kind==RegionalFormation&&seat.id==id&&seat.slot==slot;
                if(command.flags==CMI_RESOURCE_STORM_FORMATION_RELEASE){
                    if(!current)return;
                    seat.kind=RegionalReturn;seat.phase=DomeReturn;seat.progressSeconds=0.f;
                    cancelStormSearch(dome.pathSearches,CMI_NAV_GEODE,index);
                    dome.routes[index]={};
                }else if(command.flags>=128u){
                    if(!current)return;
                    // Regional geode assignments reuse the Helix-only triplets for packed route knots.
                    if(command.flags==128u){seat.joinVelocity=command.a;seat.helixLocal=command.b;}
                    else seat.helixBlocked=command.a;
                    seat.entered=command.flags==129u||seat.streak<=8u;
                }else{
                    bool preserve=current&&seat.phase!=DomeHome&&seat.joinTime==command.b.x&&seat.joinOffset.w==command.a.w;
                    if(!preserve){
                        seat={};
                        seat.identity=tick.identity;seat.id=id;seat.slot=slot;
                        members[index].shaftReturn={};seat.kind=RegionalFormation;seat.phase=DomeGather;
                        seat.joinTime=command.b.x;seat.streak=uint(command.b.y);
                        seat.entered=seat.streak==0u;seat.inside=(command.flags&64u)!=0u;
                        members[index].terrainState&=~(StormFormationAttached|StormFormationReleased);
                        cancelStormSearch(dome.pathSearches,CMI_NAV_GEODE,index);
                        dome.routes[index]={};
                    }
                    seat.joinOffset=command.a;
                    seat.rank=command.flags&7u;
                    seat.pauseSeen=float((command.flags>>4u)&3u);
                }
                dome.assignments[index]=seat;
            }
        }
        return;
    }
    if(command.op>=CMI_RESOURCE_STORM_CONTROL_RING_STATE&&command.op<=CMI_RESOURCE_STORM_CONTROL_RING_ASSIGN){
        auto& ring=dome.columns[columnSlots+slot];
        bool same=ring.identity==tick.identity&&ring.id==id;
        if(command.op==CMI_RESOURCE_STORM_CONTROL_RING_STATE){
            if(!command.flags){if(same)ring.state=0;return;}
            ring.identity=tick.identity;ring.id=id;ring.state=command.flags;
            ring.landingTop=command.a;ring.ringAxisStart=command.b;
        }else if(same&&ring.state){
            if(command.op==CMI_RESOURCE_STORM_CONTROL_RING_BASIS){
                ring.ringRight=command.a;ring.ringVelocity=command.b;
            }else{
                auto& member=dome.assignments[index];
                member={};member.identity=tick.identity;member.id=id;member.slot=slot;
                members[index].shaftReturn={};member.rank=command.flags;member.kind=RegionalRing;member.phase=DomeGather;
                dome.routes[index]={};
            }
        }
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_STATE){
        auto& column=dome.columns[slot];
        bool same=column.identity==tick.identity&&column.id==id;
        unsigned state=command.flags&3u;
        if(!state){if(same)column.state=0;return;}
        if(!same){
            if((command.flags&CMI_RESOURCE_STORM_DOME_CONTROL_CREATE)==0u)return;
            column={};column.identity=tick.identity;column.id=id;
        }else if(!column.state)return;
        column.state=state;
        column.seed=command.member;
        column.landingTop=command.a;
        column.start=command.b.x;column.assemble=command.b.y;column.touch=command.b.z;column.end=command.b.w;
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_RESTORE||command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_RESTORE_ROW){
        auto& column=dome.columns[slot];
        if(column.identity!=tick.identity||column.id!=id)return;
        if(command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_RESTORE){
            if(rank==0u&&column.state!=0u){
                column.restoreToken=command.member;
                column.restoreElapsed=command.a.x;
                column.state=1u;
            }
            auto& restore=dome.columnRestores[slot*columnMembers+rank];
            restore.identity=tick.identity;restore.id=id;restore.token=command.member;restore.parts=0u;
        }else if(column.state!=0u){
            unsigned record=command.member/CMI_RESOURCE_STORM_COLUMN_RESTORE_PARTS;
            unsigned part=command.member%CMI_RESOURCE_STORM_COLUMN_RESTORE_PARTS;
            auto& restore=dome.columnRestores[slot*columnMembers+record];
            if(restore.identity!=tick.identity||restore.id!=id||restore.token!=column.restoreToken)return;
            restore.rows[part*2u]=command.a;restore.rows[part*2u+1u]=command.b;
            atomicOr(&restore.parts,1u<<part);
        }
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_DOME_STATE||command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_STATE){
        auto& attack=dome.attacks[slot];
        bool helix=command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_STATE;
        unsigned kind=helix?RegionalHelix:RegionalDome;
        unsigned phase=command.flags&3u;
        bool same=attack.identity==tick.identity&&attack.id==id&&attack.kind==kind;
        if(phase==0){
            if(same)attack.state=0;
            return;
        }
        if(!same){
            if((command.flags&CMI_RESOURCE_STORM_DOME_CONTROL_CREATE)==0)return;
            attack={};attack.identity=tick.identity;attack.id=id;attack.kind=kind;
            if(helix)dome.helixes[slot]={};
            for(auto& pause:attack.paused)pause=__uint_as_float(0x7f800000u);
        }else if(attack.state==0||phase<attack.state)return;
        unsigned previousState=attack.state;
        attack.state=phase;
        if(helix){
            auto& data=dome.helixes[slot];
            attack.start=command.a.x;
            attack.lockedAt=command.a.y;
            attack.end=command.a.z;
            data.freeze=command.a.w;
            data.speed=command.b.x;
            data.cap=command.b.y;
            data.targetArc=command.b.z;
            data.terrainReady=command.b.w>.5f;
            data.count=command.member;
            if(phase==2u)data.recovery[0]={};
            return;
        }
        attack.centerYaw=command.a;
        attack.start=command.b.x;
        if(previousState!=2u||attack.state!=2u)
            attack.lockedAt=previousState==1u&&attack.state==2u?domeElapsed(tick,attack.start):command.b.y;
        attack.end=command.b.z;
        attack.radius=command.b.w;
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_FRAME||command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_RECOVERY){
        const auto& attack=dome.attacks[slot];
        if(attack.identity!=tick.identity||attack.id!=id||attack.kind!=RegionalHelix||!attack.state)return;
        auto& data=dome.helixes[slot];
        if(command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_FRAME){
            unsigned frame=command.member/4u,row=(command.member%4u)*2u;
            if(frame>=data.count)return;
            data.frames[frame][row]=command.a;
            data.frames[frame][row+1u]=command.b;
        }else if(attack.state!=2u){
            data.recovery[command.member]=command.a;
            if(command.member+1<CMI_RESOURCE_STORM_HELIX_RECOVERY_ROWS)data.recovery[command.member+1]=command.b;
        }
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_DOME_PAUSE){
        auto& attack=dome.attacks[slot];
        if(attack.identity==tick.identity&&attack.id==id&&attack.kind==RegionalDome)
            attack.paused[command.flags]=fminf(attack.paused[command.flags],command.a.x);
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_DOME_ASSIGN||command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_ASSIGN){
        const auto& attack=dome.attacks[slot];
        bool helix=command.op==CMI_RESOURCE_STORM_CONTROL_HELIX_ASSIGN;
        if(attack.identity!=tick.identity||attack.id!=id||!attack.state
            ||attack.kind!=(helix?RegionalHelix:RegionalDome))return;
        auto& assignment=dome.assignments[index];
        if(assignment.identity==tick.identity&&assignment.id==id&&assignment.slot==slot&&assignment.rank==command.flags)return;
        assignment={};
        assignment.identity=tick.identity;assignment.id=id;assignment.slot=slot;assignment.rank=command.flags;
        members[index].shaftReturn={};assignment.kind=attack.kind;
        assignment.phase=DomeGather;
        if(helix)assignment.helixLocal=command.a;
        assignment.pauseSeen=__uint_as_float(0x7f800000u);
        dome.routes[index]={};
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_ASSIGN){
        auto& column=dome.columns[slot];
        if(column.identity!=tick.identity||column.id!=id||!column.state)return;
        column.roster[command.flags]=index+1u;
        auto& assignment=dome.assignments[index];
        if(assignment.identity==tick.identity&&assignment.kind==RegionalColumn&&assignment.id==id
            &&assignment.slot==slot&&assignment.rank==command.flags)return;
        assignment={};assignment.identity=tick.identity;members[index].shaftReturn={};assignment.kind=RegionalColumn;
        assignment.id=id;assignment.slot=slot;assignment.rank=command.flags;assignment.phase=DomeGather;
        dome.routes[index]={};
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_DOME_RELEASE||command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_RELEASE){
        auto& assignment=dome.assignments[index];
        bool column=command.op==CMI_RESOURCE_STORM_CONTROL_COLUMN_RELEASE;
        if(assignment.identity==tick.identity&&assignment.id==id&&assignment.slot==slot
            &&column==(assignment.kind==RegionalColumn)
            &&assignment.phase!=DomeReturn&&assignment.phase!=DomeHome){
            assignment.phase=DomeReleasePending;
        }
        return;
    }
    StormStepMember& member=members[index];
    if(command.op==CMI_RESOURCE_STORM_CONTROL_MEMBER_TRAITS){
        if(member.identity!=tick.identity){member={};member.identity=tick.identity;}
        member.spellTraits=command.a;
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_INTERACTION_MOTION){
        if(member.identity!=tick.identity){member={};member.identity=tick.identity;}
        if(command.flags==2u){
            member.state=StormDead;
            if(dome.assignments){dome.assignments[index]={};dome.routes[index]={};}
            return;
        }
        if(command.flags==5u){
            auto traits=member.spellTraits;
            member={};
            member.identity=tick.identity;
            member.state=StormAlive;
            member.birthSequence=tick.sequence;
            member.seed=cmiStormMemberSeed(float(tick.seed),index);
            member.hp=20.f;
            member.spellTraits=traits;
        }
        if(member.state==StormCorpse||member.state==StormDead)return;
        if(command.flags==1u||command.flags==5u){
            member.previous=member.position=command.a;
            member.terrainState|=StormInteractionTeleport;
            member.recoveryTick=0;
        }
        vec3 velocity=command.flags==3u?vec3(member.velocity)+vec3(command.b):vec3(command.b);
        float speed=length(velocity);
        if(speed>32.f)velocity=velocity*(32.f/speed);
        member.velocity=make_float4(velocity.x,velocity.y,velocity.z,0.f);
        member.terrainState|=StormInteractionMotion;
        member.shaftReturn={};
        member.correctionVelocityStrength={};
        if(dome.pathSearches)cancelStormSearch(dome.pathSearches,CMI_NAV_OUTER,index);
        member.outerState=outerArrived|outerPublished;
        if(dome.assignments){dome.assignments[index]={};dome.routes[index]={};}
        return;
    }
    if(command.op==CMI_RESOURCE_STORM_CONTROL_SPAWN) {
        // A previously confirmed death can precede the local spawn budget.
        if(member.identity==tick.identity&&member.state!=StormAbsent)return;
        StormStepMember born{};
        born.identity=tick.identity;born.birthSequence=tick.sequence;born.state=StormAlive;
        born.seed=cmiStormMemberSeed(float(tick.seed),index);born.hp=20.f;
        if(member.identity==tick.identity){
            born.correctionPositionTime=member.correctionPositionTime;
            born.correctionVelocityStrength=member.correctionVelocityStrength;
            born.outerTarget=member.outerTarget;
            born.outerCycle=member.outerCycle;
            born.outerState=member.outerState;
            born.spellTraits=member.spellTraits;
        }
        vec3 point(0.f),motion(0.f),position(0.f),velocity(0.f);
        home(tick,born.seed,point,motion);
        cmiStormBirth(index,(command.flags&1u)!=0,tick.radius,tick.speed,center(tick),
            point,motion,position,velocity);
        born.previous=born.position=position.row(0.f);born.velocity=velocity.row(0.f);
        born.spatialSteering=velocity.row(tick.speed);
        if(member.identity==tick.identity&&(member.terrainState&StormInteractionMotion)){
            if(member.terrainState&StormInteractionTeleport)born.previous=born.position=member.position;
            born.velocity=member.velocity;
            born.terrainState=member.terrainState;
        }
        member=born;
    } else if(command.op==CMI_RESOURCE_STORM_CONTROL_DAMAGE) {
        bool died=(command.flags&1u)!=0;
        if(member.identity!=tick.identity||member.state==StormAbsent) {
            if(died){StormStepMember dead{};dead.identity=tick.identity;dead.state=StormDead;member=dead;}
            return;
        }
        if(member.state!=StormAlive)return;
        // The server's death flag controls lifecycle, including when its
        // damage history differs from the local HP history.
        member.hp=died?0.f:fmaxf(.0001f,member.hp-command.a.x);
        member.hurt=1.f;member.damageLight=command.a.w;
        member.velocity.x=member.velocity.x*.5f-command.a.y;
        member.velocity.z=member.velocity.z*.5f-command.a.z;
        if(died)member.state=StormCorpse;
    } else if(command.op==CMI_RESOURCE_STORM_CONTROL_CORRECTION) {
        if(member.identity!=tick.identity){
            member={};
            member.identity=tick.identity;
        }
        if(member.state==StormDead)return;
        member.correctionPositionTime=command.a;member.correctionVelocityStrength=command.b;
    } else if(command.op==CMI_RESOURCE_STORM_CONTROL_OUTER_START){
        if(member.identity!=tick.identity){member={};member.identity=tick.identity;}
        if(member.state==StormCorpse||member.state==StormDead||command.flags<=member.outerCycle)return;
        if(dome.pathSearches)cancelStormSearch(dome.pathSearches,CMI_NAV_RETURN,index);
        if(dome.pathSearches)cancelStormSearch(dome.pathSearches,CMI_NAV_OUTER,index);
        member.outerTarget=command.a;member.outerCycle=command.flags;member.outerState=0;
        members[index].shaftReturn.w=-1.f;
        if(dome.assignments){dome.assignments[index]={};dome.routes[index]={};}
    } else if(command.op==CMI_RESOURCE_STORM_CONTROL_OUTER_RELEASE&&member.identity==tick.identity
        &&member.outerCycle==command.flags){
        member.outerState=outerArrived|outerPublished;
        members[index].shaftReturn={};
    }
}

extern "C" __global__ void applyStormControl(StormStepMember* members,StormTick tick,StormControl command,StormDomeView dome) {
    unsigned rank=blockIdx.x*blockDim.x+threadIdx.x;
    if(rank<command.span)applyStormControlRow(members,tick,command,dome,rank);
}

extern "C" __global__ void applyStormControlBatch(StormStepMember* members,StormTick tick,const StormControl* controls,
        unsigned first,unsigned count,StormDomeView dome) {
    unsigned rank=blockIdx.x*blockDim.x+threadIdx.x;
    if(rank<count)applyStormControlRow(members,tick,controls[first+rank],dome,0);
}

extern "C" __global__ void prepareStormDome(StormDomeView view,StormTick tick) {
    unsigned slot=blockIdx.x,lane=threadIdx.x;
    if(tick.queryBudget && slot==0 && lane<CMI_RESOURCE_STORM_INTERACTION_SLOTS)
        view.batch->queryCounts[lane]=0;
    if(tick.positionSnapshot && slot==0 && lane<CMI_POS_COUNTERS)
        reinterpret_cast<unsigned*>(view.batch+1)[lane]=0;
    if(slot==0&&lane==0){
        view.batch->outer.count=0;
        if(tick.positionSnapshot)view.batch->positions.count=0;
    }
    if(!view.attacks)return;
    if(view.formations&&(tick.active&CMI_RESOURCE_STORM_FORMATION_WORK)){
        if(slot==0&&lane<CMI_RESOURCE_STORM_FORMATION_SLOTS){
            const auto& body=view.formations[lane];
            bool reporting=body.identity==tick.identity&&(body.phase==CMI_RESOURCE_STORM_FORMATION_GATHER
                    ||body.phase==CMI_RESOURCE_STORM_FORMATION_CARRY);
            view.batch->formations[lane][0]=reporting?body.id:0u;
            view.batch->formations[lane][1]=reporting?unsigned(body.velocity.w):0u;
        }
        for(unsigned word=slot*blockDim.x+lane;word<4096u;word+=gridDim.x*blockDim.x)
            view.batch->geodeSeated[word]=0;
    }
    if(slot==0&&lane<columnSlots){
        auto& batch=view.batch->columns[lane];
        batch={};
        if(view.columns){
            const auto& column=view.columns[lane];
            if(column.identity==tick.identity&&column.state!=0u){
                batch.id=column.id;batch.restoreToken=column.restoreToken;
            }
        }
    }
    auto& attack=view.attacks[slot];
    if(lane==0){
        view.batch->attackIds[slot]=attack.identity==tick.identity&&attack.state!=0?attack.id:0;
        view.batch->blocked[slot]=view.batch->unknown[slot]=0;
        view.batch->contacts[slot]={};
        view.batch->helixReferences[slot]={};
        if(view.batch->attackIds[slot]!=0u&&attack.kind==RegionalHelix){
            auto& data=view.helixes[slot];
            float elapsed=domeElapsed(tick,attack.start);
            auto current=helixReference(attack,data,elapsed);
            data.current=current.pack();
            data.previous=helixReference(attack,data,elapsed-dt).pack();
            view.batch->helixReferences[slot]={current.version,current.valid?1u:0u,current.seconds,0u};
        }
    }
    for(unsigned i=lane;i<domeBitmapWords;i+=blockDim.x){
        view.batch->ready[slot][i]=view.batch->completed[slot][i]=0;
    }
    if(lane<domeFlows)view.batch->paused[slot][lane]=attack.paused[lane];
}

extern "C" __global__ void finishStormDome(StormDomeView view) {
    unsigned slot=blockIdx.x,lane=threadIdx.x;
    if(view.attacks[slot].kind!=RegionalDome)return;
    __shared__ unsigned flowChanged[domeFlows];
    if(lane<domeFlows){
        auto& pause=view.attacks[slot].paused[lane];
        float observed=view.batch->paused[slot][lane];
        flowChanged[lane]=observed<pause;
        pause=observed;
    }
    __syncthreads();
    for(unsigned word=lane;word<domeBitmapWords;word+=blockDim.x){
        auto bits=view.batch->ready[slot][word];
        for(unsigned seen=bits;seen;seen&=seen-1){
            unsigned bit=unsigned(__ffs(seen)-1);
            if(flowChanged[view.flows[word*32+bit]])bits&=~(1u<<bit);
        }
        view.batch->ready[slot][word]=bits;
    }
}

extern "C" __global__ void prepareStormSpatial(SpatialParams params){
    unsigned index=blockIdx.x*blockDim.x+threadIdx.x;
    if(index>=params.members)return;
    const auto& member=params.stormMembers[index];
    bool alive=member.identity==params.epoch&&member.state==StormAlive;
    auto position=member.position;
    position.w=.34f;
    params.instances[index]=movingInstance(position,member.velocity,index,alive,params.unit);
    if(!params.stormTerrainHints||!alive||member.spatialSteering.w<=0.f)return;
    vec3 forward(member.spatialSteering);
    float speed=length(forward);
    if(speed<.01f)return;
    forward=forward*(1.f/speed);
    vec3 right=cross(forward,fabsf(forward.y)<.9f?vec3(0,1,0):vec3(1,0,0));
    right=right*(1.f/length(right));
    vec3 up=cross(right,forward);
    constexpr float cs[]{1.f,-.5f,-.5f},sn[]{0.f,.866025404f,-.866025404f};
    float reach=fmaxf(.05f,fminf(speed,member.spatialSteering.w)*.1f+.34f);
    auto origin=make_float3(position.x,position.y,position.z);
    StormCollision terrain{params.stormTerrain};
    for(unsigned k=0;k<params.probes;k++){
        unsigned rayId=CMI_STORM_RAY(params.probes,k,unsigned(params.generation),index);
        unsigned side=rayId?rayId-1u:0u;
        auto ray=rayId?forward*.906307787f+(right*cs[side]+up*sn[side])*.422618262f:forward;
        auto end=vec3(position)+ray*reach;
        auto& result=params.stormTerrainHints[index*params.probes+k];
        result=make_float4(0,0,0,-1);
        bool edited=terrain.editedProbe(origin,make_float3(end.x,end.y,end.z));
        float distance=reach;
        auto normal=make_float3(0,0,0);
        if(edited)terrain.editedProbeHit(origin,make_float3(ray.x,ray.y,ray.z),distance,normal);
        if(terrain.terrain.moving){
            auto moving=cmiMovingQuery(terrain.terrain.moving,vec3(position),vec3(position)+ray*distance,
                    vec3(0.f),1.f,1.f,false);
            if(moving.hit){distance*=moving.time;normal=make_float3(moving.normal.x,moving.normal.y,moving.normal.z);}
        }
        // Negative hit distances keep the static triangles enabled when no voxel edit overrides them.
        if(edited||distance<reach)result=make_float4(normal.x,normal.y,normal.z,edited?distance:-2.f-distance);
    }
}

__device__ bool recoverStormMember(StormCollision& collision,StormStepMember& member,uint* scheduler,
        uint index,uint64_t tick,vec3& position,vec3& velocity,vec3 beforeSweep) {
    const uint64_t waiting=(uint64_t(1)<<63u)|uint64_t(collision.terrain.revision);
    if((member.terrainState&(StormCoverageUnknown|StormEmbedded))!=StormEmbedded){
        cancelStormSearch(scheduler,CMI_NAV_ESCAPE,index);member.recoveryTick=0;
        return false;
    }
    if(member.recoveryTick==waiting||!requestStormSearch(scheduler,CMI_NAV_ESCAPE,index))return false;
    auto corrected=beforeSweep;
    if(!escapeStormBody(collision,position,corrected)){member.recoveryTick=waiting;return false;}
    velocity=corrected;
    member.previous=position.row(0.f);
    member.terrainState=StormDiscontinuity;
    member.recoveryTick=tick;
    return true;
}

extern "C" __global__ void scheduleStormNavigation(uint32_t* scheduler,uint32_t rotation) {
    scheduleStormSearches(scheduler,rotation);
}

// Keep crew steering out of the ordinary vortex kernel's hot instruction path.
__device__ __noinline__ void advanceFormationCrew(unsigned index,const StormTick& tick,const StormTerrain& terrain,
        const StormDomeView& view,const StormFormation& body,StormDomeMember* assignment,StormStepMember& member,
        const StormControl* partitions) {
    vec3 position(member.position),velocity(member.velocity);
    StormCollision collision{terrain};
    collision.bodyScale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    auto offset=cmiGeodeOffset(vec3(assignment->joinOffset),body.rotation), seatCenter=vec3(body.anchor)+offset;
    auto seatPoint=cmiGeodeFeet(seatCenter);
    auto seatVelocity=vec3(body.velocity)+cross(vec3(body.angularVelocity),offset);
    auto& seat=*assignment;
    bool gathering=body.phase==CMI_RESOURCE_STORM_FORMATION_GATHER;
    bool assembly=gathering&&body.angularVelocity.w==CMI_RESOURCE_STORM_FORMATION_ASSEMBLY;
    bool projected=body.angularVelocity.w==CMI_RESOURCE_STORM_FORMATION_PROJECTED;
    bool carryPhase=body.phase==CMI_RESOURCE_STORM_FORMATION_CARRY;
    bool storage=carryPhase&&seat.pauseSeen==0.f;
    bool chase=carryPhase&&!storage;
    bool arrived=false;
    vec3 target=seatPoint,reference=seatVelocity;
    bool entering=false, aligned=true;
    bool wasAttached=(member.terrainState&StormFormationAttached)!=0u;
    bool initial=seat.inside&&seat.pauseSeen==1.f;
    if(gathering&&!assembly&&!wasAttached&&!initial){
        uint next=uint(seat.progressSeconds);
        vec3 mouth(body.entranceHeight.x,body.entranceHeight.y,body.entranceHeight.z);
        if(next==0u){
            bool lip=projected&&seat.streak>=2u;
            vec3 entry=lip?cmiGeodeRoutePoint(__float_as_uint(seat.joinVelocity.x),mouth):seatPoint;
            target=cmiSeatMouthTarget(position,entry,mouth,projected?0.f:body.entranceHeight.w);
            if(cmiGeodeAtWaypoint(position,vec3(entry.x,mouth.y,entry.z)))next=lip?2u:1u;
            else entering=true;
        }
        if(next>0u){
            target=seatPoint;
            if(next<=seat.streak){
                uint knot=next-1u;
                float4 row=knot<4u?seat.joinVelocity:knot<8u?seat.helixLocal:seat.helixBlocked;
                vec3 waypoint=cmiGeodeRoutePoint(__float_as_uint((knot&3u)==0u?row.x:(knot&3u)==1u?row.y:(knot&3u)==2u?row.z:row.w),mouth);
                if(cmiGeodeAtWaypoint(position,waypoint))next++;
                target=waypoint;
                entering=true;
            }
        }
        aligned=next>seat.streak&&!entering;
        seat.progressSeconds=float(next);
    }
    bool attached=wasAttached||initial||(gathering&&aligned
        &&cmiGeodeCanAttach(position,velocity,seatPoint,seatVelocity)
        &&bodyTerrain(collision,seatPoint)==CorridorFree&&pathSegment(collision,position,seatPoint)==CorridorFree);
    member.previous=member.position;
    float carry=0.f,yaw=0.f;
    auto& route=view.routes[index];
    if(!attached){
        bool clearSeat=false;
        if(storage)target=cmiGeodeStandOff(position,seatPoint);
        bool terminal=chase&&dot(position-seatPoint,position-seatPoint)<=1.5625f;
        if(chase&&(terminal||seat.phase!=SeatDockSeat)&&cmiGeodeInReach(position,seatPoint)){
            int direct=pathSegment(collision,position,seatPoint);
            clearSeat=direct==CorridorFree;
            if(clearSeat)seat.phase=SeatDockSeat;
            else if(direct==CorridorBlocked&&seat.phase<SeatDockOutside&&!terminal)seat.phase=SeatDockOutside;
        }
        if(chase&&!terminal&&(seat.phase==SeatDockOutside||seat.phase==SeatDockLevel)){
            vec3 waypoint(0.f,0.f,0.f);
            uint stage=seat.phase==SeatDockOutside?1u:2u;
            if(!cmiSeatDockWaypoint(projected,seat.rank,body.rotation,uint(seat.joinOffset.w),stage,position,seatPoint,vec3(body.centerRadius),body.centerRadius.w,waypoint)){
                ++seat.phase;
                ++stage;
                if(stage<=2u)cmiSeatDockWaypoint(projected,seat.rank,body.rotation,uint(seat.joinOffset.w),stage,position,seatPoint,vec3(body.centerRadius),body.centerRadius.w,waypoint);
            }
            if(stage<=2u){
                target=waypoint;
                reference=vec3(body.velocity)+cross(vec3(body.angularVelocity),waypoint-vec3(body.anchor));
                entering=true;
            }
        }
        float cap;
        vec3 desired(0.f);
        if(terminal&&clearSeat){
            velocity=cmiGeodeIntercept(position,seatPoint,seatVelocity,dt);
        }else{
            if(carryPhase||assembly)desired=cmiSeatPursuit(position,target,reference,entering,cap);
            else desired=cmiGeodeDesired(position,target,reference,entering,cap);
            if(!assembly&&(!storage||!cmiGeodeInReach(position,seatPoint)))
                desired=navigateStorm(collision,route,view.pathSearches,tick.tick,index,position,target,desired,cap,CMI_NAV_GEODE,chase,clearSeat).desired;
            velocity=(carryPhase||assembly)?cmiSeatPursuitVelocity(velocity,desired,dt):cmiGeodeVelocity(velocity,desired,dt);
        }
        vec3 motion=velocity;
        if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
        member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
        vec3 before(member.previous),swept=position;
        if(carryPhase&&!entering){
            int count=int(tick.partitionCount);
            if(count!=0)swept=cmiPartitionMove(before,position,collision.bodyScale,count,partitions);
            if(storage){
                arrived=(member.terrainState&(StormEmbedded|StormCoverageUnknown))==0u&&cmiGeodeInReach(swept,seatPoint);
            }else attached=(member.terrainState&StormEmbedded)==0u&&cmiGeodeSweptArrival(before,swept,seatPoint,seatVelocity,dt)
                &&bodyTerrain(collision,seatPoint)==CorridorFree&&pathSegment(collision,swept,seatPoint)==CorridorFree
                &&(count==0||(length(cmiPartitionMove(swept,seatPoint,collision.bodyScale,count,partitions)-seatPoint)<.0001f
                    &&length(cmiPartitionMove(before,seatPoint,collision.bodyScale,count,partitions)-seatPoint)<.0001f));
        }
        if(!attached&&recoverStormMember(collision,member,view.pathSearches,index,tick.tick,position,velocity,motion))route={};
    }
    if(attached){
        seat.inside=false;
        vec3 inward=vec3(body.centerRadius)-seatPoint;
        yaw=hypotf(inward.x,inward.z)>.05f?atan2f(-inward.x,inward.z):wasAttached?member.position.w:atan2f(-velocity.x,velocity.z);
        if(initial)member.previous=seatPoint.row(0.f);
        position=seatPoint;velocity=seatVelocity;member.terrainState=StormFormationAttached;
        if(!wasAttached){
            cancelStormSearch(view.pathSearches,CMI_NAV_GEODE,index);
            cancelStormSearch(view.pathSearches,CMI_NAV_ESCAPE,index);
            seat.phase=SeatDockSeat;
        }
        carry=initial?1.f:fminf(1.f,(wasAttached?member.velocity.w:0.f)+4.f*dt);
        route={};
        arrived=gathering||seat.pauseSeen==2.f;
    }
    if(arrived){atomicOr(&view.batch->geodeSeated[index>>5u],1u<<(index&31u));}
    member.position=position.row(yaw);member.velocity=velocity.row(carry);
    member.spatialSteering=make_float4(0,0,0,0);
    member.age+=dt;member.hurt=fmaxf(0.f,member.hurt-2.f*dt);member.hp=fminf(20.f,member.hp+2.f*dt);
}

struct StormPartitionSweep {
    StormStepMember& member;
    vec3 before;
    int count;
    const StormControl* rows;
    bool swept=false;

    __device__ ~StormPartitionSweep() {
        if(swept||count==0)return;
        vec3 position(member.position),velocity(member.velocity);
        if(resolvePartitionMotion(before,member.spellTraits.x>0.f?member.spellTraits.x:1.f,position,velocity,count,rows)){
            member.position=position.row(member.position.w);
            member.velocity=velocity.row(member.velocity.w);
            member.terrainState|=StormTerrainClipped;
        }
    }
};

__device__ bool advanceShaft(StormStepMember& member,StormCollision& collision,StormDomeView view,const StormControl* controls,StormTick tick,uint index,bool release) {
    vec3 position=vec3(member.position),velocity=vec3(member.velocity);
    if(release){
        member.shaftReturn.w=0.f;
        float best=-1.f;
        for(uint k=0;k<tick.shaftCount;k++){
            StormControl shaft=controls[tick.controls-tick.partitionCount-tick.shaftCount+k];
            vec3 mouth=vec3(shaft.a);
            vec3 waypoint=position;
            float space=cmiShaftTarget(collision.terrain.shafts,position,mouth,shaft.a.w,shaft.b,collision.bodyScale,index,waypoint);
            if(space<0.f||space<=best)continue;
            best=space;
            member.shaftReturn=waypoint.row(shaft.b.w>0.f&&space==.5f?2.f:1.f);
            member.shaftGuide={}; // xyz local heading, w elapsed time
        }
    }
    if(member.shaftReturn.w!=1.f&&member.shaftReturn.w!=2.f)return false;
    if(cmiShaftFinished(position.y,member.shaftReturn.y,member.shaftGuide.w)){
        member.shaftReturn.w=3.f;
        member.shaftGuide.w=0.f;
        return false;
    }
    member.shaftGuide.w+=dt;
    float cap;
    vec3 leg=cmiShaftLeg(position,vec3(member.shaftReturn),member.shaftReturn.w==2.f);
    if(leg.y==member.shaftReturn.y)member.shaftReturn.w=1.f;
    vec3 desired=cmiShaftDesired(position,leg,tick.speed,cap);
    if(member.shaftReturn.w==2.f)desired.y=0.f;
    // Shaft ascent is local only. Unknown terrain keeps the original ascent velocity.
    vec3 gap=leg-position;
    float distanceToMouth=length(gap);
    vec3 forward=gap*(1.f/fmaxf(distanceToMouth,.000001f));
    if(pathSegment(collision,position,position+forward*fminf(2.f,distanceToMouth))==CorridorBlocked)
        desired=stormLocalAvoid(collision,member.shaftGuide,tick.tick,index,position,forward,desired,cap);
    vec3 motion=cmiGeodeVelocity(velocity,desired,dt);
    velocity=motion;
    if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
    member.previous=member.position;
    member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
    recoverStormMember(collision,member,view.pathSearches,index,tick.tick,position,velocity,motion);
    member.position=position.row(0.f);member.velocity=velocity.row(0.f);
    member.spatialSteering=make_float4(0.f,0.f,0.f,0.f);
    return true;
}

__device__ vec3 shaftTurnVelocity(StormStepMember& member,vec3 prior,vec3 desired,float cap) {
    vec3 motion=gatherVelocity(prior,desired,cap,dt);
    member.shaftGuide.w+=dt;
    if(cmiShaftHandoffDone(motion,desired,cap,member.shaftGuide.w))member.shaftReturn={};
    return motion;
}

extern "C" __global__ void advanceStormVortex(StormStepMember* members,StormTick tick,StormTerrain terrain,
        StormDomeView view,const float4* players,const float4* hints,unsigned formationPass,const StormControl* controls) {
    unsigned index=blockIdx.x*blockDim.x+threadIdx.x;
    if(index>=tick.population)return;
    StormStepMember& member=members[index];
    if(member.identity!=tick.identity||member.state==StormAbsent||member.state==StormDead
        ||member.birthSequence==tick.sequence)return;
    StormPartitionSweep partitions{member,vec3(member.position),int(tick.partitionCount),
        controls+tick.controls-tick.partitionCount};
    if(member.spellTraits.x>0.f)tick.speed*=fmaxf(.05f,member.spellTraits.z);
    StormDomeMember* assignment=view.assignments?view.assignments+index:nullptr;
    bool deferFormation=false;
    if(assignment&&assignment->identity==tick.identity&&assignment->kind==RegionalFormation&&assignment->phase!=DomeHome){
        const auto& body=view.formations[assignment->slot];
        bool current=body.identity==tick.identity&&body.id==assignment->id&&body.phase!=0;
        bool outerFlight=member.outerCycle&&(member.outerState&outerPublished)==0u;
        bool attached=(member.terrainState&StormFormationAttached)!=0u;
        if(current&&body.phase==CMI_RESOURCE_STORM_FORMATION_PAUSED&&attached&&member.state==StormAlive)return;
        bool approaching=(body.phase==CMI_RESOURCE_STORM_FORMATION_GATHER&&assignment->entered&&assignment->pauseSeen==0.f)
            ||body.phase==CMI_RESOURCE_STORM_FORMATION_CARRY;
        deferFormation=(tick.active&CMI_RESOURCE_STORM_FORMATION_WORK)&&current
            &&body.phase!=CMI_RESOURCE_STORM_FORMATION_PAUSED&&(attached||approaching||assignment->inside)
            &&member.state==StormAlive&&!outerFlight;
        if(deferFormation&&!formationPass)return; // Leave the remaining route search slots to the geode pass.
        if(deferFormation&&!outerFlight){
            advanceFormationCrew(index,tick,terrain,view,body,assignment,member,controls+tick.controls-tick.partitionCount);
            return;
        }
        if(!formationPass&&!current){assignment->kind=RegionalReturn;assignment->phase=DomeReturn;assignment->progressSeconds=0.f;view.routes[index]={};}
        if(current)assignment=nullptr;
    }
    if(formationPass&&!deferFormation)return;
    vec3 position(member.position),velocity(member.velocity);
    StormCollision collision{terrain};
    collision.bodyScale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    vec3 separation=vec3(hints[index])*(fminf(6.f,length(velocity))*6.f);
    if(member.state==StormCorpse){
        if(member.hp<=-1.f){
            member.state=StormDead;
            member.poofSequence=tick.sequence;
            return;
        }
        member.previous=member.position;
        velocity=velocity*(1.f-1.88621f*dt);
        velocity=correctedVelocity(member,tick,position,velocity,tick.speed,false);
        if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
        member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
        member.position=position.row(0.f);member.velocity=velocity.row(member.damageLight);
        member.age+=dt;member.hurt=fmaxf(0.f,member.hurt-2.f*dt);
        member.hp=fmaxf(-1.f,member.hp-dt);
        return;
    }
    member.age+=dt;member.hurt=fmaxf(0.f,member.hurt-2.f*dt);
    member.hp=fminf(20.f,member.hp+2.f*dt);
    if(member.shaftReturn.w!=0.f&&advanceShaft(member,collision,view,controls,tick,index,member.shaftReturn.w<0.f))return;
    bool shaftHandoff=member.shaftReturn.w==3.f;
    if(member.outerCycle&&(member.outerState&outerPublished)==0u){
        if((member.outerState&outerArrived)!=0u){
            publishOuterArrival(view.batch->outer,member,index);
        }else{
            auto destination=vec3(member.outerTarget);
            vec3 prior=velocity;
            velocity=velocity+((destination-position)*24.f-velocity*6.f+repelPlayers(position,players,tick.playerCount))*dt;
            NavigationResult nav=navigateStorm(collision,view.routes[index],view.pathSearches,tick.tick,index,position,destination,velocity,tick.speed,CMI_NAV_OUTER,true);
            if(nav.altered)velocity=gatherVelocity(prior,nav.desired,tick.speed,dt);
            float speed=length(velocity);
            if(speed>tick.speed)velocity=velocity*(tick.speed/speed);
            velocity=correctedVelocity(member,tick,position,velocity,tick.speed,false);
            if(shaftHandoff)velocity=shaftTurnVelocity(member,prior,velocity,tick.speed);
            member.previous=member.position;
            auto end=position+velocity*dt;
            if(collision.body(position).complete&&collision.body(end).complete){
                auto motion=velocity;
                if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
                member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
                recoverStormMember(collision,member,view.pathSearches,index,tick.tick,position,velocity,motion);
            }else{
                position=end;
                member.terrainState=StormCoverageUnknown;
            }
            member.position=position.row(0.f);member.velocity=velocity.row(0.f);
            member.spatialSteering=make_float4(0.f,0.f,0.f,0.f);
            if(length(position-destination)<=2.f){
                member.outerState=outerArrived;
                publishOuterArrival(view.batch->outer,member,index);
            }
            return;
        }
    }
    vec3 target(0.f),reference(0.f);
    home(tick,member.seed,target,reference);
    auto proposed=velocity+((target-position)*24.f+(reference-velocity)*6.f)*dt;
    if(assignment&&assignment->identity==tick.identity&&assignment->kind==RegionalRing&&assignment->phase!=DomeHome){
        const auto& ring=view.columns[columnSlots+assignment->slot];
        if(ring.identity!=tick.identity||ring.id!=assignment->id||!ring.state){
            assignment->kind=RegionalReturn;assignment->phase=DomeReturn;assignment->progressSeconds=0.f;
        }
        else{
            float age=domeElapsed(tick,ring.ringAxisStart.w);
            if(age>=0.f){
                float angle=float(assignment->rank)*.3926990817f-age*.5235987756f;
                vec3 axis(ring.ringAxisStart),right(ring.ringRight),travel(ring.ringVelocity);
                auto radial=(right*cosf(angle)+cross(axis,right)*sinf(angle))*1.75f;
                auto slot=vec3(ring.landingTop)+travel*clamp(domeElapsed(tick,ring.landingTop.w),0.f,.1f)+radial;
                auto tangent=travel-cross(axis,radial)*.5235987756f;
                auto desired=tangent+(slot-position)*4.f;
                velocity=velocity+(desired*(8.f/fmaxf(8.f,length(desired)))-velocity)*fminf(1.f,12.f*dt);
                velocity=velocity*(8.f/fmaxf(8.f,length(velocity)));
                member.previous=member.position;
                auto motion=velocity;
                if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
                member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
                recoverStormMember(collision,member,view.pathSearches,index,tick.tick,position,velocity,motion);
                member.position=position.row(0.f);member.velocity=velocity.row(0.f);
                member.spatialSteering=make_float4(0,0,0,0);
                return;
            }
        }
        if(assignment->kind==RegionalRing)assignment=nullptr;
    }
    if(assignment&&assignment->identity==tick.identity&&assignment->kind==RegionalColumn
        &&assignment->phase==DomeGather){
        const auto& column=view.columns[assignment->slot];
        if(column.identity==tick.identity&&column.id==assignment->id&&column.state&&domeElapsed(tick,column.start)<0.f)
            assignment=nullptr;
    }
    StormRoute* route=nullptr;
    const StormDome* attack=nullptr;
    const StormHelix* helix=nullptr;
    HelixMemberSample helixPoint;
    DomeSample sample;
    NavigationResult navigation{vec3(0.f),false,false,false};
    auto queryDirection=reference;
    bool queryMotion=true;
    float elapsed=0.f,cap=tick.speed;
    bool ordinary=true;
    if(assignment&&assignment->identity==tick.identity&&assignment->phase!=DomeHome){
        route=view.routes+index;
        bool column=assignment->kind==RegionalColumn||assignment->kind==RegionalReturn;
        if(column&&assignment->phase!=DomeReturn){
            if(stepColumn(view,tick,member,*assignment,*route,collision,target,reference,partitions.rows,partitions.swept)){
                vec3 point(member.position),motion(member.velocity);
                if(recoverStormMember(collision,member,view.pathSearches,index,tick.tick,point,motion,velocity)){
                    member.position=point.row(0.f);member.velocity=motion.row(0.f);
                    partitions.swept=false;
                    *route={};
                }
                member.spatialSteering=make_float4(0.f,0.f,0.f,0.f);
                return;
            }
            if(assignment->phase!=DomeReturn){
                assignment->phase=DomeReturn;assignment->progressSeconds=0.f;*route={};
            }
        }
        if(!column)attack=view.attacks+assignment->slot;
        if(assignment->kind==RegionalHelix)helix=view.helixes+assignment->slot;
        if(attack)elapsed=domeElapsed(tick,attack->start);
        if(attack&&(assignment->phase==DomeReleasePending||attack->id!=assignment->id||attack->identity!=tick.identity
            ||attack->kind!=assignment->kind||!attack->state||elapsed-dt>=attack->end)){
            if(assignment->phase!=DomeReturn){assignment->phase=DomeReturn;assignment->progressSeconds=0.f;*route={};}
        }
        if(assignment->phase==DomeReturn){
            if(assignment->progressSeconds==0.f&&tick.shaftCount&&advanceShaft(member,collision,view,controls,tick,index,true)){
                assignment->progressSeconds=dt;
                return;
            }
            float age=assignment->progressSeconds;
            if(age>=.5f&&length(position-target)<2.f){
                assignment->phase=DomeHome;
                *route={};
            }else{
                proposed=proposed+(separation+repelPlayers(position,players,tick.playerCount))*dt;
                ordinary=false;
                if(helix)cap=fmaxf(cap,length(velocity)-24.f*dt);
                if(age<.5f&&!helix&&!column){
                    float current=quintic(clamp(age/.5f,0.f,1.f)),next=quintic(clamp((age+dt)/.5f,0.f,1.f));
                    float blend=clamp((next-current)/fmaxf(1.f-current,.000001f),0.f,1.f);
                    proposed=velocity*(1.f-blend)+proposed*blend;
                }
                navigation=navigateStorm(collision,*route,view.pathSearches,tick.tick,index,position,target,proposed,cap,CMI_NAV_RETURN);
                proposed=navigation.altered?gatherVelocity(velocity,navigation.desired,cap,dt):navigation.desired;
                assignment->progressSeconds=age+dt;
            }
        }else if(elapsed>=0.f&&helix&&helix->count){
            ordinary=false;
            auto local=assignment->helixLocal;
            helixPoint=helixSample(*attack,*helix,HelixReference(helix->current),local,elapsed);
            auto previous=helixSample(*attack,*helix,HelixReference(helix->previous),local,elapsed-dt);
            queryDirection=helixPoint.velocity;
            if(attack->state==2u&&elapsed>=attack->lockedAt){
                proposed=helixAttackVelocity(*assignment,elapsed,dt,position,velocity,helixPoint,previous)+separation*dt;
                cap=helix->cap;
            }else{
                cap=12.f;
                proposed=gatherVelocity(velocity,helixGatherDesired(position,velocity,helixPoint,previous)+separation*(1.f/6.f),cap,dt);
            }
        }else if(elapsed>=0.f&&!helix&&view.records){
            ordinary=false;
            queryMotion=false;
            sample=domeWorldSample(view,*attack,assignment->rank,elapsed);
            if(attack->state==2u&&elapsed>=attack->lockedAt){
                proposed=domeAttackVelocity(view,*attack,*assignment,elapsed,dt,position,velocity,sample);
                float age=clamp((elapsed-assignment->joinTime)/.5f,0.f,1.f);
                cap=fmaxf(6.f,assignment->joinOffset.w+(6.f-assignment->joinOffset.w)*quintic(age));
            }else{
                cap=8.f;
                auto desired=domeGatherDesired(view,*attack,assignment->rank,elapsed,dt,position,velocity,sample);
                navigation=navigateStorm(collision,*route,view.pathSearches,tick.tick,index,position,sample.point,desired,cap);
                proposed=gatherVelocity(velocity,navigation.desired,cap,dt);
            }
        }else if(elapsed>=0.f)atomicAdd(&view.batch->unknown[assignment->slot],1u);
    }else assignment=nullptr;
    if(ordinary)proposed=proposed+(separation+repelPlayers(position,players,tick.playerCount))*dt;
    vec3 prior=velocity;
    bool releasing=!shaftHandoff&&(member.terrainState&(StormFormationAttached|StormFormationReleased))!=0u&&length(velocity)>cap;
    if(releasing){
        cap=fmaxf(cap,length(velocity)-24.f*dt);
        auto correction=proposed-velocity;
        proposed=velocity+correction*fminf(1.f,24.f*dt/fmaxf(length(correction),.000001f));
    }
    velocity=proposed;
    float speed=length(velocity);
    if(speed>cap)velocity=velocity*(cap/speed);
    velocity=correctedVelocity(member,tick,position,velocity,cap,!ordinary||shaftHandoff);
    if(shaftHandoff)velocity=shaftTurnVelocity(member,prior,velocity,cap);
    bool interactionTeleport=(member.terrainState&StormInteractionTeleport)!=0u;
    if(member.terrainState&StormInteractionMotion)velocity=vec3(member.velocity);
    member.previous=member.position;
    auto motionBeforeSweep=velocity;
    if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
    member.terrainState=liveSweep(collision,view.featherCells,position,velocity);
    if(interactionTeleport)member.terrainState|=StormDiscontinuity;
    if(recoverStormMember(collision,member,view.pathSearches,index,tick.tick,position,velocity,motionBeforeSweep)&&route)*route={};
    if(resolvePartitionMotion(partitions.before,collision.bodyScale,position,velocity,partitions.count,partitions.rows))
        member.terrainState|=StormTerrainClipped;
    partitions.swept=true;
    if(releasing&&length(velocity)>tick.speed)member.terrainState|=StormFormationReleased;
    if(assignment&&helix&&helix->count&&elapsed>=0.f&&assignment->phase==DomeGather){
        bool feetKnown,headKnown;
        bool feet=collision.occupiedAt(helixPoint.point+vec3(.0001f),feetKnown);
        bool head=collision.occupiedAt(helixPoint.point+vec3(.0001f,.6001f,.0001f),headKnown);
        bool occupied=feet||head;
        bool unknown=!helix->current.valid||!helix->terrainReady||!feetKnown||!headKnown
            ||(member.terrainState&StormCoverageUnknown)!=0u;
        auto delta=helixPoint.point-vec3(member.previous);
        auto forward=unit(delta,vec3(0.f));
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        bool stalled=clipped&&length(delta)>.4f&&dot(position-vec3(member.previous),forward)
            <fmaxf(0.f,dot(motionBeforeSweep*dt,forward))*.1f;
        assignment->blockedSeconds=stalled?assignment->blockedSeconds+dt:0.f;
        bool blocked=occupied||assignment->blockedSeconds>=.5f;
        bool ready=!unknown&&!blocked&&(member.terrainState&(StormDiscontinuity|StormEmbedded))==0u
            &&length(position-helixPoint.point)<=.4f&&length(velocity-helixPoint.velocity)<=1.f;
        assignment->streak=ready?min(3u,assignment->streak+1u):0u;
        unsigned slot=assignment->slot,rank=assignment->rank;
        if(assignment->streak==3u)atomicOr(&view.batch->ready[slot][rank/32],1u<<(rank&31));
        if(unknown)atomicAdd(&view.batch->unknown[slot],1u);
        else if(blocked)atomicAdd(&view.batch->blocked[slot],1u);
    }
    if(assignment&&attack&&!helix&&view.records&&elapsed>=0.f&&assignment->phase==DomeGather){
        unsigned slot=assignment->slot,rank=assignment->rank,flow=view.flows[rank];
        float pause=attack->paused[flow];
        auto status=bodyTerrain(collision,sample.point);
        bool unknown=status==CorridorUnknown||(member.terrainState&StormCoverageUnknown)!=0u;
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        float error=length(position-sample.point);
        if(!unknown&&status==CorridorBlocked&&isinf(pause))
            atomicMin(reinterpret_cast<unsigned*>(&view.batch->paused[slot][flow]),__float_as_uint(fmaxf(0.f,elapsed-dt)));
        if(pause!=assignment->pauseSeen){
            assignment->pauseSeen=pause;assignment->streak=0;assignment->tracked=false;
            assignment->blockedSeconds=assignment->progressSeconds=0.f;
        }
        bool occupied=!unknown&&status==CorridorBlocked;
        assignment->blockedSeconds=occupied&&!isinf(pause)?assignment->blockedSeconds+dt:0.f;
        bool following=assignment->tracked||error<.04f;
        bool ready=following&&!unknown&&!occupied&&(member.terrainState&StormDiscontinuity)==0u
            &&error<=.4f&&length(velocity-sample.velocity)<=1.f;
        assignment->tracked=ready&&error<.04f;
        assignment->streak=ready?min(3u,assignment->streak+1u):0u;
        bool noProgress=!unknown&&!navigation.unknown&&error>.4f&&(clipped||navigation.blocked);
        if(noProgress){
            if(assignment->progressSeconds==0.f)assignment->initialError=error;
            assignment->progressSeconds+=dt;
        }else assignment->progressSeconds=0.f;
        bool stuck=assignment->progressSeconds>=.5f&&assignment->initialError-error<.05f&&route->searched&&route->noRoute;
        if(assignment->blockedSeconds>=.5f||stuck)domeComplete(view,*assignment,*route);
        else if(assignment->streak==3u)atomicOr(&view.batch->ready[slot][rank/32],1u<<(rank&31));
        if(unknown)atomicAdd(&view.batch->unknown[slot],1u);
        else if(occupied)atomicAdd(&view.batch->blocked[slot],1u);
    }
    bool canContact=__float_as_uint(tick.targetAfter.w)!=0u
        &&(member.terrainState&(StormCoverageUnknown|StormDiscontinuity|StormEmbedded))==0u;
    if(assignment&&helix&&assignment->phase==DomeAttack&&(member.terrainState&StormDiscontinuity)==0u){
        auto displacement=position-vec3(member.previous);
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        bool blocked=(member.terrainState&StormCoverageUnknown)==0u&&helixBlocked(*assignment,clipped,dt,
            dot(motionBeforeSweep*dt,helixPoint.axis),dot(displacement,helixPoint.axis));
        if(elapsed>=attack->end||blocked||dot(position-helixPoint.center,helixPoint.axis)>=helix->targetArc)
            domeComplete(view,*assignment,*route);
        else if(canContact){
            HelixContactReference path{*attack,*helix,HelixReference(helix->current),assignment->helixLocal};
            stormContact(view.batch->contacts[assignment->slot],tick.targetBefore,tick.targetAfter,
                tick.seconds,attack->lockedAt,attack->end,elapsed,dt,vec3(member.previous),position,member.terrainState,cap,path,partitions.count,partitions.rows);
        }
    }
    if(assignment&&attack&&!helix&&view.records&&assignment->phase==DomeAttack&&(member.terrainState&StormDiscontinuity)==0u){
        if(canContact){
            DomeContactReference path{view,*attack,assignment->rank};
            stormContact(view.batch->contacts[assignment->slot],tick.targetBefore,tick.targetAfter,
                tick.seconds,attack->lockedAt,attack->end,elapsed,dt,vec3(member.previous),position,member.terrainState,cap,path,partitions.count,partitions.rows);
        }
        bool slow=length(position-vec3(member.previous))<.2f*dt;
        bool blocked=(member.terrainState&StormTerrainClipped)!=0u||slow;
        assignment->blockedSeconds=blocked?assignment->blockedSeconds+dt:0.f;
        if(elapsed>=attack->end||assignment->blockedSeconds>=.5f||domePastExit(view,*attack,*assignment,sample,position))
            domeComplete(view,*assignment,*route);
    }
    member.position=position.row(0.f);
    bool carry=assignment&&attack&&assignment->phase==DomeAttack&&nearPlayer(position,players,tick.playerCount,true);
    member.velocity=velocity.row(carry?-4.f:0.f);
    member.spatialSteering=queryDirection.row(queryMotion?cap:0.f);
}

struct StormSampleHistory {
    uint64_t identity;
    unsigned generation,time;
    float x,y,z,vx,vy,vz;
};
static_assert(sizeof(StormSampleHistory)==CMI_POS_HISTORY_BYTES);
__device__ StormSampleHistory* sampleHistory(unsigned* scratch) {
    return reinterpret_cast<StormSampleHistory*>(scratch+CMI_POS_WORDS);
}

extern "C" __global__ void publishStormPositions(const StormStepMember* members,StormTick tick,
        const float4* players,StormDomeBatch* batches,unsigned rotation){
    unsigned index=blockIdx.x*blockDim.x+threadIdx.x;
    if(index>=tick.population)return;
    const auto& member=members[index];
    if(member.identity!=tick.identity||member.state!=StormAlive)return;
    if(tick.queryBudget){
        unsigned slot=tick.queryRegions+tick.queryMembers;
        auto query=players+tick.playerCount;
        for(unsigned i=0;i<tick.queryMembers;++i){
            if(unsigned(query[tick.queryRegions*2+i].x)==index){
                slot=tick.queryRegions+i;
                break;
            }
        }
        auto pos=member.position;
        for(unsigned i=0;i<tick.queryRegions+tick.queryMembers;++i){
            if(i<tick.queryRegions){
                if(slot!=tick.queryRegions+tick.queryMembers)continue;
                auto lo=query[2*i],hi=query[2*i+1];
                if(!(pos.x>=lo.x&&pos.y>=lo.y&&pos.z>=lo.z&&pos.x<hi.x&&pos.y<hi.y&&pos.z<hi.z))continue;
            }else if(i!=slot)continue;
            unsigned row=atomicAdd(&batches->queryCounts[i],1u);
            if(row>=tick.queryBudget)continue;
            auto v=member.velocity;
            batches->queryRows[i*tick.queryBudget+row]={index,pos.x,pos.y,pos.z,v.x,v.y,v.z,0.f};
            break;
        }
    }
    if(!tick.positionSnapshot)return;
    auto scratch=reinterpret_cast<unsigned*>(batches+1);
    for(unsigned i=0;i<tick.playerCount;++i){
        vec3 delta=vec3(member.position)-vec3(players[i]);
        if(!(dot(delta,delta)<=16.f))continue;
        if(tick.positionGeneration && member.hurt<=0.f){
            const auto& last=sampleHistory(scratch)[index];
            unsigned age=tick.sampleTime-last.time;
            if(last.identity==tick.identity && last.generation==tick.positionGeneration && age<CMI_POS_REFRESH){
                vec3 speed(last.vx,last.vy,last.vz);
                vec3 error=vec3(member.position)-vec3(last.x,last.y,last.z)-speed*(float(age)*.05f);
                vec3 dv=vec3(member.velocity)-speed;
                if(dot(error,error)<CMI_POS_ERROR_SQ && dot(dv,dv)<CMI_POS_SPEED_SQ)return;
            }
        }
        unsigned q=stormPositionQueue(index,i,rotation);
        unsigned row=atomicAdd(scratch+q,1u);
        if(row<CMI_POS_CAP)scratch[CMI_POS_COUNTERS+q*CMI_POS_CAP+row]=index;
        return;
    }
}

extern "C" __global__ void compactStormPositions(const StormStepMember* members,StormTick tick,StormDomeBatch* batches){
    __shared__ unsigned counts[CMI_POS_COUNTERS];
    unsigned row=threadIdx.x;
    auto scratch=reinterpret_cast<unsigned*>(batches+1);
    if(row<CMI_POS_COUNTERS)counts[row]=scratch[row];
    __syncthreads();
    auto& output=batches->positions;
    unsigned lanes=min(tick.playerCount,CMI_POS_LANES);
    unsigned total=0;
    for(unsigned i=0;i<lanes*2;++i)total+=counts[i];
    if(row==0)output.count=min(total,CMI_POS_CAP);
    if(row>=total)return;
    unsigned index=scratch[stormPositionSource(row,lanes,counts)];
    const auto& member=members[index];
    vec3 relative=vec3(member.position)-center(tick),velocity(member.velocity);
    output.rows[row]={float(index),0.f,relative.x,relative.y,relative.z,velocity.x,velocity.y,velocity.z};
    if(tick.positionGeneration)sampleHistory(scratch)[index]={tick.identity,tick.positionGeneration,tick.sampleTime,
        member.position.x,member.position.y,member.position.z,velocity.x,velocity.y,velocity.z};
}

__device__ float absoluteColumnTime(float start,float elapsed){
    float result=start+elapsed;
    if(result<0.f)return result+104857.6f;
    return result>=104857.6f?result-104857.6f:result;
}
__device__ void writeColumnVector(float* row,vec3 value){
    row[0]=value.x;row[1]=value.y;row[2]=value.z;
}
extern "C" __global__ void captureStormColumns(const StormStepMember* members,StormTick tick,StormDomeView view){
    unsigned capture=blockIdx.x,rank=threadIdx.x;
    auto request=tick.columnCaptures[capture];
    float* row=view.batch->columnCaptures[capture][rank];
    row[0]=255.f;
    if(!view.columns)return;
    const auto& column=view.columns[request.x];
    if(column.identity!=tick.identity||column.id!=request.y||column.state!=1u||!column.roster[rank])return;
    unsigned index=column.roster[rank]-1u;
    const auto& member=members[index];
    const auto& state=view.columnStates[request.x*columnMembers+rank];
    const auto& assignment=view.assignments[index];
    if(member.identity!=tick.identity||member.state!=StormAlive||state.identity!=tick.identity
        ||state.id!=column.id||state.replaying||assignment.id!=column.id||assignment.kind!=RegionalColumn)return;
    auto origin=vec3(column.landingTop);
    row[0]=float(state.phase);
    writeColumnVector(row+1,vec3(member.position)-origin);
    writeColumnVector(row+4,vec3(member.velocity));
    row[7]=state.phase==0u?0.f:absoluteColumnTime(column.start,state.descentStart);
    row[8]=state.touchdown<0.f?-1.f:absoluteColumnTime(column.start,state.touchdown);
    row[9]=state.release<0.f?-1.f:absoluteColumnTime(column.start,state.release);
    row[10]=state.distance;
    writeColumnVector(row+11,vec3(state.origin)-origin);
    writeColumnVector(row+14,vec3(state.initialVelocity));
    writeColumnVector(row+17,state.phase==0u?vec3(0.f):vec3(state.descentOrigin)-origin);
    writeColumnVector(row+20,vec3(state.descentDirection));
    writeColumnVector(row+23,vec3(state.tangent));
    row[26]=state.bloomRadius;row[27]=state.bloomAngle;row[28]=row[29]=0.f;
}

extern "C" __global__ void sealStormTick(StormStepReceipt* result,StormTick tick,const StormDisplayHeader* display) {
    *result={tick.sequence,tick.tick,tick.identity,display?display->count:0u};
}

extern "C" __global__ void prepareStormDisplay(StormDisplayHeader* header,StormTick tick,unsigned capacity) {
    *header={CMI_RESOURCE_STORM_DISPLAY_MAGIC,CMI_RESOURCE_ABI,0u,capacity,tick.sequence,tick.tick,tick.identity,0u,{},{}};
}
extern "C" __global__ void publishStormDisplay(StormDisplayHeader* header,const StormStepMember* members,
        StormTick tick,StormDomeView view,unsigned staged) {
    unsigned index=blockIdx.x*blockDim.x+threadIdx.x;
    bool active=false,poof=false;
    if(index<tick.population&&members[index].identity==tick.identity){
        const auto& member=members[index];
        uint64_t shown=tick.projectedIdentity==tick.identity?tick.projectedSequence:0;
        poof=member.poofSequence>shown;
        active=member.state==StormAlive||member.state==StormCorpse||poof;
    }
    unsigned mask=__ballot_sync(0xffffffffu,active);
    if(!active)return;
    unsigned leader=unsigned(__ffs(mask)-1),lane=threadIdx.x&31u;
    unsigned base=0;
    if(lane==leader)base=atomicAdd(&header->count,unsigned(__popc(mask)));
    base=__shfl_sync(mask,base,leader);
    unsigned rank=base+__popc(mask&((1u<<lane)-1u));
    auto& out=reinterpret_cast<StormDisplayRecord*>(header+1)[rank];
    const auto& member=members[index];
    uint32_t attack=0,attackRank=0,flags=member.terrainState&(15u|StormFormationAttached);
    if(member.birthSequence==tick.sequence)flags|=CMI_RESOURCE_STORM_DISPLAY_BIRTH;
    if(member.state==StormAlive&&view.assignments){
        const auto& assignment=view.assignments[index];
        if(assignment.identity==tick.identity&&assignment.phase!=DomeHome){
            attack=assignment.id;attackRank=assignment.rank;
            flags|=(assignment.phase<<CMI_RESOURCE_STORM_DISPLAY_PHASE_SHIFT)
                |(assignment.kind<<CMI_RESOURCE_STORM_DISPLAY_KIND_SHIFT)
                |(assignment.slot<<CMI_RESOURCE_STORM_DISPLAY_SLOT_SHIFT);
            if(assignment.kind==RegionalColumn){
                if(staged)atomicOr(header->columnMask+(assignment.slot>>5),1u<<(assignment.slot&31u));
                unsigned columnRank=assignment.slot*columnMembers+assignment.rank;
                auto& state=view.columnStates[columnRank];
                auto* columns=reinterpret_cast<StormColumnDisplay*>(reinterpret_cast<StormDisplayRecord*>(header+1)+header->capacity);
                auto& display=columns[columnRank];
                bool curve=state.identity==tick.identity&&state.id==assignment.id&&!state.replaying
                    &&(member.terrainState&(StormTerrainClipped|StormDiscontinuity|StormEmbedded))==0u
                    &&(state.phase==columnDescent||state.phase==columnBloom);
                display.key=make_uint4(curve?state.id:0u,state.phase,__float_as_uint(state.bloomAngle),0u);
                if(curve){
                    display.originDistance=make_float4(state.descentOrigin.x,state.descentOrigin.y,state.descentOrigin.z,state.distance);
                    display.directionRadius=make_float4(state.descentDirection.x,state.descentDirection.y,state.descentDirection.z,state.bloomRadius);
                    if(state.phase==columnDescent)
                        for(unsigned knot=0;knot<CMI_RESOURCE_STORM_DISPLAY_COLUMN_ARC_NODES;knot++)display.arc[knot]=state.arc[knot];
                }
            }
        }
    }
    out.position=member.position;out.previous=member.previous;out.velocity=member.velocity;
    if(poof){
        flags|=CMI_RESOURCE_STORM_DISPLAY_POOF;
        out.position.w=__uint_as_float(unsigned(member.poofSequence));
        out.previous.w=__uint_as_float(unsigned(member.poofSequence>>32));
        out.velocity.w=member.damageLight;
    }
    out.appearance=make_float4(member.hp,member.age,member.hurt,member.seed);
    out.key=make_uint4(index,attack,attackRank,flags);
}
extern "C" __global__ void sealStormDisplay(StormDisplayHeader* header) { header->ready=1u; }
