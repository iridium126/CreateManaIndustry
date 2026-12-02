// Gather-only body queries. Unknown sections never latch a flow pause.
bool cmiDomeNavigationBlocked=false,cmiDomeNavigationUnknown=false,cmiDomeProbeUnknown=false,cmiDomeNavigationClipped=false;
int cmiDomeBodyTerrain(vec3 feet){
 CmiStormBody body=cmiStormBody(feet);return !body.complete?-1:body.occupied?1:0;
}
float cmiDomeCorridor(vec3 pos,vec3 direction,float reach){
 cmiDomeProbeUnknown=false;
 float clear=0.;int steps=min(8,int(ceil(reach*4.)));
 for(int k=1;k<=steps;k++){
  float d=min(float(k)*.25,reach);CmiStormBody body=cmiStormStaticBody(pos+direction*d);
  if(!body.complete||body.occupied){cmiDomeProbeUnknown=!body.complete;break;}clear=d;
 }
 if(uStormMovingOn&&clear>0.){
  float first=min(.25,clear);CmiMovingResult moving=cmiMovingCorridor(pos+direction*first,pos+direction*clear);
  if(moving.unknown){cmiDomeProbeUnknown=true;return 0.;}
  if(moving.hit)return moving.time<=0.?0.:max(0.,mix(first,clear,moving.time)-.0001);
 }
 return clear;
}
