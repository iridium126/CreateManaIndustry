void sweepStormPartitions(StormTick tick, vec3 before, inout StormStepMember member) {
    if(tick.partitionCount==0)return;
    float scale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    if(resolvePartitionMotion(tick,before,scale,member.position.xyz,member.velocity.xyz))
        member.terrainState|=StormTerrainClipped;
}

vec3 stormSpellMotion(vec3 velocity,float4 traits) {
    if(traits.w>.125f)velocity.y=lerp(velocity.y,traits.w,.2f);
    if(velocity.y<0.f&&(traits.w==.125f||traits.y<1.f))
        velocity.y*=max(.8f,traits.w==.125f?.15f:traits.y);
    return velocity;
}

uint64_t waitingForTerrain() {
    return (uint64_t(1)<<63u)|uint64_t(terrainRevision);
}

void requestStormRecovery(inout StormStepMember member,uint index,inout vec3 velocity,vec3 beforeSweep) {
    if((member.terrainState&(StormCoverageUnknown|StormEmbedded))!=StormEmbedded){
        cancelStormSearch(CMI_NAV_ESCAPE,index);member.recoveryTick=0u;
        return;
    }
    // Granted work runs in a separate dispatch before display or position readback.
    if(member.recoveryTick!=waitingForTerrain()&&requestStormSearch(CMI_NAV_ESCAPE,index))velocity=beforeSweep;
}

bool advanceShaft(inout StormStepMember member,inout StormCollision collision,StormTick tick,uint index,bool release) {
    vec3 position=member.position.xyz,velocity=member.velocity.xyz;
    if(release){
        member.shaftReturn.w=0.f;
        float best=-1.f;
        for(uint k=0;k<tick.shaftCount;k++){
            StormControl shaft=controls[tick.controls-tick.partitionCount-tick.shaftCount+k];
            vec3 mouth=shaft.a.xyz;
            vec3 waypoint=position;
            float space=cmiShaftTarget(position,mouth,shaft.a.w,shaft.b,collision.bodyScale,index,waypoint);
            if(space<0.f||space<=best)continue;
            best=space;
            member.shaftReturn=float4(waypoint,shaft.b.w>0.f&&space==.5f?2.f:1.f);
            member.shaftGuide=0; // xyz local heading, w elapsed time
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
    vec3 leg=cmiShaftLeg(position,member.shaftReturn.xyz,member.shaftReturn.w==2.f);
    if(leg.y==member.shaftReturn.y)member.shaftReturn.w=1.f;
    vec3 desired=cmiShaftDesired(position,leg,tick.speed,cap);
    if(member.shaftReturn.w==2.f)desired.y=0.f;
    // Shaft ascent is local only. Unknown terrain keeps the original ascent velocity.
    vec3 gap=leg-position;
    float distanceToMouth=length(gap);
    vec3 forward=gap/max(distanceToMouth,.000001f);
    if(pathSegment(collision,position,position+forward*min(2.f,distanceToMouth))==CorridorBlocked)
        desired=stormLocalAvoid(collision,member.shaftGuide,tick.tick,index,position,forward,desired,cap);
    vec3 motion=cmiGeodeVelocity(velocity,desired,dt);
    velocity=motion;
    if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
    member.previous=member.position;
    member.terrainState=liveSweep(collision,position,velocity);
    requestStormRecovery(member,index,velocity,motion);
    member.position=float4(position,0.f);member.velocity=float4(velocity,0.f);
    member.spatialSteering=0;
    return true;
}

vec3 shaftTurnVelocity(inout StormStepMember member,vec3 prior,vec3 desired,float cap) {
    vec3 motion=gatherVelocity(prior,desired,cap,dt);
    member.shaftGuide.w+=dt;
    if(cmiShaftHandoffDone(motion,desired,cap,member.shaftGuide.w))member.shaftReturn=0;
    return motion;
}

void stepMember(uint index, StormTick tick, inout StormStepMember member,
        inout StormDomeMember assignment, inout StormRoute route, inout bool partitionSwept) {
    vec3 position=member.position.xyz,velocity=member.velocity.xyz;
    StormCollision collision=(StormCollision)0;
    collision.bodyScale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    if(member.spellTraits.x>0.f)tick.speed*=max(.05f,member.spellTraits.z);
    vec3 separation=hints[index].xyz*(min(6.f,length(velocity))*6.f);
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
        member.terrainState=liveSweep(collision,position,velocity);
        member.position=float4(position,0.f);member.velocity=float4(velocity,member.damageLight);
        member.age+=dt;member.hurt=max(0.f,member.hurt-2.f*dt);
        member.hp=max(-1.f,member.hp-dt);
        return;
    }
    member.age+=dt;member.hurt=max(0.f,member.hurt-2.f*dt);
    member.hp=min(20.f,member.hp+2.f*dt);
    if(member.shaftReturn.w!=0.f&&advanceShaft(member,collision,tick,index,member.shaftReturn.w<0.f))return;
    bool shaftHandoff=member.shaftReturn.w==3.f;
    if(member.outerCycle&&(member.outerState&outerPublished)==0u){
        if((member.outerState&outerArrived)!=0u){
            publishOuterArrival(member,index);
        }else{
            vec3 destination=vec3(member.outerTarget);
            vec3 prior=velocity;
            velocity=velocity+((destination-position)*24.f-velocity*6.f+repelPlayers(position,tick.playerCount))*dt;
            NavigationResult nav=navigateStorm(collision,route,tick.tick,index,position,destination,velocity,tick.speed,CMI_NAV_OUTER,true);
            if(nav.altered)velocity=gatherVelocity(prior,nav.desired,tick.speed,dt);
            float speed=length(velocity);
            if(speed>tick.speed)velocity=velocity*(tick.speed/speed);
            velocity=correctedVelocity(member,tick,position,velocity,tick.speed,false);
            if(shaftHandoff)velocity=shaftTurnVelocity(member,prior,velocity,tick.speed);
            member.previous=member.position;
            vec3 end=position+velocity*dt;
            if(collision.body(position).complete&&collision.body(end).complete){
                vec3 motion=velocity;
                if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
                member.terrainState=liveSweep(collision,position,velocity);
                requestStormRecovery(member,index,velocity,motion);
            }else{
                position=end;
                member.terrainState=StormCoverageUnknown;
            }
            member.position=float4(position,0.f);member.velocity=float4(velocity,0.f);
            member.spatialSteering=float4(0.f,0.f,0.f,0.f);
            if(length(position-destination)<=2.f){
                member.outerState=outerArrived;
                publishOuterArrival(member,index);
            }
            return;
        }
    }
    vec3 target=0,reference=0;
    home(tick,member.seed,target,reference);
    vec3 proposed=velocity+((target-position)*24.f+(reference-velocity)*6.f)*dt;
    bool assigned=assignment.identity==tick.identity&&assignment.kind!=RegionalFormation;
    if(assigned&&assignment.kind==RegionalRing&&assignment.phase!=DomeHome){
        StormColumn ring=columns[columnSlots+assignment.slot];
        if(ring.identity!=tick.identity||ring.id!=assignment.id||!ring.state){
            assignment.kind=RegionalReturn;assignment.phase=DomeReturn;assignment.progressSeconds=0.f;
        }
        else{
            float age=domeElapsed(tick,ring.ringAxisStart.w);
            if(age>=0.f){
                float angle=float(assignment.rank)*.3926990817f-age*.5235987756f;
                vec3 axis=ring.ringAxisStart.xyz,right=ring.ringRight.xyz,travel=ring.ringVelocity.xyz;
                vec3 radial=1.75f*(cos(angle)*right+sin(angle)*cross(axis,right));
                vec3 slot=ring.landingTop.xyz+clamp(domeElapsed(tick,ring.landingTop.w),0.f,.1f)*travel+radial;
                vec3 tangent=travel-.5235987756f*cross(axis,radial);
                vec3 desired=tangent+(slot-position)*4.f;
                velocity=lerp(velocity,desired*(8.f/max(8.f,length(desired))),min(1.f,12.f*dt));
                velocity=velocity*(8.f/max(8.f,length(velocity)));
                member.previous=member.position;
                vec3 motion=velocity;
                if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
                member.terrainState=liveSweep(collision,position,velocity);
                requestStormRecovery(member,index,velocity,motion);
                member.position=float4(position,0.f);member.velocity=float4(velocity,0.f);
                member.spatialSteering=0;
                return;
            }
        }
        if(assignment.kind==RegionalRing)assigned=false;
    }
    if(assigned&&assignment.identity==tick.identity&&assignment.kind==RegionalColumn
        &&assignment.phase==DomeGather){
        StormColumn column=columns[assignment.slot];
        if(column.identity==tick.identity&&column.id==assignment.id&&column.state&&domeElapsed(tick,column.start)<0.f)
            assigned=false;
    }
    bool hasRoute=false;
    StormDome attackData=(StormDome)0;
    bool hasAttack=false;
    StormHelix helixData=(StormHelix)0;
    bool hasHelix=false;
    HelixMemberSample helixPoint=(HelixMemberSample)0;
    DomeSample value=(DomeSample)0;
    NavigationResult navigation=(NavigationResult)0;
    vec3 queryDirection=reference;
    bool queryMotion=true;
    float elapsed=0.f,cap=tick.speed;
    bool ordinary=true;
    if(assigned&&assignment.identity==tick.identity&&assignment.phase!=DomeHome){
        hasRoute=true;
        bool column=assignment.kind==RegionalColumn||assignment.kind==RegionalReturn;
        if(column&&assignment.phase!=DomeReturn){
            if(stepColumn(tick,member,assignment,route,collision,target,reference,partitionSwept)){
                vec3 motion=member.velocity.xyz;
                requestStormRecovery(member,index,motion,velocity);
                member.velocity.xyz=motion;
                member.spatialSteering=float4(0.f,0.f,0.f,0.f);
                return;
            }
            if(assignment.phase!=DomeReturn){
                assignment.phase=DomeReturn;assignment.progressSeconds=0.f;route=(StormRoute)0;
            }
        }
        hasAttack=!column;
        if(hasAttack)attackData=attacks[assignment.slot];
        hasHelix=assignment.kind==RegionalHelix;
        if(hasHelix)helixData=helixes[assignment.slot];
        if(hasAttack)elapsed=domeElapsed(tick,attackData.start);
        if(hasAttack&&(assignment.phase==DomeReleasePending||attackData.id!=assignment.id||attackData.identity!=tick.identity
            ||attackData.kind!=assignment.kind||!attackData.state||elapsed-dt>=attackData.end)){
            if(assignment.phase!=DomeReturn){assignment.phase=DomeReturn;assignment.progressSeconds=0.f;route=(StormRoute)0;}
        }
        if(assignment.phase==DomeReturn){
            if(assignment.progressSeconds==0.f&&tick.shaftCount&&advanceShaft(member,collision,tick,index,true)){
                assignment.progressSeconds=dt;
                return;
            }
            float age=assignment.progressSeconds;
            if(age>=.5f&&length(position-target)<2.f){
                assignment.phase=DomeHome;
                route=(StormRoute)0;
            }else{
                proposed=proposed+(separation+repelPlayers(position,tick.playerCount))*dt;
                ordinary=false;
                if(hasHelix)cap=max(cap,length(velocity)-24.f*dt);
                if(age<.5f&&!hasHelix&&!column){
                    float current=quintic(clamp(age/.5f,0.f,1.f)),next=quintic(clamp((age+dt)/.5f,0.f,1.f));
                    float blend=clamp((next-current)/max(1.f-current,.000001f),0.f,1.f);
                    proposed=velocity*(1.f-blend)+proposed*blend;
                }
                navigation=navigateStorm(collision,route,tick.tick,index,position,target,proposed,cap,CMI_NAV_RETURN);
                proposed=navigation.altered?gatherVelocity(velocity,navigation.desired,cap,dt):navigation.desired;
                assignment.progressSeconds=age+dt;
            }
        }else if(elapsed>=0.f&&hasHelix&&helixData.count){
            ordinary=false;
            float4 local=assignment.helixLocal;
            helixPoint=helixSample(attackData,helixData,unpackHelix(helixData.current),local,elapsed);
            HelixMemberSample previous=helixSample(attackData,helixData,unpackHelix(helixData.previous),local,elapsed-dt);
            queryDirection=helixPoint.velocity;
            if(attackData.state==2u&&elapsed>=attackData.lockedAt){
                proposed=helixAttackVelocity(assignment,elapsed,dt,position,velocity,helixPoint,previous)+separation*dt;
                cap=helixData.cap;
            }else{
                cap=12.f;
                proposed=gatherVelocity(velocity,helixGatherDesired(position,velocity,helixPoint,previous)+separation*(1.f/6.f),cap,dt);
            }
        }else if(elapsed>=0.f&&!hasHelix&&(tick.activity&2u)){
            ordinary=false;
            queryMotion=false;
            value=domeWorldSample(attackData,assignment.rank,elapsed);
            if(attackData.state==2u&&elapsed>=attackData.lockedAt){
                proposed=domeAttackVelocity(attackData,assignment,elapsed,dt,position,velocity,value);
                float age=clamp((elapsed-assignment.joinTime)/.5f,0.f,1.f);
                cap=max(6.f,assignment.joinOffset.w+(6.f-assignment.joinOffset.w)*quintic(age));
            }else{
                cap=8.f;
                vec3 desired=domeGatherDesired(attackData,assignment.rank,elapsed,dt,position,velocity,value);
                navigation=navigateStorm(collision,route,tick.tick,index,position,value.position,desired,cap);
                proposed=gatherVelocity(velocity,navigation.desired,cap,dt);
            }
        }else if(elapsed>=0.f)batches.InterlockedAdd(CMI_RESOURCE_STORM_DOME_UNKNOWN_OFFSET+assignment.slot*4u,1u);
    }else assigned=false;
    if(ordinary)proposed=proposed+(separation+repelPlayers(position,tick.playerCount))*dt;
    vec3 prior=velocity;
    bool releasing=!shaftHandoff&&(member.terrainState&(StormFormationAttached|StormFormationReleased))!=0u&&length(velocity)>cap;
    if(releasing){
        cap=max(cap,length(velocity)-24.f*dt);
        vec3 correction=proposed-velocity;
        proposed=velocity+correction*min(1.f,24.f*dt/max(length(correction),.000001f));
    }
    velocity=proposed;
    float speed=length(velocity);
    if(speed>cap)velocity=velocity*(cap/speed);
    velocity=correctedVelocity(member,tick,position,velocity,cap,!ordinary||shaftHandoff);
    if(shaftHandoff)velocity=shaftTurnVelocity(member,prior,velocity,cap);
    bool interactionTeleport=(member.terrainState&StormInteractionTeleport)!=0u;
    if(member.terrainState&StormInteractionMotion)velocity=member.velocity.xyz;
    member.previous=member.position;
    vec3 motionBeforeSweep=velocity;
    if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
    member.terrainState=liveSweep(collision,position,velocity);
    if(interactionTeleport)member.terrainState|=StormDiscontinuity;
    requestStormRecovery(member,index,velocity,motionBeforeSweep);
    if(resolvePartitionMotion(tick,member.previous.xyz,collision.bodyScale,position,velocity))
        member.terrainState|=StormTerrainClipped;
    partitionSwept=true;
    if(releasing&&length(velocity)>tick.speed)member.terrainState|=StormFormationReleased;
    if(assigned&&hasHelix&&helixData.count&&elapsed>=0.f&&assignment.phase==DomeGather){
        bool feetKnown,headKnown;
        bool feet=collision.occupiedAt(helixPoint.position+vec3(.0001f),feetKnown);
        bool head=collision.occupiedAt(helixPoint.position+vec3(.0001f,.6001f,.0001f),headKnown);
        bool occupied=feet||head;
        bool unknown=!helixData.current.valid||!helixData.terrainReady||!feetKnown||!headKnown
            ||(member.terrainState&StormCoverageUnknown)!=0u;
        vec3 delta=helixPoint.position-vec3(member.previous);
        vec3 forward=unit(delta,vec3(0.f));
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        bool stalled=clipped&&length(delta)>.4f&&dot(position-vec3(member.previous),forward)
            <max(0.f,dot(motionBeforeSweep*dt,forward))*.1f;
        assignment.blockedSeconds=stalled?assignment.blockedSeconds+dt:0.f;
        bool blocked=occupied||assignment.blockedSeconds>=.5f;
        bool ready=!unknown&&!blocked&&(member.terrainState&(StormDiscontinuity|StormEmbedded))==0u
            &&length(position-helixPoint.position)<=.4f&&length(velocity-helixPoint.velocity)<=1.f;
        assignment.streak=ready?min(3u,assignment.streak+1u):0u;
        uint slot=assignment.slot,rank=assignment.rank;
        if(assignment.streak==3u)batches.InterlockedOr(domeBitmapOffset(CMI_RESOURCE_STORM_DOME_READY_OFFSET,slot,rank/32),1u<<(rank&31));
        if(unknown)batches.InterlockedAdd(CMI_RESOURCE_STORM_DOME_UNKNOWN_OFFSET+slot*4u,1u);
        else if(blocked)batches.InterlockedAdd(CMI_RESOURCE_STORM_DOME_BLOCKED_OFFSET+slot*4u,1u);
    }
    if(assigned&&hasAttack&&!hasHelix&&(tick.activity&2u)&&elapsed>=0.f&&assignment.phase==DomeGather){
        uint slot=assignment.slot,rank=assignment.rank,flow=domeFlowsDevice[rank];
        float pause=attackData.paused[flow];
        int status=bodyTerrain(collision,value.position);
        bool unknown=status==CorridorUnknown||(member.terrainState&StormCoverageUnknown)!=0u;
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        float error=length(position-value.position);
        if(!unknown&&status==CorridorBlocked&&isinf(pause))
            InterlockedMin(domePauseBits[slot*domeFlows+flow],asuint(max(0.f,elapsed-dt)));
        if(pause!=assignment.pauseSeen){
            assignment.pauseSeen=pause;assignment.streak=0;assignment.tracked=false;
            assignment.blockedSeconds=assignment.progressSeconds=0.f;
        }
        bool occupied=!unknown&&status==CorridorBlocked;
        assignment.blockedSeconds=occupied&&!isinf(pause)?assignment.blockedSeconds+dt:0.f;
        bool following=assignment.tracked||error<.04f;
        bool ready=following&&!unknown&&!occupied&&(member.terrainState&StormDiscontinuity)==0u
            &&error<=.4f&&length(velocity-value.velocity)<=1.f;
        assignment.tracked=ready&&error<.04f;
        assignment.streak=ready?min(3u,assignment.streak+1u):0u;
        bool noProgress=!unknown&&!navigation.unknown&&error>.4f&&(clipped||navigation.blocked);
        if(noProgress){
            if(assignment.progressSeconds==0.f)assignment.initialError=error;
            assignment.progressSeconds+=dt;
        }else assignment.progressSeconds=0.f;
        bool stuck=assignment.progressSeconds>=.5f&&assignment.initialError-error<.05f&&route.searched&&route.noRoute;
        if(assignment.blockedSeconds>=.5f||stuck)domeComplete(assignment,route);
        else if(assignment.streak==3u)batches.InterlockedOr(domeBitmapOffset(CMI_RESOURCE_STORM_DOME_READY_OFFSET,slot,rank/32),1u<<(rank&31));
        if(unknown)batches.InterlockedAdd(CMI_RESOURCE_STORM_DOME_UNKNOWN_OFFSET+slot*4u,1u);
        else if(occupied)batches.InterlockedAdd(CMI_RESOURCE_STORM_DOME_BLOCKED_OFFSET+slot*4u,1u);
    }
    bool canContact=asuint(tick.targetAfter.w)!=0u
        &&(member.terrainState&(StormCoverageUnknown|StormDiscontinuity|StormEmbedded))==0u;
    if(assigned&&hasHelix&&assignment.phase==DomeAttack&&(member.terrainState&StormDiscontinuity)==0u){
        vec3 displacement=position-vec3(member.previous);
        bool clipped=(member.terrainState&StormTerrainClipped)!=0u;
        bool blocked=(member.terrainState&StormCoverageUnknown)==0u&&helixBlocked(assignment,clipped,dt,
            dot(motionBeforeSweep*dt,helixPoint.axis),dot(displacement,helixPoint.axis));
        if(elapsed>=attackData.end||blocked||dot(position-helixPoint.center,helixPoint.axis)>=helixData.targetArc)
            domeComplete(assignment,route);
        else if(canContact){
            stormContact(assignment.slot,tick,attackData.lockedAt,
                attackData.end,elapsed,dt,vec3(member.previous),position,member.terrainState,cap,attackData,helixData,assignment.rank,assignment.helixLocal,hasHelix);
        }
    }
    if(assigned&&hasAttack&&!hasHelix&&(tick.activity&2u)&&assignment.phase==DomeAttack&&(member.terrainState&StormDiscontinuity)==0u){
        if(canContact){
            stormContact(assignment.slot,tick,attackData.lockedAt,
                attackData.end,elapsed,dt,vec3(member.previous),position,member.terrainState,cap,attackData,helixData,assignment.rank,assignment.helixLocal,hasHelix);
        }
        bool slow=length(position-vec3(member.previous))<.2f*dt;
        bool blocked=(member.terrainState&StormTerrainClipped)!=0u||slow;
        assignment.blockedSeconds=blocked?assignment.blockedSeconds+dt:0.f;
        if(elapsed>=attackData.end||assignment.blockedSeconds>=.5f||domePastExit(attackData,assignment,value,position))
            domeComplete(assignment,route);
    }
    member.position=float4(position,0.f);
    bool carry=assigned&&hasAttack&&assignment.phase==DomeAttack&&nearPlayer(position,tick.playerCount,true);
    member.velocity=float4(velocity,carry?-4.f:0.f);
    member.spatialSteering=float4(queryDirection,queryMotion?cap:0.f);
}


void stepFormation(uint index,StormTick tick,StormFormation body,inout StormDomeMember seat,
        inout StormStepMember member,inout StormRoute route) {
    vec3 position=member.position.xyz,velocity=member.velocity.xyz;
    StormCollision collision=(StormCollision)0;
    collision.bodyScale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    vec3 offset=cmiGeodeOffset(seat.joinOffset.xyz,body.rotation), seatCenter=body.anchor.xyz+offset;
    vec3 seatPoint=cmiGeodeFeet(seatCenter);
    vec3 seatVelocity=body.velocity.xyz+cross(body.angularVelocity.xyz,offset);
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
        vec3 mouth=body.entranceHeight.xyz;
        if(next==0u){
            bool lip=projected&&seat.streak>=2u;
            vec3 entry=lip?cmiGeodeRoutePoint(asuint(seat.joinVelocity.x),mouth):seatPoint;
            target=cmiSeatMouthTarget(position,entry,mouth,projected?0.f:body.entranceHeight.w);
            if(cmiGeodeAtWaypoint(position,vec3(entry.x,mouth.y,entry.z)))next=lip?2u:1u;
            else entering=true;
        }
        if(next>0u){
            target=seatPoint;
            if(next<=seat.streak){
                uint knot=next-1u;
                float4 row=knot<4u?seat.joinVelocity:knot<8u?seat.helixLocal:seat.helixBlocked;
                vec3 waypoint=cmiGeodeRoutePoint(asuint(row[knot&3u]),mouth);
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
            vec3 waypoint;
            uint stage=seat.phase==SeatDockOutside?1u:2u;
            if(!cmiSeatDockWaypoint(projected,seat.rank,body.rotation,uint(seat.joinOffset.w),stage,position,seatPoint,body.centerRadius.xyz,body.centerRadius.w,waypoint)){
                ++seat.phase;
                ++stage;
                if(stage<=2u)cmiSeatDockWaypoint(projected,seat.rank,body.rotation,uint(seat.joinOffset.w),stage,position,seatPoint,body.centerRadius.xyz,body.centerRadius.w,waypoint);
            }
            if(stage<=2u){
                target=waypoint;
                reference=body.velocity.xyz+cross(body.angularVelocity.xyz,waypoint-body.anchor.xyz);
                entering=true;
            }
        }
        float cap;
        vec3 desired;
        if(terminal&&clearSeat){
            velocity=cmiGeodeIntercept(position,seatPoint,seatVelocity,dt);
        }else{
            if(carryPhase||assembly)desired=cmiSeatPursuit(position,target,reference,entering,cap);
            else desired=cmiGeodeDesired(position,target,reference,entering,cap);
            if(!assembly&&(!storage||!cmiGeodeInReach(position,seatPoint)))
                desired=navigateStorm(collision,route,tick.tick,index,position,target,desired,cap,CMI_NAV_GEODE,chase,clearSeat).desired;
            velocity=(carryPhase||assembly)?cmiSeatPursuitVelocity(velocity,desired,dt):cmiGeodeVelocity(velocity,desired,dt);
        }
        vec3 motion=velocity;
        if(member.spellTraits.x>0.f&&!(member.terrainState&StormInteractionMotion))velocity=stormSpellMotion(velocity,member.spellTraits);
        member.terrainState=liveSweep(collision,position,velocity);
        vec3 before=member.previous.xyz;
        vec3 swept=position;
        if(carryPhase&&!entering){
            int partitions=int(tick.partitionCount);uint first=tick.controls-tick.partitionCount;
            if(partitions!=0)swept=cmiPartitionMove(before,position,collision.bodyScale,partitions,first);
            if(storage){
                arrived=(member.terrainState&(StormEmbedded|StormCoverageUnknown))==0u&&cmiGeodeInReach(swept,seatPoint);
            }else attached=(member.terrainState&StormEmbedded)==0u&&cmiGeodeSweptArrival(before,swept,seatPoint,seatVelocity,dt)
                &&bodyTerrain(collision,seatPoint)==CorridorFree&&pathSegment(collision,swept,seatPoint)==CorridorFree
                &&(partitions==0||(length(cmiPartitionMove(swept,seatPoint,collision.bodyScale,partitions,first)-seatPoint)<.0001f
                    &&length(cmiPartitionMove(before,seatPoint,collision.bodyScale,partitions,first)-seatPoint)<.0001f));
        }
        if(!attached)requestStormRecovery(member,index,velocity,motion);
    }
    if(attached){
        seat.inside=false;
        vec3 inward=body.centerRadius.xyz-seatPoint;
        yaw=length(inward.xz)>.05f?atan2(-inward.x,inward.z):wasAttached?member.position.w:atan2(-velocity.x,velocity.z);
        if(initial)member.previous=float4(seatPoint,0.f);
        position=seatPoint;velocity=seatVelocity;member.terrainState=StormFormationAttached;
        if(!wasAttached){
            cancelStormSearch(CMI_NAV_GEODE,index);
            cancelStormSearch(CMI_NAV_ESCAPE,index);
            seat.phase=SeatDockSeat;
        }
        carry=initial?1.f:min(1.f,(wasAttached?member.velocity.w:0.f)+4.f*dt);
        route=(StormRoute)0;
        arrived=gathering||seat.pauseSeen==2.f;
    }
    if(arrived){uint ignored; batches.InterlockedOr(CMI_RESOURCE_STORM_FORMATION_SEATED_OFFSET+(index>>5u)*4u,1u<<(index&31u),ignored);}
    member.position=float4(position,yaw);member.velocity=float4(velocity,carry);
    member.spatialSteering=0;
    member.age+=dt;member.hurt=max(0.f,member.hurt-2.f*dt);member.hp=min(20.f,member.hp+2.f*dt);
}

[numthreads(128,1,1)]
void advanceStorm(uint index:SV_DispatchThreadID) {
    StormTick tick=tickInput[0];
    if(index>=tick.population)return;
    StormStepMember member=members[index];
    if(member.identity!=tick.identity||member.state==StormAbsent||member.state==StormDead
            ||member.birthSequence==tick.sequence)return;
    StormDomeMember assignment=(StormDomeMember)0;
    StormRoute route=(StormRoute)0;
    if(hasRegional) {
        assignment=assignments[index];
        if(assignment.identity==tick.identity)route=routes[index];
    }
    if(assignment.identity==tick.identity&&assignment.kind==RegionalFormation&&assignment.phase!=DomeHome){
        StormFormation body=formations[assignment.slot];
        bool current=body.identity==tick.identity&&body.id==assignment.id&&body.phase!=0;
        bool outerFlight=member.outerCycle&&(member.outerState&outerPublished)==0u;
        bool attached=(member.terrainState&StormFormationAttached)!=0;
        if(current&&body.phase==CMI_RESOURCE_STORM_FORMATION_PAUSED&&attached&&member.state==StormAlive)return;
        bool approaching=(body.phase==CMI_RESOURCE_STORM_FORMATION_GATHER&&assignment.entered&&assignment.pauseSeen==0.f)
            ||body.phase==CMI_RESOURCE_STORM_FORMATION_CARRY;
        assignment.tracked=(tick.activity&CMI_RESOURCE_STORM_FORMATION_WORK)!=0&&current
            &&body.phase!=CMI_RESOURCE_STORM_FORMATION_PAUSED&&(attached||approaching||assignment.inside)
            &&!outerFlight&&member.state==StormAlive;
        if(assignment.tracked){
            // Geodes borrow search slots after the normal advance has finished.
            assignments[index].tracked=true;
            return;
        }
        if(!current){
            assignment.kind=RegionalReturn;assignment.phase=DomeReturn;assignment.progressSeconds=0.f;route=(StormRoute)0;
        }
    }
    vec3 before=member.position.xyz;
    bool partitionSwept=false;
    stepMember(index,tick,member,assignment,route,partitionSwept);
    if(!partitionSwept)sweepStormPartitions(tick,before,member);
    members[index]=member;
    if(assignment.identity==tick.identity) {
        assignments[index]=assignment;
        routes[index]=route;
    }
}

[numthreads(128,1,1)]
void advanceFormations(uint index:SV_DispatchThreadID) {
    StormTick tick=tickInput[0];
    if(index>=tick.population)return;
    StormDomeMember assignment=assignments[index];
    if(assignment.identity!=tick.identity||assignment.kind!=RegionalFormation||!assignment.tracked)return;
    StormStepMember member=members[index];
    StormRoute route=routes[index];
    vec3 before=member.position.xyz;
    stepFormation(index,tick,formations[assignment.slot],assignment,member,route);
    sweepStormPartitions(tick,before,member);
    members[index]=member;
    routes[index]=route;
    assignment.tracked=false;
    assignments[index]=assignment;
}

[numthreads(32,1,1)]
void recoverStormMembers(uint job:SV_DispatchThreadID) {
    uint granted=min(288u,attempts[CMI_NAV_PREVIOUS]);
    if(job>=granted)return;
    uint work=attempts[CMI_NAV_PREVIOUS+1u+job], index=work&CMI_NAV_MEMBER_MASK;
    StormTick tick=tickInput[0];
    if((work>>17u)!=CMI_NAV_ESCAPE||index>=tick.population)return;
    StormStepMember member=members[index];
    if(member.identity!=tick.identity||member.state!=StormAlive
        ||(member.terrainState&(StormCoverageUnknown|StormEmbedded))!=StormEmbedded
        ||member.recoveryTick==waitingForTerrain())return;
    StormCollision collision=(StormCollision)0;
    collision.bodyScale=member.spellTraits.x>0.f?member.spellTraits.x:1.f;
    vec3 position=member.position.xyz,velocity=member.velocity.xyz;
    vec3 before=position;
    if(!escapeStormBody(collision,position,velocity)){
        member.velocity.xyz=0;
        member.recoveryTick=waitingForTerrain();
    }else{
        member.position=member.previous=float4(position,0.f);
        member.velocity=float4(velocity,0.f);
        member.terrainState=StormDiscontinuity;
        member.recoveryTick=tick.tick;
        sweepStormPartitions(tick,before,member);
        member.previous=member.position;
        if(hasRegional&&assignments[index].identity==tick.identity)routes[index]=(StormRoute)0;
    }
    members[index]=member;
}
