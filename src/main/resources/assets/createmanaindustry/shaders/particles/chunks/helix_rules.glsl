bool cmiHelix(uint b){float kind=cmiStarVec(b+20u).x;return kind>1.5&&kind<2.5;}
vec4 cmiHelixInfo(uint b){return cmiStarVec(b+288u);}
vec4 cmiHelixTimes(uint b){return cmiStarVec(b+292u);}
float cmiHelixPhase(uint b,float time){vec4 t=cmiStarVec(b+4u);if(cmiStarVec(b).y>2.5||time>t.w)return 6.;return cmiStarVec(b+20u).y<3.||time<t.y?1.:4.;}
float cmiHelixHeading(uint b,float time){return cmiStarVec(b+20u).z;}
float cmiHelixProgress(uint b,float time){float elapsed=max(0.,time-cmiHelixTimes(b).y);return cmiHelixInfo(b).z*(elapsed-.075*(1.-pow(1.-clamp(elapsed/.15,0.,1.),2.)));}
float cmiHelixAdvanceSpeed(uint b,float time){return cmiHelixInfo(b).z*clamp((time-cmiHelixTimes(b).y)/.15,0.,1.);}
float cmiHelixPitch(){return 6.28318530718*CMI_HELIX_TURNS/64.;}
vec3 cmiHelixLocal(uint a){uint slot=cmiStarSlot(a),group=cmiStarGroup(a),rank=cmiStarRank(a)+group*2048u,at=152304u+(slot*4096u+rank)*3u;return cmiStarVec(at).xyz;}
#pragma cmi_include chunks/helix_spear.glsl
bool cmiSpear(uint b){return cmiStarVec(b+308u).w==2.;}
void cmiSpearSample(uint a,float age,out vec3 point,out vec3 velocity){
 cmiSpearPose(cmiHelixLocal(a),1+int(cmiStarRank(a)>>8u),max(0.,age),point,velocity);
}
float cmiHelixMemberPhase(uint a,float time){return cmiHelixPhase(cmiStarBase(cmiStarSlot(a)),time);}
bool cmiHelixPassed(uint b,vec3 position){return dot(position-cmiStarVec(b+24u).xyz,cmiStarVec(b+308u).xyz)>=cmiStarVec(b+296u).z;}
float cmiAttackSpeed(float identity,float time,float base){
 int slot=cmiStarClaim(identity,time);if(slot<0)return base;uint b=cmiStarBase(uint(slot));float localTime=cmiStarTime(b,time);
 if(cmiDome(b))return cmiStarVec(b+20u).y<3.||localTime<cmiStarVec(b+4u).z?CMI_STORM_INTERCEPT:CMI_STORM_CRUISE;
 if(cmiColumn(b))return localTime<cmiStarVec(b+4u).y?CMI_STORM_INTERCEPT:CMI_STORM_CRUISE;
 if(!cmiHelix(b))return base;float phase=cmiHelixMemberPhase(cmiStarAssignment(identity),localTime);return phase==1.?CMI_HELIX_THRUST_SPEED:phase==4.?cmiHelixInfo(b).w:base;
}
