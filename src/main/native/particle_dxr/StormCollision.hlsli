// Matches the native Storm terrain index and the voxel coordinates in the tick packet.
uint stormMix(uint v) {
    v=(v^(v>>16))*0x7feb352du;
    v=(v^(v>>15))*0x846ca68bu;
    return v^(v>>16);
}
uint stormSectionHash(int x,int y,int z){
    uint a=stormMix(uint(x)+0x9e3779b9u), b=stormMix(uint(y)+0x85ebca6bu), c=stormMix(uint(z)+0xc2b2ae35u);
    return stormMix(a^((b<<11)|(b>>21))^((c<<22)|(c>>10)));
}
bool sameSection(int3 a,int3 b) { return all(a==b); }
int3 voxelBlock(float3 p) { return int3(floor(p)); }
int3 voxelSection(int3 p) { return p>>4; }
int4 stormEditRow(uint row) {
    uint at=4u+row*4u;
    return asint(uint4(terrainEdits[at],terrainEdits[at+1u],terrainEdits[at+2u],terrainEdits[at+3u]));
}
int stormEditPage(int3 key) {
    if(!terrainEdited)return -1;
    uint primary=terrainEdits[0],mask=primary-1u;
    uint row=stormSectionHash(key.x,key.y,key.z)&mask;
    for(uint i=0;i<8;i++,row=(row+1)&mask){
        int4 value=stormEditRow(row);
        if(value.w<0)break;
        if(all(value.xyz==key))return value.w;
    }
    uint lo=primary,hi=lo+terrainEdits[1];
    while(lo<hi){
        uint mid=(lo+hi)/2;int4 v=stormEditRow(mid);
        int c=v.x<key.x?-1:v.x>key.x?1:v.y<key.y?-1:v.y>key.y?1:v.z<key.z?-1:v.z>key.z?1:0;
        if(c<0)lo=mid+1;else if(c>0)hi=mid;else return v.w;
    }
    return -1;
}
// Uses the same voxel cells as GL. A missing page cannot certify free space.
struct StormBody { bool occupied, complete; };
struct StormCollision {
    int3 cached;
    int page;
    uint cachedRow;
    bool hasPage;
    bool hitDown;
    float bodyScale;
    float3 impactPoint;




    int lookup(int3 p){
        int low=tickInput[0].minStaticSection,high=tickInput[0].maxStaticSection;
        if(low<high&&(p.y<low||p.y>=high))return -2;
        if(terrainMask==0)return -1;
        if(hasPage&&sameSection(cached,p))return page;
        cached=p;hasPage=true;page=-1;
        uint row=stormSectionHash(p.x,p.y,p.z)&terrainMask;
        for(uint i=0;i<8;i++,row=(row+1)&terrainMask){
            int4 v=terrainRows[row];
            if(v.w==-1)break;
            if(v.x==p.x&&v.y==p.y&&v.z==p.z){page=v.w;cachedRow=row;break;}
        }
        if(page==-1){
            uint lo=terrainMask+1,hi=lo+terrainOverflow;
            while(lo<hi){uint mid=lo+(hi-lo)/2;int4 v=terrainRows[mid];
                int c=v.x<p.x?-1:v.x>p.x?1:v.y<p.y?-1:v.y>p.y?1:v.z<p.z?-1:v.z>p.z?1:0;
                if(c<0)lo=mid+1;else if(c>0)hi=mid;else{page=v.w;cachedRow=mid;break;}}
        }
        return page;
    }
    uint baseWord(int id,uint word){
        if(id<0)return id==-3?0xffffffffu:0u;
        return terrainCells[uint(id)*128u+word];
    }
    uint editedWord(uint bits,int edit,uint word){
        if(edit<0)return bits;
        uint slot=uint(edit),flags=slot>>29u;
        uint at=4u+4u*(terrainEdits[0]+terrainEdits[1])+(slot&0x1fffffffu)*128u+word;
        if(flags==1u)return bits|terrainEdits[at];
        bits&=~terrainEdits[at];
        return flags==2u?bits|terrainEdits[at+128u]:bits;
    }
    bool solid(int3 p,int id){
        if(id==-1)return false;
        uint cell=uint((p.x&15)|((p.z&15)<<4)|((p.y&15)<<8)),word=cell>>5u;
        uint bits=editedWord(baseWord(id,word),stormEditPage(voxelSection(p)),word);
        return (bits&(1u<<(cell&31u)))!=0u;
    }
    bool occupiedAt(vec3 p,out bool complete){
        int3 cell=voxelBlock(p);
        int page=lookup(voxelSection(cell));
        complete=page!=-1;
        if(solid(cell,page))return true;
        if(!movingActive)return false;
        CmiMovingPoint hit=cmiMovingPoint(p,p,true);
        complete=complete&&!hit.unknown;
        return hit.hit;
    }
    uint fingerprint(int3 key){
        int id=lookup(key);
        if(id==-1)return 0xa1b73955u;
        uint tableRows=terrainMask+1u+terrainOverflow;
        uint hash=id==-2?0u:id==-3?0x3962f7eu:asuint(terrainRows[tableRows+(cachedRow>>2u)][cachedRow&3u]);
        int edit=stormEditPage(key);
        if(edit>=0)for(uint word=0u;word<128u;word++){
            uint before=baseWord(id,word),after=editedWord(before,edit,word);
            if(before!=after){uint salt=word*0x9e3779b9u;hash^=stormMix(salt^before)^stormMix(salt^after);}
        }
        return hash;
    }
    uint footprint(float3 origin,float stride){
        int3 lo=voxelSection(voxelBlock(origin-float3(2.175f,2.f,2.175f)));
        int3 hi=voxelSection(voxelBlock(origin+7.f*stride+float3(2.175f,2.6f,2.175f)));
        uint hash=0x2c9277b5u;
        for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++)
            hash=stormMix(hash^fingerprint(int3(x,y,z)));
        return hash^cmiMovingStamp(origin-vec3(2.175f,2.f,2.175f),origin+7.f*stride+vec3(2.175f,2.6f,2.175f));
    }
    StormBody staticBody(float3 feet){
        float scale=bodyScale>0.f?bodyScale:1.f;
        // Keep the contact inset below one cell even when feet is hundreds of blocks away.
        precise float3 offset=frac(feet);
        int3 base=voxelBlock(feet);
        int3 lo=base+voxelBlock(offset+float3(-.17499f,.00001f,-.17499f)*scale);
        int3 hi=base+voxelBlock(offset+float3(.17499f,.59999f,.17499f)*scale);
        int3 key=voxelSection(lo);
        bool single=sameSection(key,voxelSection(hi));
        int pageSlot=single?lookup(key):-4;
        if(single&&pageSlot<0&&(pageSlot==-1||stormEditPage(key)<0)){StormBody body={pageSlot==-3,pageSlot!=-1};return body;}
        StormBody result={false,true};
        for(int x=lo.x;x<=hi.x;x++)for(int y=lo.y;y<=hi.y;y++)for(int z=lo.z;z<=hi.z;z++){
            int3 p=int3(x,y,z);
            int id=single?pageSlot:lookup(voxelSection(p));
            result.complete=result.complete&&id!=-1;
            result.occupied=result.occupied||solid(p,id);
        }
        return result;
    }
    StormBody body(float3 feet){
        StormBody result=staticBody(feet);
        if(movingActive!=0u){CmiMovingResult mover=cmiMovingBody(feet);result.occupied=result.occupied||mover.hit;result.complete=result.complete&&!mover.unknown;}
        return result;
    }
    bool staticAirSweep(float3 start,float3 end) {
        int3 key=voxelSection(voxelBlock(start));
        if(lookup(key)!=-2||stormEditPage(key)>=int(1u<<29u))return false;
        float scale=bodyScale>0.f?bodyScale:1.f;
        int3 lo=voxelSection(voxelBlock(min(start,end)+float3(-.175f,0.f,-.175f)*scale));
        int3 hi=voxelSection(voxelBlock(max(start,end)+float3(.175f,.6f,.175f)*scale));
        return sameSection(key,lo)&&sameSection(key,hi);
    }
    uint staticSweep(inout float3 position,inout float3 velocity,float dt){
        hitDown=false;
        float3 end=position+velocity*dt;
        if(staticAirSweep(position,end)){position=end;return 0;}
        StormBody before=staticBody(position);
        uint result=before.complete?0u:StormCoverageUnknown;
        if(before.occupied){velocity=(float3)(0.f);return result|StormTerrainClipped|StormEmbedded;}
        float travel=max(abs(velocity.x),max(abs(velocity.y),abs(velocity.z)))*dt;
        int steps=1+int(clamp(travel/.5f,0.f,15.f));
        float step=dt/float(steps);
        for(int i=0;i<steps;i++)for(int axis=0;axis<3;axis++){

            float move=velocity[axis]*step;
            if(move==0.f)continue;
            float3 next=position;
            next[axis]+=move;
            StormBody probe=staticBody(next);
            if(!probe.complete)result|=StormCoverageUnknown;
            if(probe.occupied){
                if(axis==1&&move<0.f){hitDown=true;impactPoint=position;}
                velocity[axis]=0.f;result|=StormTerrainClipped;
            }
            else position=next;
        }
        return result;
    }
    uint sweep(inout float3 position,inout float3 velocity,float dt){
        vec3 start=position;
        uint flags=staticSweep(position,velocity,dt);
        if(movingActive==0u)return flags;
        CmiMovingResult hit=cmiMovingQuery(start+cmiMovingFeet(),position+cmiMovingFeet(),cmiMovingExtent(),0.f,1.f,false);
        if(hit.unknown)flags|=StormCoverageUnknown;
        if(hit.hit){
            vec3 proposal=cmiMovingContact(start,position,hit);
            vec3 motion=(proposal-start)*(1.f/dt);
            position=start;
            bool ground=hitDown;
            vec3 impact=impactPoint;
            flags|=staticSweep(position,motion,dt)|StormTerrainClipped;
            float incoming=dot(velocity,hit.normal);
            velocity=velocity-hit.normal*min(0.f,incoming);
            if(ground){hitDown=true;impactPoint=impact;}
            else if(hit.normal.y>.5f&&incoming<0.f){hitDown=true;impactPoint=position;}
        }
        if(hit.hit){
            CmiMovingResult overlap=cmiMovingBody(position);
            if(overlap.hit){
                vec3 clear=position+overlap.normal*(overlap.depth+.0001f);
                vec3 correction=(clear-position)*(1.f/dt);
                vec3 safe=position;
                bool ground=hitDown;vec3 impact=impactPoint;
                staticSweep(safe,correction,dt);
                hitDown=ground;impactPoint=impact;
                StormBody end=body(safe);
                if(end.complete&&!end.occupied)position=safe;
                else{velocity=vec3(0.f);flags|=StormEmbedded;}
            }
        }
        return flags;
    }
};
