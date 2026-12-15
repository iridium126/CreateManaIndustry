#pragma cmi_include chunks/storm_route_hint.glsl
#pragma cmi_include chunks/storm_terrain_footprint.glsl
// Temporary motion never changes a gather reference or a queued search's identity.
bool cmiNavigationHint=false;
bool cmiNavigationApplied=false,cmiNavigationKnownBlocked=false,cmiNavigationCoverageUnknown=false;
vec3 cmiNavigationReference=vec3(0);uint cmiNavigationCurrentMember=131072u;
void cmiNavigationCancel(uint member){uint record=cmiNavigationRecord(member),extra=cmiNavigationExtra(member);CMI_STATE(starStateWrite,record+1u)=member<<15u;CMI_STATE(starStateWrite,extra)=0u;if((atomicAnd(CMI_STATE(starStateWrite,CMI_DOME_PATH_REQUESTS+member/32u),~(1u<<(member&31u)))&(1u<<(member&31u)))!=0u)atomicAdd(CMI_STATE(starStateWrite,CMI_DOME_PATH_CONTROL+1u),0xffffffffu);}
void cmiNavigationIdentity(uint member,uint id,uint mode){uint record=cmiNavigationRecord(member),extra=cmiNavigationExtra(member);if(CMI_STATE(starStateWrite,record)!=id||CMI_STATE(starStateWrite,extra)!=mode){cmiNavigationCancel(member);for(uint k=0u;k<16u;k++)CMI_STATE(starStateWrite,extra+k)=0u;CMI_STATE(starStateWrite,extra)=mode;CMI_STATE(starStateWrite,record)=id;CMI_STATE(starStateWrite,record+2u)=floatBitsToUint(-1000000.);CMI_STATE(starStateWrite,record+3u)=id;}}
void cmiNavigationReturnIdentity(uint member,uint id){cmiNavigationIdentity(member,id,2u);}
vec3 cmiNavigationAvoid(uint member,vec3 pos,vec3 desired,float cap){
 uint extra=cmiNavigationExtra(member);float speed=length(desired);if(speed<.00001)return vec3(0);
 vec3 forward=desired/speed;
 float reach=min(2.,max(.25,speed*speed/36.+.1));
 vec3 toGoal=cmiNavigationReference-pos,progress=length(toGoal)>.00001?normalize(toGoal):forward;
 vec3 previous=vec3(uintBitsToFloat(CMI_STATE(starStateWrite,extra+4u)),uintBitsToFloat(CMI_STATE(starStateWrite,extra+5u)),uintBitsToFloat(CMI_STATE(starStateWrite,extra+6u)));
 vec3 best=vec3(0);
 float bestClear=0.,bestScore=-100.;
 if(dot(previous,previous)>.25){
  float clear=cmiDomeCorridor(pos,previous,reach);
  if(clear>=.25){
   best=previous;bestClear=clear;
   bestScore=cmiDetourScore(member,7u,clear,reach,best,progress,previous);
  }
 }
 if(bestClear<reach||((uStormFrame^(member>>5u))&1u)==0u){
  vec3 side=normalize(cross(forward,abs(forward.y)<.9?vec3(0,1,0):vec3(1,0,0)));
  vec3 up=normalize(cross(side,forward));
  // The goal corridor has already failed. Do not sample the same ray twice.
  uint first=dot(forward,progress)>.99999&&reach>=min(2.,length(toGoal))?1u:0u;
  for(uint i=first;i<7u;i++){
   vec3 candidate=i==0u?forward:i==1u?normalize(forward+up):i==2u?normalize(forward-up):
                  i==3u?normalize(forward+side):i==4u?normalize(forward-side):i==5u?side:-side;
   float clear=cmiDomeCorridor(pos,candidate,reach);
   if(clear<.25)continue;
   if(i==0u&&clear>=reach){best=candidate;bestClear=clear;break;}
   float score=cmiDetourScore(member,i,clear,reach,candidate,progress,previous);
   if(score>bestScore+.025){best=candidate;bestClear=clear;bestScore=score;}
  }
 }
 for(uint k=0u;k<3u;k++)CMI_STATE(starStateWrite,extra+4u+k)=floatBitsToUint(best[k]);
 atomicAdd(CMI_STATE(starStateWrite,CMI_DOME_PATH_CONTROL+24u),1u);
 return best*min(min(speed,cap),sqrt(36.*max(0.,bestClear-.1)));
}
vec3 cmiNavigationSteer(uint member,vec3 pos,vec3 reference,vec3 desired,float cap,bool coastUnknown,bool clearSegment){
 cmiNavigationApplied=false;cmiNavigationHint=false;cmiNavigationCurrentMember=member;cmiNavigationReference=reference;
 uint extra=cmiNavigationExtra(member);for(uint k=0u;k<3u;k++)CMI_STATE(starStateWrite,extra+8u+k)=floatBitsToUint(reference[k]);
 vec3 delta=reference-pos;float remaining=length(delta),reach=min(2.,remaining),clear=clearSegment||remaining<.00001?reach:cmiDomeCorridor(pos,delta/max(remaining,.000001),reach);
 cmiNavigationKnownBlocked=clear<reach&&!cmiDomeProbeUnknown;cmiNavigationCoverageUnknown=clear<reach&&cmiDomeProbeUnknown;
 if(clear>=reach||coastUnknown&&cmiNavigationCoverageUnknown){
  if(CMI_STATE(starStateWrite,extra)==2u){
   uint record=cmiNavigationRecord(member),flags=CMI_STATE(starStateWrite,record+1u);
   if((flags&15u)==CMI_DOME_PATH_READY&&remaining>2.)return desired;
   if((flags&15u)!=0u){
    cmiNavigationCancel(member);
    CMI_STATE(starStateWrite,extra)=2u;
   }
   CMI_STATE(starStateWrite,record+3u)=0u;
  }
  return desired;
 }
 cmiNavigationApplied=true;vec3 waypoint;
 bool follow=cmiNavigationPathFollow(member,pos,reference,waypoint);
 cmiNavigationHint=false;
 if(CMI_STATE(starStateWrite,extra)==2u&&cmiNavigationKnownBlocked){
  uint key=cmiHintKey(pos,delta/max(.000001,remaining),cmiStormBodyScale,uStormCollisionRevision,uStormFrame);
  uint slot=CMI_GEODE_STAGE_BASE+4u*131072u+(key&4095u);
  if(follow){
   uint word=cmiHintPack(key,pos,waypoint);
   if(word!=0u)atomicExchange(CMI_STATE(starStateWrite,slot),word);
  }else if(uintBitsToFloat(CMI_STATE(starStateWrite,extra+2u))<.25){
   uint word=atomicOr(CMI_STATE(starStateWrite,slot),0u);
   if(((word^key)&0xffff8000u)==0u){
    vec3 leg=cmiHintDelta(word,pos);
    waypoint=pos+leg;
    cmiNavigationHint=length(leg)>.4&&cmiDomePathSegment(pos,waypoint)==0;
   }
  }
 }
 if(follow||cmiNavigationHint){
  vec3 direction=waypoint-pos;float span=length(direction);
  return direction/max(span,.000001)*min(cap,sqrt(36.*max(0.,span-.15)));
 }
 return cmiNavigationAvoid(member,pos,desired,cap);
}
vec3 cmiNavigationSteer(uint member,vec3 pos,vec3 reference,vec3 desired,float cap,bool coastUnknown){
 return cmiNavigationSteer(member,pos,reference,desired,cap,coastUnknown,false);
}
vec3 cmiNavigationSteer(uint member,vec3 pos,vec3 reference,vec3 desired,float cap){return cmiNavigationSteer(member,pos,reference,desired,cap,false);}
void cmiNavigationReturnAudit(uint member,vec3 pos,bool clipped,bool valid,float dt){
 uint record=cmiNavigationRecord(member),extra=cmiNavigationExtra(member);float blocked=uintBitsToFloat(CMI_STATE(starStateWrite,extra+2u));
 bool known=valid&&!cmiNavigationCoverageUnknown&&cmiStormKnown(pos);
 float remaining=distance(pos,cmiNavigationReference);
 blocked=known&&remaining>.4&&(clipped||cmiNavigationKnownBlocked)?blocked+dt:0.;
 CMI_STATE(starStateWrite,extra+2u)=floatBitsToUint(blocked);
 uint flags=CMI_STATE(starStateWrite,record+1u),status=flags&15u;
 float now=uTimeSec;
 if(status==CMI_DOME_PATH_SEARCHING||status==CMI_DOME_PATH_READY)return;
 // The request stamp is immutable while queued/searching. Between requests
 // a return can use it to measure progress towards its moving home.
 bool returning=CMI_STATE(starStateWrite,extra)==2u;
 float delay=cmiSearchDelay(returning&&blocked>dt,uintBitsToFloat(CMI_STATE(starStateWrite,record+3u)),remaining);
 if(returning&&status!=CMI_DOME_PATH_QUEUED)CMI_STATE(starStateWrite,record+3u)=floatBitsToUint(remaining);
 uint failures=(flags>>13u)&3u;
 float cooldown=float(cmiRetryTicks(failures))*.05;
 if(returning&&status==CMI_DOME_PATH_NO_ROUTE&&CMI_STATE(starStateWrite,record+5u)!=uStormCollisionRevision){
  vec3 base=vec3(uintBitsToFloat(CMI_STATE(starStateWrite,record+9u)),uintBitsToFloat(CMI_STATE(starStateWrite,record+10u)),uintBitsToFloat(CMI_STATE(starStateWrite,record+11u)));
  if(CMI_STATE(starStateWrite,record+4u)!=cmiStormTerrainFootprint(base,float(CMI_STATE(starStateWrite,record+6u)))){
   failures=0u;cooldown=0.;
  }else CMI_STATE(starStateWrite,record+5u)=uStormCollisionRevision;
 }
 if(!cmiNavigationHint&&blocked>=delay&&status!=CMI_DOME_PATH_QUEUED&&cmiStormElapsed(now,uintBitsToFloat(CMI_STATE(starStateWrite,record+2u)))>=cooldown){
  CMI_STATE(starStateWrite,record+1u)=(member<<15u)|(failures<<13u)|CMI_DOME_PATH_QUEUED;CMI_STATE(starStateWrite,record+2u)=floatBitsToUint(now);
  for(uint k=0u;k<3u;k++)CMI_STATE(starStateWrite,record+4u+k)=floatBitsToUint(cmiNavigationReference[k]);
  if((atomicOr(CMI_STATE(starStateWrite,CMI_DOME_PATH_REQUESTS+member/32u),1u<<(member&31u))&(1u<<(member&31u)))==0u)atomicAdd(CMI_STATE(starStateWrite,CMI_DOME_PATH_CONTROL+1u),1u);
 }
 if((CMI_STATE(starStateWrite,record+1u)&15u)==CMI_DOME_PATH_QUEUED){
  vec3 requested=vec3(uintBitsToFloat(CMI_STATE(starStateWrite,record+4u)),uintBitsToFloat(CMI_STATE(starStateWrite,record+5u)),uintBitsToFloat(CMI_STATE(starStateWrite,record+6u)));
  for(uint k=0u;k<3u;k++){CMI_STATE(starStateWrite,record+9u+k)=floatBitsToUint(pos[k]-4.);if(distance(requested,cmiNavigationReference)>2.)CMI_STATE(starStateWrite,record+4u+k)=floatBitsToUint(cmiNavigationReference[k]);}
 }
}
