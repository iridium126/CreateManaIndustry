#include "storm_route_hint.glsl"
float3 unit(float3 v,float3 fallback) {
    float speed=length(v);
    return speed>.000001f?v*(1.f/speed):fallback;
}
float3 boundedTurn(float3 from,float3 to,float step) {
    float cosine=clamp(dot(from,to),-1.f,1.f);
    if(acos(cosine)<=step)return to;
    float3 side=to-from*cosine;
    if(length(side)<.00001f)side=cross(from,abs(from.y)<.9f?float3(0,1,0):float3(1,0,0));
    return unit(from*cos(step)+unit(side,from)*sin(step),from);
}
float3 gatherVelocity(float3 velocity,float3 desired,float cap,float dt) {
    float oldSpeed=length(velocity);
    float speed=clamp(min(cap,length(desired)),max(0.f,oldSpeed-18.f*dt),oldSpeed+18.f*dt);
    float3 direction=unit(desired,unit(velocity,float3(0,0,1)));
    if(oldSpeed>.0001f&&speed>.0001f){
        float cosine=clamp((oldSpeed*oldSpeed+speed*speed-324.f*dt*dt)/(2.f*oldSpeed*speed),-1.f,1.f);
        direction=boundedTurn(velocity*(1.f/oldSpeed),direction,min(3.141592654f*dt,acos(cosine)));
    }
    return direction*speed;
}

static const int CorridorUnknown=-1, CorridorFree=0, CorridorBlocked=1;
struct NavigationResult { float3 desired; bool altered, blocked, unknown; };

int bodyTerrain(inout StormCollision terrain,float3 feet) {
    StormBody body=terrain.body(feet);
    return !body.complete?CorridorUnknown:body.occupied?CorridorBlocked:CorridorFree;
}
int pathSegment(inout StormCollision terrain,float3 from,float3 to) {
    float3 displacement=to-from;
    int steps=int(ceil(length(displacement)*4.f));
    if(steps>56)return CorridorBlocked;
    if(!steps)return CorridorFree;
    for(int i=1;i<=steps;i++){
        StormBody sample=terrain.staticBody(from+displacement*(float(i)/float(steps)));
        if(!sample.complete)return CorridorUnknown;
        if(sample.occupied)return CorridorBlocked;
    }
    if(!movingActive)return CorridorFree;
    CmiMovingResult moving=cmiMovingCorridor(from+displacement*(1.f/float(steps)),to);
    return moving.unknown?CorridorUnknown:moving.hit?CorridorBlocked:CorridorFree;
}
float pathClearance(inout StormCollision terrain,float3 pos,float3 dir,float reach) {
    float clear=0.f;
    for(int i=1;i<=8&&clear<reach;i++){
        float distance=min(float(i)*.25f,reach);
        StormBody sample=terrain.staticBody(pos+dir*distance);
        if(!sample.complete||sample.occupied)break;
        clear=distance;
    }
    if(movingActive&&clear>0.f){
        float first=min(.25f,clear);
        CmiMovingResult moving=cmiMovingCorridor(pos+dir*first,pos+dir*clear);
        if(moving.unknown)return 0.f;
        if(moving.hit)return moving.time<=0.f?0.f:max(0.f,first+(clear-first)*moving.time-.0001f);
    }
    return clear;
}
float3 routeCell(uint cell) {
    return float3(float(cell&7),float((cell>>3)&7),float(cell>>6));
}
void findStormRoute(inout StormCollision terrain,inout StormRoute path,float3 pos,float3 target,float cellSize) {
    static const uint start=292, missing=512;
    float3 origin=pos-(float3)(4.f*cellSize);
    float3 offset=target-origin;
    bool inside=offset.x>=0.f&&offset.y>=0.f&&offset.z>=0.f&&offset.x<=7.f*cellSize&&offset.y<=7.f*cellSize&&offset.z<=7.f*cellSize;
    float initial=length(pos-target);
    uint parents[512]=(uint[512])0;
    uint queue[512];
    queue[0]=start;parents[start]=start+1;
    uint head=0,tail=1,end=missing;
    bool unknown=false;
    while(head<tail){
        uint cell=queue[head++];
        float3 cellPosition=origin+routeCell(cell)*cellSize;
        float remaining=length(cellPosition-target);
        if((inside&&remaining<=cellSize)||(!inside&&initial-remaining>=1.f)){
            float3 toward=inside?target:cellPosition+unit(target-cellPosition,(float3)(0.f))*2.f;
            int result=pathSegment(terrain,cellPosition,toward);
            if(result==CorridorFree){end=cell;break;}
            unknown|=result==CorridorUnknown;
        }
        for(uint direction=0;direction<6;direction++){
            uint shift=(direction>>1)*3;
            uint coordinate=(cell>>shift)&7;
            int step=(direction&1)?-1:1;
            if((step<0&&coordinate==0)||(step>0&&coordinate==7))continue;
            uint next=uint(int(cell)+step*(int(1u<<shift)));
            if(parents[next])continue;
            int result=pathSegment(terrain,cellPosition,origin+routeCell(next)*cellSize);
            unknown|=result==CorridorUnknown;
            if(result!=CorridorFree)continue;
            parents[next]=uint(cell+1);
            queue[tail++]=uint(next);
        }
    }
    path.origin=float4(origin,cellSize);
    path.goal=float4(target,asfloat(terrain.footprint(origin,cellSize)));
    path.count=path.next=0;
    path.revision=terrainRevision;
    path.searched=true;
    path.noRoute=end==missing&&!unknown?1u:0u;
    if(end==missing)return;
    uint turns[8];
    uint count=0;
    int lastDirection=0;
    while(end!=start){
        uint parent=parents[end]-1;
        int direction=int(end)-int(parent);
        if(direction!=lastDirection){
            if(count==8)return;
            turns[count++]=uint(end);
        }
        lastDirection=direction;end=parent;
    }
    for(uint i=0;i<count;i++)path.waypoints[i]=turns[count-1-i];
    path.count=count;
}
float3 stormLocalAvoid(inout StormCollision terrain,inout float4 heading,
        uint64_t tick,uint member,vec3 pos,vec3 forward,vec3 desired,float cap) {
    float speed=length(desired);
    if(speed<.00001f)return (float3)0.f;
    float3 velocityDir=desired*(1.f/speed);
    float reach=min(2.f,max(.25f,speed*speed/36.f+.1f));
    // Test the previous heading first. A blocked heading always rescans immediately.
    bool reuse=((uint(tick)^(member>>5u))&1u)!=0u;
    float3 side=unit(cross(velocityDir,abs(velocityDir.y)<.9f?float3(0,1,0):float3(1,0,0)),float3(1,0,0));
    float3 up=unit(cross(side,velocityDir),float3(0,1,0));
    float3 options[]={velocityDir,velocityDir+up,velocityDir-up,velocityDir+side,velocityDir-side,side,side*(-1.f),heading.xyz};
    float3 best=0;
    float bestClear=0.f,bestScore=-100.f;
    for(uint scanIndex=0;scanIndex<8;scanIndex++){
        uint i=scanIndex==0u?7u:scanIndex-1u;
        float3 candidate=unit(options[i],(float3)(0.f));
        if(length(candidate)<.5f)continue;
        float clear=pathClearance(terrain,pos,candidate,reach);
        if(clear<.25f)continue;
        if(i==7u&&reuse&&clear>=reach){best=candidate;bestClear=clear;break;}
        if(i==0u&&clear>=reach){best=candidate;bestClear=clear;break;}
        float score=cmiDetourScore(member,i,clear,reach,candidate,forward,heading.xyz);
        if(score>bestScore+.025f){best=candidate;bestClear=clear;bestScore=score;}
    }
    heading=float4(best,heading.w);
    float allowed=min(min(speed,cap),sqrt(36.f*max(0.f,bestClear-.1f)));
    return best*allowed;
}

NavigationResult navigateStorm(inout StormCollision terrain,inout StormRoute path,
        uint64_t tick,uint member,float3 pos,float3 goal,float3 desired,float cap,uint kind=CMI_NAV_GATHER,bool coastUnknown=false,bool clearSegment=false) {
    bool returning=kind==CMI_NAV_RETURN||kind==CMI_NAV_OUTER;
    float remaining=length(goal-pos);
    float3 forward=unit(goal-pos,(float3)(0.f));
    int direct=clearSegment?CorridorFree:pathSegment(terrain,pos,pos+forward*min(2.f,remaining));
    if(coastUnknown&&direct==CorridorUnknown){NavigationResult result={desired,false,false,true};return result;}
    if(direct==CorridorFree){
        cancelStormSearch(kind,member);
        // A short clear corridor can end at the same wall. Keep a usable detour.
        if(remaining<=2.f||!returning||path.next>=path.count)path.count=0;
        path.blockedSeconds=0.f;path.searched=false;path.noRoute=0u;
        path.heading.w=0.f;
        { NavigationResult result={desired,false,false,false}; return result; }
    }
    // Moving geode poses must not reset the route-search cooldown.
    if(length(goal-path.goal.xyz)>2.f){
        path.count=0;path.searched=false;path.noRoute=0u;
        if(returning){path.retryAt=0;}
    }else if(kind!=CMI_NAV_GEODE&&path.searched&&path.count==0u&&path.revision!=terrainRevision){
        if(asuint(path.goal.w)!=terrain.footprint(path.origin.xyz,path.origin.w)){
            path.searched=false;path.noRoute=0u;
            path.retryAt=0;
        }
        path.revision=terrainRevision;
    }
    uint hintKey=0u;
    if(returning&&direct==CorridorBlocked){
        hintKey=cmiHintKey(pos,forward,terrain.bodyScale,terrainRevision,uint(tick));
        if(path.next>=path.count&&path.blockedSeconds<.25f){
            uint slot=CMI_NAV_HINTS+(hintKey&4095u);
            uint word;InterlockedOr(attempts[slot],0u,word);
            if(((word^hintKey)&0xffff8000u)==0u){
                vec3 delta=cmiHintDelta(word,pos);
                float span=length(delta);
                if(span>.4f&&pathSegment(terrain,pos,pos+delta)==CorridorFree){
                    path.blockedSeconds+=.05f;
                    float speed=min(cap,sqrt(36.f*(span-.15f)));
                    NavigationResult result={delta*(speed/span),true,true,false};
                    return result;
                }
            }
        }
    }
    if(direct==CorridorBlocked){
        // Allow productive wall following up to 300 ms before asking for BFS.
        float delay=cmiSearchDelay(returning,path.heading.w,remaining);
        path.heading.w=remaining;
        path.blockedSeconds+=.05f;
        if(path.next>=path.count&&path.blockedSeconds>=delay&&tick>=path.retryAt){
            path.goal.xyz=goal;
            requestStormSearch(kind,member);
        }
    }else{
        path.blockedSeconds=0.f;
        path.searched=false;path.noRoute=0u;
    }
    bool reached=false;
    uint probeEnd=path.count;
    if(path.next>0u&&path.next<path.count&&((uint(tick)^(member>>5u))&1u)!=0u)probeEnd=path.next+1u;
    for(uint i=probeEnd;i>path.next;i--){
        float3 target=path.origin.xyz+routeCell(path.waypoints[i-1])*path.origin.w;
        float3 delta=target-pos;
        float distance=length(delta);
        if(pathSegment(terrain,pos,target)!=CorridorFree){
            if(probeEnd<path.count){probeEnd=path.count;i=probeEnd+1u;}
            continue;
        }
        if(distance<=.3f){path.next=i;reached=true;break;}
        path.next=i-1;
        if(hintKey!=0u){
            uint word=cmiHintPack(hintKey,pos,target);
            if(word!=0u){uint old;InterlockedExchange(attempts[CMI_NAV_HINTS+(hintKey&4095u)],word,old);}
        }
        float speed=min(cap,sqrt(36.f*max(0.f,distance-.15f)));
        { NavigationResult result={delta*(speed/distance),true,true,false}; return result; }
    }
    if(!reached&&path.next<path.count){
        path.count=0;path.searched=false;path.noRoute=0u;
        if(kind!=CMI_NAV_GEODE)path.retryAt=0;
    }
    vec3 localVelocity=stormLocalAvoid(terrain,path.heading,tick,member,pos,forward,desired,cap);
    NavigationResult result={localVelocity,true,direct==CorridorBlocked,direct==CorridorUnknown};
    return result;
}

[numthreads(1,1,1)]
void prepareStormNavigation() {
    scheduleStormSearches(uint(tickInput[0].tick));
}

[numthreads(32,1,1)]
void advanceStormRoutes(uint job:SV_DispatchThreadID) {
    uint granted=min(288u,attempts[CMI_NAV_PREVIOUS]);
    if(job>=granted)return;
    uint work=attempts[CMI_NAV_PREVIOUS+1u+job], kind=work>>17u, index=work&CMI_NAV_MEMBER_MASK;
    StormTick tick=tickInput[0];
    if(kind>=CMI_NAV_ESCAPE||index>=tick.population||!hasRegional)return;
    StormStepMember member=members[index];
    StormDomeMember assignment=assignments[index];
    StormRoute path=routes[index];
    if(member.identity!=tick.identity||member.state!=StormAlive||assignment.identity!=tick.identity
        ||tick.tick<path.retryAt||path.blockedSeconds<.1f||path.next<path.count)return;
    bool geode=assignment.kind==RegionalFormation;
    bool outer=member.outerCycle!=0u&&member.outerState==0u;
    bool returning=kind==CMI_NAV_RETURN||kind==CMI_NAV_OUTER;
    bool current=returning?member.shaftReturn.w!=1.f&&(kind==CMI_NAV_OUTER?outer:!outer&&assignment.phase==DomeReturn&&!geode):
        kind==CMI_NAV_GEODE?assignment.phase!=DomeHome&&geode:
        assignment.phase==DomeGather&&assignment.kind==RegionalDome;
    if(!current)return;
    StormCollision collision=(StormCollision)0;
    vec3 target=path.goal.xyz;
    uint previousFailures=returning?path.noRoute:0u;
    [loop] for(uint spacing=1u;spacing<=(returning?2u:1u);spacing++){
        findStormRoute(collision,path,member.position.xyz,target,float(spacing));
        if(path.count!=0u)break;
    }
    path.noRoute=path.noRoute!=0u?(previousFailures<3u?previousFailures+1u:3u):0u;
    path.retryAt=tick.tick+cmiRetryTicks(path.noRoute);
    routes[index]=path;
}

float escapeDistance(inout StormCollision terrain,float3 origin,float3 direction,float limit) {
    int steps=int(ceil(limit*4.f));
    for(int i=1;i<=steps;i++){
        float distance=min(float(i)*.25f,limit);
        int result=bodyTerrain(terrain,origin+direction*distance);
        if(result==CorridorUnknown)return 0.f;
        if(result==CorridorFree)return distance;
    }
    return 0.f;
}
bool escapeStormBody(inout StormCollision terrain,inout float3 origin,inout float3 velocity) {
    int3 lo=voxelBlock(origin+float3(-.17499f,.00001f,-.17499f));
    int3 hi=voxelBlock(origin+float3(.17499f,.59999f,.17499f));
    float limits[6]=(float[6])0;
    for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++){
        int3 block=int3(x,y,z);
        int page=terrain.lookup(voxelSection(block));
        if(page==-1)return false;
        if(!terrain.solid(block,page))continue;
        limits[0]=max(limits[0],origin.x+.175f-float(x)+.00002f);
        limits[1]=max(limits[1],float(x+1)-origin.x+.175f+.00002f);
        limits[2]=max(limits[2],origin.y+.6f-float(y)+.00002f);
        limits[3]=max(limits[3],float(y+1)-origin.y+.00002f);
        limits[4]=max(limits[4],origin.z+.175f-float(z)+.00002f);
        limits[5]=max(limits[5],float(z+1)-origin.z+.175f+.00002f);
    }
    float3 best=0;
    float nearest=33.f;
    for(int i=0;i<6;i++){
        float sign=(i&1)==0?-1.f:1.f;
        float3 direction=i<2?float3(sign,0,0):i<4?float3(0,sign,0):float3(0,0,sign);
        float distance=escapeDistance(terrain,origin,direction,limits[i]);
        if(distance>0.f&&distance<nearest){nearest=distance;best=direction;}
    }
    for(float limit=8.f;limit<=32.f&&nearest>32.f;limit*=2.f){
        for(int i=0;i<27;i++){
            if(i==13)continue;
            float3 direction=unit(float3(float(i%3-1),float((i/3)%3-1),float(i/9-1)),(float3)(0.f));
            float distance=escapeDistance(terrain,origin,direction,limit);
            if(distance>0.f&&distance<nearest){nearest=distance;best=direction;}
        }
    }
    if(nearest>32.f||bodyTerrain(terrain,origin+best*nearest)!=CorridorFree)return false;
    origin=origin+best*nearest;
    velocity=velocity-best*min(0.f,dot(velocity,best));
    return true;
}
