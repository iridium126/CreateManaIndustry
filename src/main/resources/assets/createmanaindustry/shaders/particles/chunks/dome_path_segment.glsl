int cmiDomePathSegment(vec3 start,vec3 end){
 float span=distance(start,end);int steps=max(1,int(ceil(span/.25)));if(steps>56)return 1;
 for(int step=1;step<=steps;step++){
  CmiStormBody sampleBody=cmiStormStaticBody(mix(start,end,float(step)/float(steps)));
  if(!sampleBody.complete)return -1;
  if(sampleBody.occupied)return 1;
 }
 if(!uStormMovingOn)return 0;
 CmiMovingResult moving=cmiMovingCorridor(mix(start,end,1./float(steps)),end);
 return moving.unknown?-1:moving.hit?1:0;
}
