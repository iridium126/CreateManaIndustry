// Dedicated section-bit atlas. Ordinary MODEL / sprite particles retain their eight-slice bake.
#pragma cmi_include chunks/storm_moving_collision.glsl
uniform ivec3 uStormSectionOrigin;
uniform bool uStormCollisionEnabled;
uniform bool uStormCollisionOn;
layout(binding=1) uniform usampler3D uStormCollisionAtlas;
layout(binding=2) uniform isamplerBuffer uStormCollisionTable;
layout(binding=6) uniform usamplerBuffer uStormTerrainEdits;
uniform bool uStormTerrainEdited;
uniform uint uStormCollisionMask;
uniform uint uStormCollisionOverflow;
uniform uint uStormCollisionRevision;
uniform int uStormMinStaticSection,uStormMaxStaticSection;
bool cmiStormVoxel=false,cmiStormMissing=false,cmiStormEmbedded=false;
float cmiStormBodyScale=1.;
ivec3 cmiStormCached=ivec3(2147483647);int cmiStormCachedPage=-1;
uint cmiStormMix(uint v){v=(v^(v>>16u))*0x7feb352du;v=(v^(v>>15u))*0x846ca68bu;return v^(v>>16u);}
uint cmiStormSectionHash(ivec3 key){uint y=cmiStormMix(uint(key.y)+0x85ebca6bu),z=cmiStormMix(uint(key.z)+0xc2b2ae35u);return cmiStormMix(cmiStormMix(uint(key.x)+0x9e3779b9u)^((y<<11u)|(y>>21u))^((z<<22u)|(z>>10u)));}
ivec4 cmiStormEditRow(uint row){
 int at=4+int(row)*4;
 return ivec4(texelFetch(uStormTerrainEdits,at).x,texelFetch(uStormTerrainEdits,at+1).x,
              texelFetch(uStormTerrainEdits,at+2).x,texelFetch(uStormTerrainEdits,at+3).x);
}
ivec3 cmiStormEditCachedKey=ivec3(2147483647);
int cmiStormEditCached=-1;
int cmiStormEditPage(ivec3 key){
 if(!uStormTerrainEdited)return -1;
 key+=uStormSectionOrigin;
 if(all(equal(key,cmiStormEditCachedKey)))return cmiStormEditCached;
 cmiStormEditCachedKey=key;cmiStormEditCached=-1;
 uint primary=texelFetch(uStormTerrainEdits,0).x,mask=primary-1u;
 uint row=cmiStormSectionHash(key)&mask;
 uint probes=min(8u,primary);
 for(uint i=0u;i<probes;i++,row=(row+1u)&mask){
  ivec4 entry=cmiStormEditRow(row);if(entry.w<0)break;
  if(all(equal(entry.xyz,key)))return cmiStormEditCached=entry.w;
 }
 uint lo=primary,hi=lo+texelFetch(uStormTerrainEdits,1).x;
 while(lo<hi){
  uint mid=(lo+hi)/2u;ivec4 v=cmiStormEditRow(mid);
  int c=v.x<key.x?-1:v.x>key.x?1:v.y<key.y?-1:v.y>key.y?1:v.z<key.z?-1:v.z>key.z?1:0;
  if(c<0)lo=mid+1u;else if(c>0)hi=mid;else return cmiStormEditCached=v.w;
 }
 return -1;
}
uint cmiStormEditedWord(uint bits,int edit,uint word){
 if(edit<0)return bits;
 uint slot=uint(edit),flags=slot>>29u;
 uint at=4u+4u*(texelFetch(uStormTerrainEdits,0).x+texelFetch(uStormTerrainEdits,1).x)
         +(slot&0x1fffffffu)*128u+word;
 uint first=texelFetch(uStormTerrainEdits,int(at)).x;
 if(flags==1u)return bits|first;
 bits&=~first;
 if(flags==2u)bits|=texelFetch(uStormTerrainEdits,int(at+128u)).x;
 return bits;
}
ivec2 cmiStormLookupEntry(ivec3 key){
 key+=uStormSectionOrigin;
 if(uStormMinStaticSection<uStormMaxStaticSection&&(key.y<uStormMinStaticSection||key.y>=uStormMaxStaticSection))return ivec2(-1,-2);
 if(uStormCollisionOn){uint row=cmiStormSectionHash(key)&uStormCollisionMask;
  // A uniform bound avoids exponential driver unrolling in nested body probes.
  uint probes=min(8u,uStormCollisionMask+1u);for(uint i=0u;i<probes;i++,row=(row+1u)&uStormCollisionMask){ivec4 entry=texelFetch(uStormCollisionTable,int(row));if(entry.w==-1)break;if(all(equal(entry.xyz,key)))return ivec2(row,entry.w);}
  uint lo=uStormCollisionMask+1u,hi=lo+uStormCollisionOverflow;
  while(lo<hi){uint mid=lo+(hi-lo)/2u;ivec4 entry=texelFetch(uStormCollisionTable,int(mid));
   int c=entry.x<key.x?-1:entry.x>key.x?1:entry.y<key.y?-1:entry.y>key.y?1:entry.z<key.z?-1:entry.z>key.z?1:0;
   if(c<0)lo=mid+1u;else if(c>0)hi=mid;else return ivec2(mid,entry.w);}
 }
 return ivec2(-1);
}
int cmiStormLookupPage(ivec3 key){return cmiStormLookupEntry(key).y;}
int cmiStormPage(ivec3 key){
 if(all(equal(key,cmiStormCached)))return cmiStormCachedPage;
 int page=cmiStormLookupPage(key);cmiStormCached=key;cmiStormCachedPage=page;return page;
}
uint cmiStormBaseWord(int page,uint word){
 if(page<0)return page==-3?0xffffffffu:0u;
 ivec3 texel=ivec3((page&31)*4+int(word&3u),((page>>5)&31)*4+int((word>>2u)&3u),(page>>10)*8+int(word>>4u));
 return texelFetch(uStormCollisionAtlas,texel,0).r;
}
bool cmiStormSolidInPage(ivec3 block,int page){
 if(page==-1)return false;
 uint cell=uint((block.x&15)|((block.z&15)<<4)|((block.y&15)<<8)),word=cell>>5u;
 uint bits=cmiStormEditedWord(cmiStormBaseWord(page,word),cmiStormEditPage(block>>4),word);
 return (bits&(1u<<(cell&31u)))!=0u;
}
bool cmiStormKnown(vec3 p){
 if(cmiStormPage(ivec3(floor(p))>>4)==-1)return false;
 return !cmiMovingPoint(p,p,true).unknown;
}
bool cmiStormSolid(vec3 p){
 ivec3 block=ivec3(floor(p+vec3(.0001)));int page=cmiStormPage(block>>4);
 if(page==-1)cmiStormMissing=true;
 if(cmiStormSolidInPage(block,page))return true;
 CmiMovingPoint moving=cmiMovingPoint(p,p,true);
 cmiStormMissing=cmiStormMissing||moving.unknown;
 return moving.hit;
}
// Keep occupancy independent of coverage: a solid corner cannot hide an
// unknown neighbouring section. Feet are the origin of the vanilla Allay box.
struct CmiStormBody {bool occupied;bool complete;};
// An immutable AIR page certifies the entire swept body, including every
// axis-separated intermediate position. Border/mixed/unknown pages use the
// full query below. Conservative bounds keep touching faces on that path.
bool cmiStormStaticAirSweep(vec3 start,vec3 end){
 ivec3 section=ivec3(floor(start/16.));if(cmiStormPage(section)!=-2||cmiStormEditPage(section)>=int(1u<<29u))return false;
 vec3 origin=vec3(section*16),lo=min(start,end)-origin+vec3(-.175,0.,-.175)*cmiStormBodyScale,
      hi=max(start,end)-origin+vec3(.175,.6,.175)*cmiStormBodyScale;
 return all(greaterThanEqual(lo,vec3(0)))&&all(lessThan(hi,vec3(16)));
}
bool cmiStormAirSweep(vec3 start,vec3 end){
 return cmiStormStaticAirSweep(start,end)&&!cmiMovingBroad(cmiMovingMin(start,end)+vec3(-.175,0.,-.175),
    cmiMovingMax(start,end)+vec3(.175,.6,.175));
}
CmiStormBody cmiStormStaticBody(vec3 feet){
 // Apply the contact inset within the cell, before float rounding can erase it.
 vec3 base=floor(feet),offset=feet-base;
 ivec3 lo=ivec3(base)+ivec3(floor(offset+vec3(-.17499,.00001,-.17499)*cmiStormBodyScale)),
       hi=ivec3(base)+ivec3(floor(offset+vec3(.17499,.59999,.17499)*cmiStormBodyScale));
 bool same=all(equal(lo>>4,hi>>4));int sharedPage=same?cmiStormPage(lo>>4):-4;
 if(same&&sharedPage<0&&(sharedPage==-1||cmiStormEditPage(lo>>4)<0))return CmiStormBody(sharedPage==-3,sharedPage!=-1);
 bool occupied=false,complete=true;
 for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++){
  ivec3 cell=ivec3(x,y,z);int page=same?sharedPage:cmiStormLookupPage(cell>>4);
  complete=complete&&page!=-1;
  if(cmiStormSolidInPage(cell,page))occupied=true;
 }
 return CmiStormBody(occupied,complete);
}
CmiStormBody cmiStormBody(vec3 feet){
 CmiStormBody result=cmiStormStaticBody(feet);
 if(uStormMovingOn){
  CmiMovingResult moving=cmiMovingBody(feet);
  result.occupied=result.occupied||moving.hit;result.complete=result.complete&&!moving.unknown;
 }
 return result;
}

const uint CMI_STORM_SWEEP_UNKNOWN=1u,CMI_STORM_SWEEP_EMBEDDED=2u,CMI_STORM_SWEEP_BLOCKED=4u,CMI_STORM_SWEEP_DOWN=8u;
uint cmiStormSweepStatic(inout vec3 position,inout vec3 velocity,float dt){
 vec3 end=position+velocity*dt;
 if(cmiStormStaticAirSweep(position,end)){position=end;return 0u;}
 CmiStormBody before=cmiStormStaticBody(position);
 uint flags=before.complete?0u:CMI_STORM_SWEEP_UNKNOWN;
 if(before.occupied){velocity=vec3(0);return flags|CMI_STORM_SWEEP_BLOCKED|CMI_STORM_SWEEP_EMBEDDED;}
 float travel=max(abs(velocity.x),max(abs(velocity.y),abs(velocity.z)))*dt;
 int steps=1+int(clamp(travel/.5,0.,15.));float step=dt/float(steps);
 for(int i=0;i<steps;i++)for(int axis=0;axis<3;axis++){
  float move=velocity[axis]*step;if(move==0.)continue;
  vec3 next=position;next[axis]+=move;
  CmiStormBody probe=cmiStormStaticBody(next);
  if(!probe.complete)flags|=CMI_STORM_SWEEP_UNKNOWN;
  if(probe.occupied){
   if(axis==1&&move<0.)flags|=CMI_STORM_SWEEP_DOWN;
   velocity[axis]=0.;flags|=CMI_STORM_SWEEP_BLOCKED;
  }else position=next;
 }
 return flags;
}
uint cmiStormSweepBody(inout vec3 position,inout vec3 velocity,float dt){
 vec3 start=position;
 vec3 probePosition=position,probeVelocity=velocity;
 uint flags=0u;
 // The initial, contact and depenetration sweeps share one call site. Some
 // drivers inline the traversals in full at each call site.
 for(int stage=0;;stage++){
  uint swept=cmiStormSweepStatic(probePosition,probeVelocity,dt);
  bool initial=stage==0;
  if(initial&&(!uStormMovingOn||dt<=0.)){
   position=probePosition;velocity=probeVelocity;
   return swept;
  }
  if(stage==2){
   CmiStormBody end=cmiStormStaticBody(probePosition);
   if(!end.complete||end.occupied)break;
  }
  vec3 center=probePosition+cmiMovingFeet();
  CmiMovingResult hit=cmiMovingQuery(initial?start+cmiMovingFeet():center,center,cmiMovingExtent(),
      initial&&uStormMovingAdvance?0.:1.,1.,!initial);
  if(initial){
   position=probePosition;velocity=probeVelocity;flags=swept;
   if(hit.unknown)flags|=CMI_STORM_SWEEP_UNKNOWN;
   if(!hit.hit)return flags;
   vec3 proposal=cmiMovingContact(start,position,hit);
   probePosition=start;probeVelocity=(proposal-start)/dt;
   float incoming=dot(velocity,hit.normal);
   velocity-=hit.normal*min(0.,incoming);
   if(hit.normal.y>.5&&incoming<0.)flags|=CMI_STORM_SWEEP_DOWN;
  }else if(stage==1){
   position=probePosition;
   flags|=swept|CMI_STORM_SWEEP_BLOCKED;
   if(!hit.hit)return flags;
   probeVelocity=hit.normal*((hit.depth+.0001)/dt);
  }else{
   if(hit.hit||hit.unknown)break;
   position=probePosition;
   return flags;
  }
 }
 velocity=vec3(0);
 return flags|CMI_STORM_SWEEP_EMBEDDED;
}
