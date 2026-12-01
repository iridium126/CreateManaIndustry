// Hash the effective occupancy, so swapping an edited base page for its replacement preserves the stamp.
uint cmiStormSectionFingerprint(ivec3 key){
 ivec2 entry=cmiStormLookupEntry(key);
 int row=entry.x,page=entry.y;
 if(row<0)return 0xa1b73955u;
 int tableRows=int(uStormCollisionMask+1u+uStormCollisionOverflow);
 uint hash=page==-2?0u:page==-3?0x3962f7eu:uint(texelFetch(uStormCollisionTable,tableRows+(row>>2))[row&3]);
 int edit=cmiStormEditPage(key);
 if(edit>=0)for(uint word=0u;word<128u;word++){
  uint before=cmiStormBaseWord(page,word),after=cmiStormEditedWord(before,edit,word);
  if(before!=after){uint salt=word*0x9e3779b9u;hash^=cmiStormMix(salt^before)^cmiStormMix(salt^after);}
 }
 return hash;
}

// Grid edges stay in the search window. Goal probes can extend two blocks past it.
uint cmiStormTerrainFootprint(vec3 origin,float stride){
 ivec3 lo=ivec3(floor(origin-vec3(2.175,2.,2.175)))>>4;
 ivec3 hi=ivec3(floor(origin+vec3(7.*stride)+vec3(2.175,2.6,2.175)))>>4;
 uint hash=0x2c9277b5u;
 for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++)
  hash=cmiStormMix(hash^cmiStormSectionFingerprint(ivec3(x,y,z)));
 return hash^cmiMovingStamp(origin-vec3(2.175,2.,2.175),origin+vec3(7.*stride)+vec3(2.175,2.6,2.175));
}

