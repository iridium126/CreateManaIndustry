if(uDomePoseStorageEnabled&&cmiOuterMember<131072u){
    // Reuse the four seat words after release: event, X, Z, tag/half-Y.
    // Tags 1/8 crew, 2/3 ordinary, 4/5 climbing, 6/7 turning (odd = outer).
    uint m=cmiOuterMember,stage=CMI_GEODE_STAGE_BASE+m*4u;
    uint state=CMI_STATE(starStateRead,stage+3u),tag=state>>28u;
    uint event=CMI_STATE(starStateRead,stage);
    if(!cmiOuterFlight&&(waveEngaged||cmiManaRing!=0u||cmiGeodeSlot(m)!=0u)){
        CMI_STATE(starStateWrite,stage+3u)=cmiManaRing!=0u?0x10000000u:cmiColumnExit?0x08000000u:0u;
    }else{
        bool crew=tag==1u||tag==8u;
        bool outerStart=cmiOuterFlight&&((tag&1u)==0u||tag==1u||event!=cmiOuterCycle);
        bool start=cmiOuterFlight?outerStart:(crew||state==0x08000000u||cmiWaveReleased);
        if(!cmiOuterFlight&&!crew&&(tag&1u)!=0u)state=0u;
        if(start){
            event=cmiOuterFlight?cmiOuterCycle:crew?0xfffffffeu:CMI_STATE(starStateWrite,m*2u);
            state=(2u+uint(cmiOuterFlight))<<28u;
            float best=-1.;
            vec3 point=pos;
            bool lateral=false;
            for(int k=0;k<uStormShaftCount;k++){
                uint at=CMI_GEODE_SITE_OFFSET+CMI_GEODE_SITE_WORDS*uint(CMI_RESOURCE_STORM_FORMATION_SLOTS)+uint(k)*8u;
                vec4 shaft=cmiGeodeRow(at);
                vec3 waypoint;
                float space=cmiShaftTarget(pos,shaft.xyz,shaft.w,cmiGeodeRow(at+4u),cmiStormBodyScale,m,waypoint);
                if(space>=0.&&space>best){best=space;point=waypoint;lateral=cmiGeodeRow(at+4u).w>0.&&space==.5;}
            }
            if(best>=0.){
                state+=0x20000000u|uint(lateral)|(packHalf2x16(vec2(point.y,0.))<<12u);
                CMI_STATE(starStateWrite,stage+1u)=floatBitsToUint(point.x);
                CMI_STATE(starStateWrite,stage+2u)=floatBitsToUint(point.z);
            }
            if(CMI_STATE(starStateWrite,cmiNavigationExtra(m))!=0u)cmiNavigationCancel(m);
        }
        tag=state>>28u;
        if(tag==4u||tag==5u){
            float y=unpackHalf2x16(state>>12u).x;
            // No path is pending during ascent, so reuse its blocked time.
            uint timer=cmiNavigationExtra(m)+2u;
            float elapsed=start?0.:uintBitsToFloat(CMI_STATE(starStateRead,timer));
            if(!cmiOuterFlight&&event!=0xfffffffeu)
                CMI_STATE(starStateWrite,m*2u+1u)=(CMI_STATE(starStateWrite,m*2u+1u)&~255u)|6u;
            if(cmiShaftFinished(pos.y,y,elapsed)){
                state=(tag+2u)<<28u;
            }else{
                uint source=stage+1u;
                vec3 point=vec3(uintBitsToFloat(CMI_STATE(starStateWrite,source)),y,
                                uintBitsToFloat(CMI_STATE(starStateWrite,source+1u)));
                if(!start){
                    point.x=uintBitsToFloat(CMI_STATE(starStateRead,source));
                    point.z=uintBitsToFloat(CMI_STATE(starStateRead,source+1u));
                    CMI_STATE(starStateWrite,source)=floatBitsToUint(point.x);
                    CMI_STATE(starStateWrite,source+1u)=floatBitsToUint(point.z);
                }
                float cap;
                point=cmiShaftLeg(pos,point,(state&1u)!=0u);
                if(point.y==y)state&=~1u;
                vec3 desired=cmiShaftDesired(pos,point,ordinaryCap,cap);
                if((state&1u)!=0u)desired.y=0.;
                if(cmiStormVoxel){
                    uint heading=cmiNavigationExtra(m)+4u;
                    for(uint k=0u;k<3u;k++)
                        CMI_STATE(starStateWrite,heading+k)=start?0u:CMI_STATE(starStateRead,heading+k);
                    vec3 gap=point-pos;
                    float remaining=length(gap),reach=min(2.,remaining);
                    if(cmiDomeCorridor(pos,gap/max(remaining,.000001),reach)<reach&&!cmiDomeProbeUnknown){
                        cmiNavigationReference=point;
                        desired=cmiNavigationAvoid(m,pos,desired,cap);
                    }
                }
                vel=cmiGeodeVelocity(cmiManaPrior,desired,uDt);
                spMaxV=max(cap,length(vel));
                cmiShaftReturning=true;
                CMI_STATE(starStateWrite,timer)=floatBitsToUint(elapsed+uDt);
            }
        }
        cmiShaftHandoff=(state>>28u)>=6u;
        if(cmiShaftHandoff){
            float turn=tag>=6u?uintBitsToFloat(CMI_STATE(starStateRead,stage+1u)):0.;
            CMI_STATE(starStateWrite,stage+1u)=floatBitsToUint(turn+uDt);
        }
        if(!cmiShaftReturning&&state!=0u&&(cmiOuterFlight||event==0xfffffffeu)){
            if(!cmiOuterFlight&&distance(pos,target)<2.&&!cmiShaftHandoff)state=0u;
            else cmiFreeReturn=cmiOuterFlight?(event|0x80000000u):event;
        }
        if(state==0u&&tag!=0u&&CMI_STATE(starStateWrite,cmiNavigationExtra(m))==2u)cmiNavigationCancel(m);
        if(state==0x20000000u&&event!=0xfffffffeu)state=0u;
        if(state!=0u)CMI_STATE(starStateWrite,stage)=event;
        CMI_STATE(starStateWrite,stage+3u)=state;
    }
}
