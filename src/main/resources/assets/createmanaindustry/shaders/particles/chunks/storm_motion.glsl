// Included in update.comp; shares its declared simulation state.
    bool cmiPlanSteering = false;
    // ---- storm swarm steering ------------------------------------------------
    // Typhoon: world-frame SERVO onto each member's circulating home
    // point on one of 6 trailing log-spiral arms (shared cmiTyphoonHome:
    // eyewall ascent -> outflow deck -> edge sink -> inflow, rigid co-rotation,
    // funnel-shaped outflow deck). The center is the SERVER-CHASED
    // anchor (header 19) — no per-member wander. Equilibrium == the analytic
    // spawn state in emit.comp (the SAME shared function), so late joiners
    // start settled and the pattern phase is identical on every client.
    // Omega and the phases are CLIENT-DERIVED, not wire state: the spin rate
    // is SPIN_K / R_now (the fringe tangential speed holds at 0.85 * the
    // member speed cap at every size), and the rotation/conveyor PHASES are
    // CPU-side growth-law integrals — never rate * timeSec, whose
    // radius-dependent coefficient would teleport the pattern (and collapse
    // the whole storm onto the center) whenever the radius moves.
    // Only WORLD-frame acceleration leaves this block: the collision sweep
    // below still owns the final position move.
    float cmiStormFrameCap=max(stormA.w,.5);
    uint cmiManaRing=0u,cmiManaPhase=0u;
    bool cmiCarryingGeode=false;
    bool cmiGeodeChaseCapture=false,cmiGeodeStorage=false,cmiGeodeTracking=false;
    bool cmiShaftReturning=false;
    bool cmiWaveReleased=false;
    uint cmiFreeReturn=0u;
    bool cmiShaftHandoff=false;
    float cmiGeodeCarryBlend=0.;
    bool cmiGeodeReleased=false;
    vec3 cmiCarryingSeat=vec3(0),cmiCarryingVelocity=vec3(0);
    vec3 cmiManaTarget=vec3(0),cmiManaReference=vec3(0),cmiManaAxis=vec3(0);
#ifdef CMI_RING_REPORT
    vec3 cmiManaPrior=vel;
#endif
    bool cmiDomeFollowing=false,cmiDomeGatherSampleValid=false;vec3 cmiDomeFollowingPoint=vec3(0),cmiDomePoseTangent=vel;
    if (!corpse && stormA.x > 0.5) {
        // ----- typhoon: world-frame servo onto the circulating arm home point
        vec3 anchor = emitters.u[hb + 19u].xyz;
        float ordinaryCap=max(stormA.w,.5);
        float spMaxV = cmiAttackSpeed(p0.w,uTimeSec,ordinaryCap);
        if(uStarfallEnabled){uint a=cmiStarAssignment(p0.w),member=cmiStarMember(p0.w);bool returning=a==0u&&member<131072u&&(CMI_STATE(starStateRead,member*2u+1u)&255u)>=6u;
            if(a!=0u&&cmiHelix(cmiStarBase(cmiStarSlot(a)))&&cmiStarPhase(a,uTimeSec)==6.)returning=true;
            if(returning)spMaxV=max(spMaxV,length(vel)-24.*uDt);
        }cmiStormFrameCap=spMaxV;
        // Shared home-point function (chunks/allay_pose.glsl) — the SAME
        // function emit.comp spawns with, so the two call sites cannot
        // diverge and the spawn state IS this servo's equilibrium. The
        // rotation/conveyor phases arrive as CPU-side growth-law integrals
        // (AllayStormRuntime) — never rate * timeSec, which would teleport
        // the pattern whenever the growing radius moves.
        vec3 target;
        vec3 vT;
        if(cmiOuterFlight){uint at=uStormOuterData+cmiOuterMember*4u;target=vec3(uintBitsToFloat(cmiStarWord(at+1u)),uintBitsToFloat(cmiStarWord(at+2u)),uintBitsToFloat(cmiStarWord(at+3u)));vT=vec3(0);}
        else cmiTyphoonHome(p3.z, max(stormA.y, 2.0), uStormOmegaNow, uStormRotPhase,
                uStormConvPhase, uStormConvRate, ordinaryCap, anchor, target, vT);
        // target/vT hold the ordinary snapshot. Attack out parameters are
        // separate and replace it ONLY for an engaged member; released members
        // retain it without keeping a second pair of vectors live in the kernel.
        bool domeHandoff=false;float handoffAge=0.;

        // ---- wave squad override (server brain, event-driven) --------------
        // First matching slot claims the member (deterministic dedupe across
        // clients and against the server's Java re-derivation). Engagement is
        // STATELESS: the per-member roll staggers the launch inside the wave
        // window, and the single pass ends on contact (position-derived) or
        // the window deadline — after which the member simply falls back to
        // its typhoon home point. One approach per member, never re-engaging.
        bool waveEngaged = false;
        bool columnEngaged=false;uint columnPhase=0u;float columnMarker=0.;
        // One approach per member per wave. The stateless contact test is
        // REVERSIBLE — a member that turned home re-crosses the contact
        // radius within a frame or two and the hash test re-engages it,
        // ping-ponging between "pursue" and "home" on the shell until the
        // window ends (the reported in-place jitter). The FIRST contact
        // frame therefore latches MEMBER_LATCH_BIT into p0.w (survives pool
        // compaction; cleared only by a new storm generation killing the
        // pool), and a latched member never engages again.
        if(uStarfallEnabled&&!cmiOuterFlight){
            // Only a claimed member may replace its typhoon home servo. Do not
            // alias that home with an out parameter: a rejected attack must
            // preserve both the home position and its orbital feed-forward velocity.
            uint phase=0u;vec3 attackTarget,attackVelocity;
            uint assignment=cmiStarAssignment(p0.w);
            if(cmiColumnAssignment(assignment)){
                if(cmiColumnConsumeRecovery(assignment,pos,vel)){cmiHistorySource=0xffffffffu;uint arc=328128u+((cmiStarSlot(assignment)-4u)*64u+cmiStarRank(assignment))*CMI_COLUMN_ARC_WORDS;phase=CMI_STATE(starStateWrite,arc+43u);if(phase==0u)phase=1u;attackTarget=pos;attackVelocity=vec3(0);columnMarker=0.;waveEngaged=true;p0.xyz=pos;}
                else waveEngaged=cmiColumnSteer(assignment,pos,vel,target,vT,attackTarget,attackVelocity,phase,columnMarker);
                columnEngaged=waveEngaged;columnPhase=phase;
                roll=columnMarker;
            }else{
                uint member=cmiStarMember(p0.w);
                bool ended=assignment!=0u&&member<131072u
                    &&CMI_STATE(starStateRead,member*2u)==uint(cmiStarVec(cmiStarBase(cmiStarSlot(assignment))).x+.5)
                    &&(CMI_STATE(starStateRead,member*2u+1u)&255u)>=6u;
                // Finished members must not sample an active slot's route again.
                if(ended){phase=6u;if(cmiHelix(cmiStarBase(cmiStarSlot(assignment))))spMaxV=ordinaryCap;}
                else waveEngaged=cmiStarSteering(p0.w,p3.z,pos,target,spMaxV,attackTarget,attackVelocity,phase);
            }
            if(assignment!=0u){
                uint slot=cmiStarSlot(assignment),b=cmiStarBase(slot);
                if(cmiHelix(b)||cmiDome(b))roll=0.;
                if(phase==6u){uint rank=cmiColumnAssignment(assignment)?cmiStarRank(assignment):cmiMajorRank(assignment);atomicOr(CMI_STATE(starStateWrite,CMI_COMPLETIONS+cmiCompletionOffset(slot)+rank/32u),1u<<(rank&31u));}
            }
            if(waveEngaged){target=attackTarget;vT=attackVelocity;}
            uint member=cmiStarMember(p0.w);
            if(member<131072u){
                uint a=assignment,oldId=CMI_STATE(starStateRead,member*2u),oldFlags=CMI_STATE(starStateRead,member*2u+1u),oldPhase=oldFlags&255u;
                uint id=a==0u?0u:uint(cmiStarVec(cmiStarBase(cmiStarSlot(a))).x+.5);
                bool wasDome=(oldFlags&0x100u)!=0u;
                bool ownsDome=a!=0u&&!cmiColumnAssignment(a)&&cmiDome(cmiStarBase(cmiStarSlot(a)));
                if(!cmiColumnAssignment(a)&&id!=0u&&oldId==id)phase=max(phase,oldPhase);
                if(a==0u&&oldId!=0u&&oldPhase>=1u){id=oldId;phase=distance(pos,target)<2.?7u:6u;}
                bool releasedDome=!waveEngaged&&(ownsDome||(a==0u&&wasDome));
                if(releasedDome){
                    spMaxV=ordinaryCap;roll=0.;
                    if(phase>=6u&&(oldFlags&0x200u)==0u){
                        // Finish the velocity handoff even when already inside
                        // the home radius; phase 7 owns the later pose-fade clock.
                        phase=6u;
                        handoffAge=oldId==id&&oldPhase==6u?uintBitsToFloat(CMI_STATE(starStateRead,CMI_GATHER_BLOCKED+member)):0.;
                        domeHandoff=handoffAge<.5;
                        CMI_STATE(starStateWrite,CMI_GATHER_BLOCKED+member)=floatBitsToUint(min(.5,handoffAge+uDt));
                    }
                    if(oldPhase!=phase)CMI_STATE(starStateWrite,CMI_GATHER_STREAK+member)=0u;
                }
                cmiWaveReleased=phase>=6u&&(oldId!=id||oldPhase<6u);
                // Bit 8 records lifecycle provenance, never display-cache validity.
                uint kind=(ownsDome||(a==0u&&wasDome))?0x100u:0u;
                if(releasedDome&&((oldFlags&0x200u)!=0u||phase==7u||handoffAge+uDt>=.5))kind|=0x200u;
                CMI_STATE(starStateWrite,member*2u)=id;
                CMI_STATE(starStateWrite,member*2u+1u)=phase|kind|((phase==4u&&id==oldId)?(oldFlags&(CMI_DOME_INSIDE_BOUND|0x20000000u)):0u);
            }
        }else {
        if (!cmiOuterFlight&&(uint(p0.w + 0.5) & MEMBER_LATCH_BIT) == 0u) {
        for (uint k = 0u; k < 4u && !waveEngaged; k++) {
            vec4 wt = uWaveTarget[k];
            if (wt.w < 0.5)
                continue; // slot inactive (waveId 0)
            vec4 w = uWave[k];
            if (uTimeSec < w.z || uTimeSec > w.w)
                continue; // outside the wave window
            if (!cmiStormWaveMember(p3.z, w.x, w.y))
                continue;
            float go = w.z + cmiStormWaveGo(p3.z, w.x)
                    * min(STORM_WAVE_STAGGER, (w.w - w.z) * 0.6);
            if (uTimeSec < go)
                continue; // not this member's turn yet
            if (distance(pos, wt.xyz) < STORM_WAVE_CONTACT_R) {
                waveContactLatched = true;
                break; // contacted: latch the pass as done, stay home
            }
            waveEngaged = true;
            cmiStormWavePursuit(k, pos, wt.xyz, spMaxV, target, vT);
        }
        }

        }
        // separation + player repulsion, world space.
        // Same visit budget as the boids sweep had.
        uint domeAssignment=uStarfallEnabled?cmiStarAssignment(p0.w):0u;
        bool domeMember=waveEngaged&&domeAssignment!=0u&&cmiDome(cmiStarBase(cmiStarSlot(domeAssignment)));
        bool domeFlow=domeMember&&cmiStarPhase(domeAssignment,uTimeSec)==4.;
        bool domeGather=domeMember&&!domeFlow;
        if(waveEngaged&&!domeGather&&uStarfallEnabled){uint member=cmiStarMember(p0.w);if(member<131072u&&CMI_STATE(starStateWrite,cmiNavigationExtra(member))!=0u)cmiNavigationCancel(member);}
#ifdef CMI_RING_REPORT
        if(!cmiOuterFlight)cmiManaRing=cmiRingSample(cmiOuterMember,cmiManaTarget,cmiManaReference,cmiManaAxis,cmiManaPhase);
#pragma cmi_include chunks/storm_shaft_return.glsl
#endif
        if(domeGather){cmiDomeGatherSampleValid=true;cmiDomeFollowingPoint=target;cmiDomePoseTangent=vT;}
        vec3 domePreviousPoint=pos,domePreviousVelocity=vel;
        if(domeFlow)cmiDomeSampleOffset(domeAssignment,-uDt,domePreviousPoint,domePreviousVelocity);
        // Certified channels already separate members of this attack. The
        // ordinary grid remains the sole runtime fallback for actual deviations,
        // moving terrain, other attacks and ordinary returning storm members.
        float separationRadius=STORM_SEP_R;if(waveEngaged&&uStarfallEnabled){uint a=cmiStarAssignment(p0.w);if(cmiHelix(cmiStarBase(cmiStarSlot(a)))||cmiDome(cmiStarBase(cmiStarSlot(a))))separationRadius=domeMember?.45:1.4;}
        cmiSpatialAnalytic=domeMember&&(domeFlow||(CMI_STATE(starStateWrite,cmiStarMember(p0.w)*2u+1u)&0x40000000u)!=0u);
        cmiSpatialDesired=cmiSpatialAnalytic?vec3(0):vT;
        uint queryMember=cmiStarMember(p0.w),queryPhase=uStarfallEnabled&&queryMember<131072u?CMI_STATE(starStateWrite,queryMember*2u+1u)&255u:0u;
        uint queryAttack=uStarfallEnabled&&queryMember<131072u?CMI_STATE(starStateWrite,queryMember*2u):0u;
        vec3 sepW=cmiSpatialAnalytic||cmiShaftReturning||cmiOuterFlight?vec3(0):cmiSpatialPreference(queryMember,pos,vel,floatBitsToUint(p3.z),floatBitsToUint(p3.w),queryAttack,queryPhase);
        sepW *= STORM_W_SEP;
        vec3 repW = vec3(0.0);
        // every synced player repels (all-client-consistent force set).
        // Squared-distance gate: the sqrt and the normalize
        // divides run only for members actually inside player reach.
        // Engaged divers SKIP the repulsion entirely — they must reach their
        // target (separation above still keeps the swarm off itself).
        if(!waveEngaged&&!cmiShaftReturning)repW=cmiPlayerRepel(pos,STORM_PLAYER_R,STORM_PLAYER_W);
        // whisker cone bends the engaged steering around obstacles (player
        // roofs/walls) instead of stalling against them
        if (waveEngaged && !columnEngaged && !domeGather && !(uStarfallEnabled&&cmiHelix(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w)))) ) && (uCollisionOn == 1||cmiStormVoxel) && !(uStarfallEnabled&&(cmiHelix(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w))))||cmiDome(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w)))))&&cmiStarPhase(cmiStarAssignment(p0.w),uTimeSec)==4.)) {
            vec3 toT = target - pos;
            float dT = length(toT);
            if (dT > 1e-4) {
                vec3 adj = cmiStormWhisker(pos, toT / dT);
                target = pos + adj * dT;
                vT = adj * min(spMaxV, dT * 4.0);
            }
        }

        // servo onto the co-rotating home point, plus the world-space terms,
        // hand ONE acceleration to the integrator
        vec3 aW = (target - pos) * STORM_VORTEX_K + (vT - vel) * STORM_VORTEX_C + sepW + repW;
        if(domeFlow){
            uint member=cmiStarMember(p0.w),a=cmiStarAssignment(p0.w),b=cmiStarBase(cmiStarSlot(a));
            uint joinRank=cmiStarSlot(a)*12288u+cmiMajorRank(a),j=CMI_DOME_JOIN+joinRank*8u,id=uint(cmiStarVec(b).x+.5);
            bool fresh=CMI_STATE(starStateRead,j)!=id;vec3 offset=vec3(0),delta=vec3(0);float started,initialSpeed;
            if(fresh){offset=pos-domePreviousPoint;delta=vel-domePreviousVelocity;started=cmiDomeElapsed(b,uTimeSec)-uDt;initialSpeed=length(vel);}
            else{
                offset=vec3(uintBitsToFloat(CMI_STATE(starStateRead,j+1u)),uintBitsToFloat(CMI_STATE(starStateRead,j+2u)),uintBitsToFloat(CMI_STATE(starStateRead,j+3u)));
                delta=vec3(uintBitsToFloat(CMI_STATE(starStateRead,j+4u)),uintBitsToFloat(CMI_STATE(starStateRead,CMI_DOME_JOIN_DELTA_Y+joinRank)),uintBitsToFloat(CMI_STATE(starStateRead,j+5u)));
                initialSpeed=uintBitsToFloat(CMI_STATE(starStateRead,j+6u));started=uintBitsToFloat(CMI_STATE(starStateRead,j+7u));
            }
            CMI_STATE(starStateWrite,j)=id;
            for(uint k=0u;k<3u;k++)CMI_STATE(starStateWrite,j+1u+k)=floatBitsToUint(offset[k]);
            CMI_STATE(starStateWrite,j+4u)=floatBitsToUint(delta.x);CMI_STATE(starStateWrite,j+5u)=floatBitsToUint(delta.z);
            CMI_STATE(starStateWrite,CMI_DOME_JOIN_DELTA_Y+joinRank)=floatBitsToUint(delta.y);
            CMI_STATE(starStateWrite,j+6u)=floatBitsToUint(initialSpeed);CMI_STATE(starStateWrite,j+7u)=floatBitsToUint(started);
            float age=clamp(cmiDomeElapsed(b,uTimeSec)-started,0.,1.),previousAge=clamp(age-uDt,0.,1.);
            float h=1.-age*age*age*(10.-15.*age+6.*age*age),g=age-age*age*age*(6.-8.*age+3.*age*age);
            float ph=1.-previousAge*previousAge*previousAge*(10.-15.*previousAge+6.*previousAge*previousAge),pg=previousAge-previousAge*previousAge*previousAge*(6.-8.*previousAge+3.*previousAge*previousAge);
            target+=offset*h+delta*g;domePreviousPoint+=offset*ph+delta*pg;
            vT+=offset*(-30.*age*age+60.*age*age*age-30.*age*age*age*age)+delta*(1.-18.*age*age+32.*age*age*age-15.*age*age*age*age);
            cmiDomeFollowing=true;
            cmiDomeFollowingPoint=target;cmiDomePoseTangent=vT;
            // Reference displacement is feed-forward, not a position snap. The
            // bounded servo removes accumulated integration error without chasing
            // the reference faster than six metres per second.
            vec3 error=domePreviousPoint-pos;float errorLength=length(error);
            vec3 correction=errorLength>.000001?error*min(6.,.6/errorLength):vec3(0);
            bool referenceEnded=cmiDomeElapsed(b,uTimeSec)-(cmiStarVec(b+4u).z-cmiStarVec(b+4u).x)>=cmiDomeRecord(a).z;
            vec3 desired=(referenceEnded?vT:(target-domePreviousPoint)/max(uDt,.0001))+correction;
            float currentSpeed=length(vel),u=clamp(age/.5,0.,1.),speedGoal=mix(initialSpeed,6.,u*u*u*(10.-15.*u+6.*u*u));
            spMaxV=cmiDomeMotionLimit(4u,age,initialSpeed);
            float nextSpeed=clamp(min(speedGoal,length(desired)),max(0.,currentSpeed-18.*uDt),currentSpeed+18.*uDt);
            vec3 direction=length(desired)>.000001?normalize(desired):normalize(vT);
            if(currentSpeed>.0001&&nextSpeed>.0001){float cosine=clamp((currentSpeed*currentSpeed+nextSpeed*nextSpeed-324.*uDt*uDt)/(2.*currentSpeed*nextSpeed),-1.,1.);float rate=min(3.141592654,acos(cosine)/max(uDt,.0001));direction=cmiDomeTurn(vel/currentSpeed,direction,uDt,.0001,rate);}
            vel=direction*nextSpeed;
        }else if(domeGather){
            // Predictively intercept a closed 3-D streamline; once close,
            // integrate its displacement instead of chasing its moving point.
            uint a=cmiStarAssignment(p0.w),b=cmiStarBase(cmiStarSlot(a));
            cmiDomePathIdentity(a,cmiStarMember(p0.w));
            vec3 previous,previousVelocity;cmiDomeSampleOffset(a,-uDt,previous,previousVelocity);
            vec3 error=previous-pos,desired;float errorLength=length(error);
            vec3 following=cmiGatherFollowing(pos,previous,(target-previous)/max(uDt,.0001));
            desired=following;
            if(errorLength>1.){
                vec4 ring=cmiDomeRing(a);vec3 center=cmiDomeCenter(b,uTimeSec)+vec3(0,ring.y-.3,0);
                float lo=0.,hi=(distance(pos,center)+ring.x+.6)/CMI_STORM_INTERCEPT+.1;
                for(int k=0;k<10;k++){float mid=(lo+hi)*.5;vec3 future,motion;cmiDomeSampleOffset(a,mid-uDt,future,motion);if(distance(pos,future)>CMI_STORM_INTERCEPT*mid)lo=mid;else hi=mid;}
                vec3 future,motion;cmiDomeSampleOffset(a,max(hi,uDt)-uDt,future,motion);
                float transition=max(2.,1.+dot(vel-previousVelocity,vel-previousVelocity)/36.);
                desired=mix(following,(future-pos)/max(hi,uDt),smoothstep(1.,transition,errorLength));
            }
            // Avoidance is applied AFTER interception; do not reconstruct the
            // original straight path after choosing a traversable corridor.
            if(cmiStormVoxel){desired=cmiNavigationSteer(cmiStarMember(p0.w),pos,target,desired,CMI_STORM_INTERCEPT);cmiDomeNavigationClipped=cmiNavigationKnownBlocked;cmiDomeNavigationUnknown=cmiNavigationCoverageUnknown;}
            vel=cmiGatherVelocity(vel,desired,CMI_STORM_INTERCEPT,uDt);
        }else if(waveEngaged&&uStarfallEnabled&&cmiHelix(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w))))&&cmiStarPhase(cmiStarAssignment(p0.w),uTimeSec)==1.){
            uint a=cmiStarAssignment(p0.w),b=cmiStarBase(cmiStarSlot(a));vec3 previous=target-vT*uDt,previousVelocity=vT;
            if(cmiHelixHasReference(b))cmiHelixGatherSample(a,uTimeSec-uDt,previous,previousVelocity);
            vec3 following=cmiGatherFollowing(pos,previous,vT),error=previous-pos;
            float transition=max(2.,1.+dot(vel-previousVelocity,vel-previousVelocity)/36.);
            vec3 desired=mix(following,vT+error*2.,smoothstep(1.,transition,length(error)))+sepW/6.;
            vel=cmiGatherVelocity(vel,desired,12.,uDt);
        }else if(waveEngaged&&uStarfallEnabled&&cmiHelix(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w))))&&cmiStarPhase(cmiStarAssignment(p0.w),uTimeSec)==4.&&cmiHelixHasReference(cmiStarBase(cmiStarSlot(cmiStarAssignment(p0.w))))){
            uint a=cmiStarAssignment(p0.w),member=cmiStarMember(p0.w),b=cmiStarBase(cmiStarSlot(a)),id=uint(cmiStarVec(b).x+.5);
            uint j=CMI_DOME_JOIN+(cmiStarSlot(a)*12288u+cmiMajorRank(a))*8u;
            bool fresh=CMI_STATE(starStateRead,j)!=id;float began=fresh?cmiDomeElapsed(b,uTimeSec)-uDt:uintBitsToFloat(CMI_STATE(starStateRead,j+1u));
            vec3 previous=cmiHelixPoint(a,p3.z,cmiStarTime(b,uTimeSec-uDt),target),offset=pos-previous,delta=vel-cmiHelixVelocity(a,cmiStarTime(b,uTimeSec-uDt));
            if(!fresh){offset=vec3(uintBitsToFloat(CMI_STATE(starStateRead,j+2u)),uintBitsToFloat(CMI_STATE(starStateRead,j+3u)),uintBitsToFloat(CMI_STATE(starStateRead,j+4u)));delta=vec3(uintBitsToFloat(CMI_STATE(starStateRead,j+5u)),uintBitsToFloat(CMI_STATE(starStateRead,j+6u)),uintBitsToFloat(CMI_STATE(starStateRead,j+7u)));}
            CMI_STATE(starStateWrite,j)=id;CMI_STATE(starStateWrite,j+1u)=floatBitsToUint(began);for(uint k=0u;k<3u;k++){CMI_STATE(starStateWrite,j+2u+k)=floatBitsToUint(offset[k]);CMI_STATE(starStateWrite,j+5u+k)=floatBitsToUint(delta[k]);}
            float u=clamp((cmiDomeElapsed(b,uTimeSec)-began)/.5,0.,1.),h=1.-u*u*u*(10.-15.*u+6.*u*u),g=.5*(u-6.*u*u*u+8.*u*u*u*u-3.*u*u*u*u*u);
            vec3 joinTarget=target+offset*h+delta*g;
            vec3 joinVelocity=vT+offset*((-30.*u*u+60.*u*u*u-30.*u*u*u*u)/.5)+delta*(1.-18.*u*u+32.*u*u*u-15.*u*u*u*u);
            vec3 acceleration=(joinTarget-pos)*24.+(joinVelocity-vel)*6.+sepW;
            vel+=acceleration*uDt;
        }else if(columnEngaged)vel=vT;else{
            vec3 candidate=vel+aW*uDt;
            if(domeHandoff){
                float speed=length(candidate);if(speed>spMaxV)candidate*=spMaxV/speed;
                float t=clamp(handoffAge/.5,0.,1.),next=clamp((handoffAge+uDt)/.5,0.,1.);
                float w=t*t*t*(10.-15.*t+6.*t*t),nw=next*next*next*(10.-15.*next+6.*next*next);
                // Incremental quintic blend needs only the last actual velocity.
                // It ends after .5 s regardless of visual pose-cache lifetime.
                candidate=mix(p1.xyz,candidate,clamp((nw-w)/max(1.-w,.000001),0.,1.));
            }
            if(cmiShaftReturning)candidate=vel;
            else if((uStarfallEnabled||cmiFreeReturn!=0u)&&cmiStormVoxel){
                uint member=cmiStarMember(p0.w);
                if(member<131072u){
                    uint actual=CMI_STATE(starStateWrite,member*2u+1u)&255u;
                    uint id=cmiFreeReturn!=0u?cmiFreeReturn:CMI_STATE(starStateWrite,member*2u);
                    bool home=!cmiOuterFlight&&!waveEngaged&&actual==6u&&id!=0u
                        &&(cmiStarWord(201456u+member/32u)&(1u<<(member&31u)))==0u;
                    if(cmiFreeReturn!=0u||home){
                        cmiNavigationReturnIdentity(member,id);
                        vec3 navigated=cmiNavigationSteer(member,pos,target,candidate,ordinaryCap,cmiOuterFlight);
                        candidate=cmiNavigationApplied?cmiGatherVelocity(vel,navigated,ordinaryCap,uDt):navigated;
                    }else if(CMI_STATE(starStateWrite,cmiNavigationExtra(member))!=0u
                          &&CMI_STATE(starStateWrite,cmiNavigationExtra(member))!=3u)cmiNavigationCancel(member);
                }
            }
            vel=candidate;
        }
#ifdef CMI_RING_REPORT
        if(!cmiOuterFlight&&!cmiShaftReturning){
            uint geodeMember=cmiStarMember(p0.w);
            uint stage=CMI_GEODE_STAGE_BASE+min(geodeMember,131071u)*4u;
            uint geodeExtra=cmiNavigationExtra(geodeMember),marker=geodeExtra+7u;
            uint slot=cmiGeodeSlot(geodeMember);
            if(slot!=0u&&uDomePoseStorageEnabled){
                uint at=cmiGeodeSiteAt(slot),seatId=cmiGeodeIdentity(geodeMember),phase=cmiGeodePhaseOf(geodeMember);
                uint assignment=cmiGeodeAssignment(geodeMember),generation=cmiGeodeGeneration(geodeMember);
                uint lane=assignment>>16u, role=(assignment>>11u)&3u;
                bool same=CMI_STATE(starStateRead,cmiNavigationRecord(geodeMember))==seatId
                    &&CMI_STATE(starStateRead,stage+1u)==generation&&(CMI_STATE(starStateRead,stage+3u)&65535u)==lane;
                bool attached=same&&CMI_STATE(starStateRead,marker)==(seatId|0x80000000u);
                if(!same){
                    cmiNavigationCancel(geodeMember);
                    CMI_STATE(starStateWrite,cmiNavigationRecord(geodeMember))=seatId;
                    CMI_STATE(starStateWrite,stage+2u)=floatBitsToUint(length(p1.xz)>.05?atan(-p1.x,p1.z):0.);
                }
                CMI_STATE(starStateWrite,stage+1u)=generation;
                CMI_STATE(starStateWrite,stage+3u)=lane|0x10000000u;
                uint next=same?CMI_STATE(starStateRead,stage):0u;
                bool gather=phase==uint(CMI_RESOURCE_STORM_FORMATION_GATHER);
                uint mode=uint(cmiGeodeRow(at+24u).w);
                bool assembly=gather&&mode==uint(CMI_RESOURCE_STORM_FORMATION_ASSEMBLY);
                bool projected=mode==uint(CMI_RESOURCE_STORM_FORMATION_PROJECTED);
                bool carryPhase=phase==uint(CMI_RESOURCE_STORM_FORMATION_CARRY);
                cmiGeodeStorage=carryPhase&&role==0u;
                bool chase=carryPhase&&!cmiGeodeStorage;
                if(phase==0u&&attached){
                    cmiCarryingGeode=true;cmiCarryingSeat=pos;cmiCarryingVelocity=vec3(0);cmiGeodeCarryBlend=p1.w;
                    CMI_STATE(starStateWrite,stage+3u)=lane|0x80000000u;
                }else if(phase!=0u){
                    vec3 seatCenter;
                    cmiGeodeSeatCenterOf(geodeMember,seatCenter,cmiCarryingVelocity);
                    cmiCarryingSeat=cmiGeodeFeet(seatCenter);
                    bool initial=!same&&role==1u&&(assignment&0x2000u)!=0u;
                    bool approaching=gather&&role==0u||carryPhase;
                    bool entering=false;
                    vec3 target=cmiCarryingSeat,reference=cmiCarryingVelocity;
                    if(gather&&approaching&&!attached)target=cmiGeodeStaticTarget(geodeMember,at,pos,cmiCarryingSeat,next,entering);
                    bool nearSeat=gather&&approaching&&!attached&&!entering
                            &&cmiGeodeCanAttach(pos,cmiManaPrior,cmiCarryingSeat,cmiCarryingVelocity);
                    bool clearSeat=nearSeat&&cmiStormVoxel&&cmiDomePathSegment(pos,cmiCarryingSeat)==0;
                    if(nearSeat&&clearSeat){
                        CmiStormBody body=cmiStormBody(cmiCarryingSeat);
                        attached=body.complete&&!body.occupied;
                    }
                    cmiCarryingGeode=attached||initial;
                    if(cmiCarryingGeode){
                        if(CMI_STATE(starStateWrite,geodeExtra)!=0u)cmiNavigationCancel(geodeMember);
                        CMI_STATE(starStateWrite,cmiNavigationRecord(geodeMember))=seatId;
                        CMI_STATE(starStateWrite,marker)=seatId|0x80000000u;
                        CMI_STATE(starStateWrite,stage+3u)=lane|0x80000000u;
                        vec3 inward=cmiGeodeCenterOf(geodeMember)-cmiCarryingSeat;
                        if(length(inward.xz)>.05)
                            CMI_STATE(starStateWrite,stage+2u)=floatBitsToUint(atan(-inward.x,inward.z));
                        cmiGeodeCarryBlend=initial?1.:min(1.,(same&&CMI_STATE(starStateRead,marker)==(seatId|0x80000000u)?p1.w:0.)+4.*uDt);
                        if(gather||role==2u)cmiGeodeReport(geodeMember);
                    }else if(approaching){
                        cmiNavigationIdentity(geodeMember,seatId,3u);
                        cmiGeodeTracking=true;
                        bool directSeat=false,terminal=false;
                        if(cmiGeodeStorage)target=cmiGeodeStandOff(pos,cmiCarryingSeat);
                        if(chase){
                            vec3 delta=pos-cmiCarryingSeat;
                            terminal=dot(delta,delta)<=1.5625;
                            if((terminal||next<3u)&&cmiStormVoxel&&cmiGeodeInReach(pos,cmiCarryingSeat)){
                                int direct=cmiDomePathSegment(pos,cmiCarryingSeat);
                                directSeat=direct==0;
                                if(directSeat)next=3u;
                                else if(direct==1&&next==0u&&!terminal)next=1u;
                            }
                            if(!terminal&&next>=1u&&next<=2u){
                                vec4 center=cmiGeodeRow(at);
                                vec3 waypoint;
                                if(!cmiSeatDockWaypoint(projected,(assignment>>8u)&7u,cmiGeodeRow(at+12u),lane,next,pos,cmiCarryingSeat,center.xyz,center.w,waypoint)){
                                    next++;
                                    if(next<=2u)cmiSeatDockWaypoint(projected,(assignment>>8u)&7u,cmiGeodeRow(at+12u),lane,next,pos,cmiCarryingSeat,center.xyz,center.w,waypoint);
                                }
                                if(next<=2u){
                                    target=waypoint;
                                    reference=cmiGeodeRow(at+16u).xyz+cross(cmiGeodeRow(at+20u).xyz,waypoint-cmiGeodeRow(at+8u).xyz);
                                    entering=true;
                                }
                            }
                            cmiGeodeChaseCapture=!entering;
                        }
                        float cap=0.;
                        if(terminal&&directSeat){
                            vel=cmiGeodeIntercept(pos,cmiCarryingSeat,cmiCarryingVelocity,uDt);
                        }else{
                            vec3 desired;
                            if(carryPhase||assembly)desired=cmiSeatPursuit(pos,target,reference,entering,cap);
                            else desired=cmiGeodeDesired(pos,target,reference,entering,cap);
                            if(!assembly&&cmiStormVoxel&&(!cmiGeodeStorage||!cmiGeodeInReach(pos,cmiCarryingSeat)))
                                desired=cmiNavigationSteer(geodeMember,pos,target,desired,cap,carryPhase,directSeat);
                            vel=(carryPhase||assembly)?cmiSeatPursuitVelocity(cmiManaPrior,desired,uDt):cmiGeodeVelocity(cmiManaPrior,desired,uDt);
                        }
                        spMaxV=max(cap,length(vel));
                    }else if(CMI_STATE(starStateWrite,geodeExtra)==3u){
                        cmiNavigationCancel(geodeMember);
                    }
                }
                CMI_STATE(starStateWrite,stage)=next;
            }else if(uDomePoseStorageEnabled&&geodeMember<131072u){
                if(CMI_STATE(starStateWrite,geodeExtra)==3u)cmiNavigationCancel(geodeMember);

            }

            if(cmiManaRing!=0u){
                vec3 desired=cmiManaReference+(cmiManaTarget-pos)*4.;
                float speed=length(desired);
                if(speed>8.)desired*=8./speed;
                vel=mix(cmiManaPrior,desired,min(1.,12.*uDt));
                spMaxV=8.;
                cmiSpatialDesired=cmiManaReference;
            }
        }
        if(cmiShaftHandoff){
            uint stage=CMI_GEODE_STAGE_BASE+cmiOuterMember*4u;
            uint state=CMI_STATE(starStateWrite,stage+3u);
            vec3 desired=vel;
            vel=cmiGatherVelocity(cmiManaPrior,desired,spMaxV,uDt);
            if(cmiShaftHandoffDone(vel,desired,spMaxV,uintBitsToFloat(CMI_STATE(starStateWrite,stage+1u))))
                CMI_STATE(starStateWrite,stage+3u)=state&0x30000000u;
            spMaxV=max(spMaxV,length(vel));
        }
#endif
        if(!cmiCarryingGeode&&!cmiShaftReturning&&!cmiShaftHandoff&&!corpse&&uDomePoseStorageEnabled&&cmiOuterMember<131072u
               &&(CMI_STATE(starStateRead,cmiNavigationExtra(cmiOuterMember)+7u)&0x80000000u)!=0u){
            float priorSpeed=length(p1.xyz);
            if(priorSpeed>spMaxV){
                float cap=max(spMaxV,priorSpeed-24.*uDt);
                vec3 correction=vel-p1.xyz;
                float change=length(correction);
                vel=p1.xyz+correction*min(1.,24.*uDt/max(change,.000001));
                cmiGeodeReleased=cap>spMaxV;
                spMaxV=cap;
            }
        }
        cmiPlanSteering=waveEngaged||columnEngaged||domeGather||cmiGeodeTracking;
        cmiStormFrameCap=spMaxV;
        float spdV = length(vel);
        if (spdV > spMaxV)
            vel *= spMaxV / spdV;
    }

    // ---- network correction (storm members, server-synced positions) -------
    // Velocity-only convergence. Keep hit impulses independent of visual history.
    if (!corpse && stormA.x > 0.5) {
        uint memberIdx = (uint(p0.w + 0.5) & MEMBER_IDX_MASK) - 1u;
        // Identity capacity is independent of the shared pool. Minimal bindings
        // are valid when no correction storage has been requested.
        if (memberIdx < min(131072u, uint(correction.c.length()) / 2u)) {
            uint ci = memberIdx * 2u;
            vec4 cA = correction.c[ci];
            vec4 cB = correction.c[ci + 1u];
            float cage = uTimeSec - cA.w;
            if(cage < -52428.8)cage += 104857.6;
            if(cage > 52428.8)cage -= 104857.6;
            if (cB.w > 0.5 && cage >= 0.0) {
                bool hitC = cB.w > 2.5;
                float window = hitC ? 0.25 : 0.8;
                uint assignment=cmiStarAssignment(p0.w);
                if (cage <= window && (hitC||(!cmiPlanSteering&&!cmiShaftReturning&&!cmiShaftHandoff&&cmiManaRing==0u&&!cmiColumnAssignment(assignment)))) {
                    vec3 error=cA.xyz+cB.xyz*min(cage,.4)-pos;
                    float distanceError=length(error);
                    float trust=hitC?1.:cB.w*clamp((.8-cage)/.6,0.,1.);
                    float gain=hitC?24.:12.*clamp((distanceError-.05)/.7,0.,1.);
                    if(!hitC)gain*=min(1.,2./max(distanceError,.001));
                    vec3 delta=error*min(gain*uDt,.5);
                    vec3 direction=delta+(cB.xyz-vel)*min(2.5*uDt,.35);
                    if(!hitC&&cmiStormVoxel&&dot(direction,direction)>.000001){
                        // Probe only the next correction direction. Do not change the sweep's coverage flags.
                        bool missing=cmiStormMissing;
                        cmiStormMissing=false;
                        bool blocked=cmiStormSolid(pos+vec3(0,.3,0)+normalize(direction)*.35);
                        trust*=blocked?.2:(cmiStormMissing?.5:1.);
                        cmiStormMissing=missing;
                    }
                    vel+=trust*delta;
                    vel+=(cB.xyz-vel)*(trust*min(2.5*uDt,.35));
                    // Network correction follows the servo; it must obey the same motion cap.
                    float cap=cmiStormFrameCap,speed=length(vel);
                    if(speed>cap)vel*=cap/speed;
                }
            }
        }
    }

