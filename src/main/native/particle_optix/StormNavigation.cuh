#define CMI_HINT_FN __device__
#include "storm_route_hint.glsl"
__device__ vec3 unit(vec3 v,vec3 fallback) {
    float speed=length(v);
    return speed>.000001f?v*(1.f/speed):fallback;
}
__device__ vec3 boundedTurn(vec3 from,vec3 to,float step) {
    float cosine=clamp(dot(from,to),-1.f,1.f);
    if(acosf(cosine)<=step)return to;
    vec3 side=to-from*cosine;
    if(length(side)<.00001f)side=cross(from,fabsf(from.y)<.9f?vec3(0,1,0):vec3(1,0,0));
    return unit(from*cosf(step)+unit(side,from)*sinf(step),from);
}
__device__ vec3 gatherVelocity(vec3 velocity,vec3 desired,float cap,float dt) {
    float oldSpeed=length(velocity);
    float speed=clamp(fminf(cap,length(desired)),fmaxf(0.f,oldSpeed-18.f*dt),oldSpeed+18.f*dt);
    auto direction=unit(desired,unit(velocity,vec3(0,0,1)));
    if(oldSpeed>.0001f&&speed>.0001f){
        float cosine=clamp((oldSpeed*oldSpeed+speed*speed-324.f*dt*dt)/(2.f*oldSpeed*speed),-1.f,1.f);
        direction=boundedTurn(velocity*(1.f/oldSpeed),direction,fminf(3.141592654f*dt,acosf(cosine)));
    }
    return direction*speed;
}

enum Corridor : int { CorridorUnknown=-1, CorridorFree=0, CorridorBlocked=1 };
struct NavigationResult { vec3 desired; bool altered, blocked, unknown; };

__device__ Corridor bodyTerrain(StormCollision& terrain,vec3 feet) {
    auto body=terrain.body(feet);
    return !body.complete?CorridorUnknown:body.occupied?CorridorBlocked:CorridorFree;
}
__device__ Corridor pathSegment(StormCollision& terrain,vec3 from,vec3 to) {
    auto displacement=to-from;
    int steps=int(ceilf(length(displacement)*4.f));
    if(steps>56)return CorridorBlocked;
    if(!steps)return CorridorFree;
    for(int i=1;i<=steps;i++){
        auto sample=terrain.staticBody(from+displacement*(float(i)/float(steps)));
        if(!sample.complete)return CorridorUnknown;
        if(sample.occupied)return CorridorBlocked;
    }
    if(!terrain.terrain.moving)return CorridorFree;
    auto moving=cmiMovingCorridor(terrain.terrain.moving,from+displacement*(1.f/float(steps)),to);
    return moving.unknown?CorridorUnknown:moving.hit?CorridorBlocked:CorridorFree;
}
__device__ float pathClearance(StormCollision& terrain,vec3 pos,vec3 dir,float reach) {
    float clear=0.f;
    for(int i=1;i<=8&&clear<reach;i++){
        float distance=fminf(float(i)*.25f,reach);
        auto sample=terrain.staticBody(pos+dir*distance);
        if(!sample.complete||sample.occupied)break;
        clear=distance;
    }
    if(terrain.terrain.moving&&clear>0.f){
        float first=fminf(.25f,clear);
        auto moving=cmiMovingCorridor(terrain.terrain.moving,pos+dir*first,pos+dir*clear);
        if(moving.unknown)return 0.f;
        if(moving.hit)return moving.time<=0.f?0.f:fmaxf(0.f,first+(clear-first)*moving.time-.0001f);
    }
    return clear;
}
__device__ vec3 routeCell(unsigned cell) {
    return vec3(float(cell&7),float((cell>>3)&7),float(cell>>6));
}
__device__ __noinline__ void findStormRoute(StormCollision& terrain,StormRoute& path,vec3 pos,vec3 target,float cellSize) {
    constexpr unsigned start=292, missing=512;
    auto origin=pos-vec3(4.f*cellSize);
    auto offset=target-origin;
    bool inside=offset.x>=0.f&&offset.y>=0.f&&offset.z>=0.f&&offset.x<=7.f*cellSize&&offset.y<=7.f*cellSize&&offset.z<=7.f*cellSize;
    float initial=length(pos-target);
    uint16_t parents[512]{};
    uint16_t queue[512];
    queue[0]=start;parents[start]=start+1;
    unsigned head=0,tail=1,end=missing;
    bool unknown=false;
    while(head<tail){
        unsigned cell=queue[head++];
        auto point=origin+routeCell(cell)*cellSize;
        float remaining=length(point-target);
        if((inside&&remaining<=cellSize)||(!inside&&initial-remaining>=1.f)){
            auto toward=inside?target:point+unit(target-point,vec3(0.f))*2.f;
            auto result=pathSegment(terrain,point,toward);
            if(result==CorridorFree){end=cell;break;}
            unknown|=result==CorridorUnknown;
        }
        for(unsigned direction=0;direction<6;direction++){
            unsigned shift=(direction>>1)*3;
            unsigned coordinate=(cell>>shift)&7;
            int step=(direction&1)?-1:1;
            if((step<0&&coordinate==0)||(step>0&&coordinate==7))continue;
            unsigned next=unsigned(int(cell)+step*(1<<shift));
            if(parents[next])continue;
            auto result=pathSegment(terrain,point,origin+routeCell(next)*cellSize);
            unknown|=result==CorridorUnknown;
            if(result!=CorridorFree)continue;
            parents[next]=uint16_t(cell+1);
            queue[tail++]=uint16_t(next);
        }
    }
    path.origin=origin.row(cellSize);
    path.goal=target.row(__uint_as_float(terrain.footprint(origin,cellSize)));
    path.count=path.next=0;
    path.revision=terrain.terrain.revision;
    path.searched=true;
    path.noRoute=end==missing&&!unknown?1u:0u;
    if(end==missing)return;
    uint16_t turns[8];
    unsigned count=0;
    int lastDirection=0;
    while(end!=start){
        unsigned parent=parents[end]-1;
        int direction=int(end)-int(parent);
        if(direction!=lastDirection){
            if(count==8)return;
            turns[count++]=uint16_t(end);
        }
        lastDirection=direction;end=parent;
    }
    for(unsigned i=0;i<count;i++)path.waypoints[i]=turns[count-1-i];
    path.count=count;
}
__device__ vec3 stormLocalAvoid(StormCollision& terrain,float4& heading,
        uint64_t tick,uint member,vec3 pos,vec3 forward,vec3 desired,float cap) {
    float speed=length(desired);
    if(speed<.00001f)return vec3(0.f);
    auto velocityDir=desired*(1.f/speed);
    float reach=fminf(2.f,fmaxf(.25f,speed*speed/36.f+.1f));
    // Test the previous heading first. A blocked heading always rescans immediately.
    bool reuse=((uint(tick)^(member>>5u))&1u)!=0u;
    auto side=unit(cross(velocityDir,fabsf(velocityDir.y)<.9f?vec3(0,1,0):vec3(1,0,0)),vec3(1,0,0));
    auto up=unit(cross(side,velocityDir),vec3(0,1,0));
    vec3 options[]={velocityDir,velocityDir+up,velocityDir-up,velocityDir+side,velocityDir-side,side,side*(-1.f),vec3(heading)};
    vec3 best(0.f);
    float bestClear=0.f,bestScore=-100.f;
    for(unsigned scanIndex=0;scanIndex<8;scanIndex++){
        uint i=scanIndex==0u?7u:scanIndex-1u;
        auto candidate=unit(options[i],vec3(0.f));
        if(length(candidate)<.5f)continue;
        float clear=pathClearance(terrain,pos,candidate,reach);
        if(clear<.25f)continue;
        if(i==7u&&reuse&&clear>=reach){best=candidate;bestClear=clear;break;}
        if(i==0u&&clear>=reach){best=candidate;bestClear=clear;break;}
        float score=cmiDetourScore(member,i,clear,reach,candidate,forward,vec3(heading));
        if(score>bestScore+.025f){best=candidate;bestClear=clear;bestScore=score;}
    }
    heading=best.row(heading.w);
    float allowed=fminf(fminf(speed,cap),sqrtf(36.f*fmaxf(0.f,bestClear-.1f)));
    return best*allowed;
}

__device__ NavigationResult navigateStorm(StormCollision& terrain,StormRoute& path,uint32_t* searches,
        uint64_t tick,unsigned member,vec3 pos,vec3 goal,vec3 desired,float cap,uint kind=CMI_NAV_GATHER,bool coastUnknown=false,bool clearSegment=false) {
    bool returning=kind==CMI_NAV_RETURN||kind==CMI_NAV_OUTER;
    float remaining=length(goal-pos);
    auto forward=unit(goal-pos,vec3(0.f));
    auto direct=clearSegment?CorridorFree:pathSegment(terrain,pos,pos+forward*fminf(2.f,remaining));
    if(coastUnknown&&direct==CorridorUnknown)return {desired,false,false,true};
    if(direct==CorridorFree){
        cancelStormSearch(searches,kind,member);
        // A short clear corridor can end at the same wall. Keep a usable detour.
        if(remaining<=2.f||!returning||path.next>=path.count)path.count=0;
        path.blockedSeconds=0.f;path.searched=false;path.noRoute=0u;
        path.heading.w=0.f;
        return {desired,false,false,false};
    }
    // A moving shell changes the footprint every tick. Geode searches keep
    // their cooldown, while the direct corridor and saved route are still checked live.
    if(length(goal-vec3(path.goal))>2.f){
        path.count=0;path.searched=false;path.noRoute=0u;
        if(returning){path.retryAt=0;}
    }else if(kind!=CMI_NAV_GEODE&&path.searched&&path.count==0u&&path.revision!=terrain.terrain.revision){
        if(__float_as_uint(path.goal.w)!=terrain.footprint(vec3(path.origin),path.origin.w)){
            path.searched=false;path.noRoute=0u;
            path.retryAt=0;
        }
        path.revision=terrain.terrain.revision;
    }
    uint hintKey=0u;
    if(returning&&direct==CorridorBlocked){
        hintKey=cmiHintKey(pos,forward,terrain.bodyScale,uint(terrain.terrain.revision),uint(tick));
        if(path.next>=path.count&&path.blockedSeconds<.25f){
            uint slot=CMI_NAV_HINTS+(hintKey&4095u);
            uint word=atomicAdd(searches+slot,0u);
            if(((word^hintKey)&0xffff8000u)==0u){
                vec3 delta=cmiHintDelta(word,pos);
                float span=length(delta);
                if(span>.4f&&pathSegment(terrain,pos,pos+delta)==CorridorFree){
                    path.blockedSeconds+=.05f;
                    float speed=fminf(cap,sqrtf(36.f*(span-.15f)));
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
        if(path.next>=path.count&&path.blockedSeconds>=delay&&tick>=path.retryAt
            &&requestStormSearch(searches,kind,member)){
            uint previousFailures=returning?path.noRoute:0u;
            findStormRoute(terrain,path,pos,goal,1.f);
            if(returning&&path.count==0u)findStormRoute(terrain,path,pos,goal,2.f);
            path.noRoute=path.noRoute!=0u?(previousFailures<3u?previousFailures+1u:3u):0u;
            path.retryAt=tick+cmiRetryTicks(path.noRoute);
        }
    }else{
        path.blockedSeconds=0.f;
        path.searched=false;path.noRoute=0u;
    }
    bool reached=false;
    uint probeEnd=path.count;
    if(path.next>0u&&path.next<path.count&&((uint(tick)^(member>>5u))&1u)!=0u)probeEnd=path.next+1u;
    for(unsigned i=probeEnd;i>path.next;i--){
        auto target=vec3(path.origin)+routeCell(path.waypoints[i-1])*path.origin.w;
        auto delta=target-pos;
        float distance=length(delta);
        if(pathSegment(terrain,pos,target)!=CorridorFree){
            if(probeEnd<path.count){probeEnd=path.count;i=probeEnd+1u;}
            continue;
        }
        if(distance<=.3f){path.next=i;reached=true;break;}
        path.next=i-1;
        if(hintKey!=0u){
            uint word=cmiHintPack(hintKey,pos,target);
            if(word!=0u)atomicExch(searches+CMI_NAV_HINTS+(hintKey&4095u),word);
        }
        float speed=fminf(cap,sqrtf(36.f*fmaxf(0.f,distance-.15f)));
        return {delta*(speed/distance),true,true,false};
    }
    if(!reached&&path.next<path.count){
        path.count=0;path.searched=false;path.noRoute=0u;
        if(kind!=CMI_NAV_GEODE)path.retryAt=0;
    }
    vec3 localVelocity=stormLocalAvoid(terrain,path.heading,tick,member,pos,forward,desired,cap);
    return {localVelocity,true,direct==CorridorBlocked,direct==CorridorUnknown};
}

__device__ float escapeDistance(StormCollision& terrain,vec3 origin,vec3 direction,float limit) {
    int steps=int(ceilf(limit*4.f));
    for(int i=1;i<=steps;i++){
        float distance=fminf(float(i)*.25f,limit);
        auto result=bodyTerrain(terrain,origin+direction*distance);
        if(result==CorridorUnknown)return 0.f;
        if(result==CorridorFree)return distance;
    }
    return 0.f;
}
__device__ __noinline__ bool escapeStormBody(StormCollision& terrain,vec3& origin,vec3& velocity) {
    auto lo=StormCollision::block(origin+vec3(-.17499f,.00001f,-.17499f));
    auto hi=StormCollision::block(origin+vec3(.17499f,.59999f,.17499f));
    float limits[6]{};
    for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++){
        auto block=make_int3(x,y,z);
        int page=terrain.lookup(StormCollision::section(block));
        if(page==-1)return false;
        if(!terrain.solid(block,page))continue;
        limits[0]=fmaxf(limits[0],origin.x+.175f-float(x)+.00002f);
        limits[1]=fmaxf(limits[1],float(x+1)-origin.x+.175f+.00002f);
        limits[2]=fmaxf(limits[2],origin.y+.6f-float(y)+.00002f);
        limits[3]=fmaxf(limits[3],float(y+1)-origin.y+.00002f);
        limits[4]=fmaxf(limits[4],origin.z+.175f-float(z)+.00002f);
        limits[5]=fmaxf(limits[5],float(z+1)-origin.z+.175f+.00002f);
    }
    vec3 best(0.f);
    float nearest=33.f;
    for(int i=0;i<6;i++){
        float sign=(i&1)==0?-1.f:1.f;
        vec3 direction=i<2?vec3(sign,0,0):i<4?vec3(0,sign,0):vec3(0,0,sign);
        float distance=escapeDistance(terrain,origin,direction,limits[i]);
        if(distance>0.f&&distance<nearest){nearest=distance;best=direction;}
    }
    for(float limit=8.f;limit<=32.f&&nearest>32.f;limit*=2.f){
        for(int i=0;i<27;i++){
            if(i==13)continue;
            auto direction=unit(vec3(float(i%3-1),float((i/3)%3-1),float(i/9-1)),vec3(0.f));
            float distance=escapeDistance(terrain,origin,direction,limit);
            if(distance>0.f&&distance<nearest){nearest=distance;best=direction;}
        }
    }
    if(nearest>32.f||bodyTerrain(terrain,origin+best*nearest)!=CorridorFree)return false;
    origin=origin+best*nearest;
    velocity=velocity-best*fminf(0.f,dot(velocity,best));
    return true;
}
