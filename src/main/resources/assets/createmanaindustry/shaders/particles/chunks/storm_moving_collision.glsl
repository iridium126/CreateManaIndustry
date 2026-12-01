// Shared GLSL, HLSL and CUDA queries over the same packed preorder BVHs.
#ifndef CMI_MOVING_FN
#define CMI_MOVING_FN
#define CMI_MOVING_PARAMETER
#define CMI_MOVING_ARGUMENT
#define CMI_MOVING_OUT(T) out T
#define CMI_MOVING_INOUT(T) inout T
#define CMI_MOVING_Q vec4
#define CMI_MOVING_QUAT(x,y,z,w) vec4(x,y,z,w)
#define CMI_MOVING_FLOAT(v) uintBitsToFloat(v)
#define CMI_MOVING_ON uStormMovingOn
#define CMI_MOVING_WORD(at) texelFetch(uStormMovingTerrain,int(at)).x
#define CMI_MOVING_OWN
layout(binding=CMI_RESOURCE_SAMPLER_STORM_MOVING) uniform usamplerBuffer uStormMovingTerrain;
uniform bool uStormMovingOn,uStormMovingAdvance;
#endif

struct CmiMovingResult { vec3 normal; vec3 push; float time; float depth; bool hit; bool unknown; bool limited; };

CMI_MOVING_FN vec3 cmiMovingMin(vec3 a,vec3 b){return vec3(min(a.x,b.x),min(a.y,b.y),min(a.z,b.z));}
CMI_MOVING_FN vec3 cmiMovingMax(vec3 a,vec3 b){return vec3(max(a.x,b.x),max(a.y,b.y),max(a.z,b.z));}
CMI_MOVING_FN vec3 cmiMovingAbs(vec3 a){return vec3(abs(a.x),abs(a.y),abs(a.z));}
CMI_MOVING_FN bool cmiMovingOverlap(vec3 a,vec3 b,vec3 c,vec3 d){
    return a.x<=d.x&&a.y<=d.y&&a.z<=d.z&&b.x>=c.x&&b.y>=c.y&&b.z>=c.z;
}
CMI_MOVING_FN vec3 cmiMovingRead(CMI_MOVING_PARAMETER uint at){
    return vec3(CMI_MOVING_FLOAT(CMI_MOVING_WORD(at)),CMI_MOVING_FLOAT(CMI_MOVING_WORD(at+1u)),
        CMI_MOVING_FLOAT(CMI_MOVING_WORD(at+2u)));
}
CMI_MOVING_FN CMI_MOVING_Q cmiMovingReadQuat(CMI_MOVING_PARAMETER uint at){
    return CMI_MOVING_QUAT(CMI_MOVING_FLOAT(CMI_MOVING_WORD(at)),CMI_MOVING_FLOAT(CMI_MOVING_WORD(at+1u)),
        CMI_MOVING_FLOAT(CMI_MOVING_WORD(at+2u)),CMI_MOVING_FLOAT(CMI_MOVING_WORD(at+3u)));
}
CMI_MOVING_FN vec3 cmiMovingRotate(vec3 position,CMI_MOVING_Q q){
    vec3 axis=vec3(q.x,q.y,q.z);
    return position+cross(axis,cross(axis,position)+position*q.w)*2.f;
}
CMI_MOVING_FN vec3 cmiMovingInverse(vec3 position,CMI_MOVING_Q q){
    return cmiMovingRotate(position,CMI_MOVING_QUAT(-q.x,-q.y,-q.z,q.w));
}
CMI_MOVING_FN CMI_MOVING_Q cmiMovingRotation(CMI_MOVING_Q a,CMI_MOVING_Q b,float angle,float time){
    if(time<=0.f)return a;
    if(time>=1.f)return b;
    float x=1.f-time,y=time;
    if(angle>.001f){float halfAngle=angle*.5f;float inv=1.f/sin(halfAngle);x=sin(x*halfAngle)*inv;y=sin(y*halfAngle)*inv;}
    float qx=a.x*x+b.x*y,qy=a.y*x+b.y*y,qz=a.z*x+b.z*y,qw=a.w*x+b.w*y;
    float scale=1.f/sqrt(max(1e-8f,qx*qx+qy*qy+qz*qz+qw*qw));
    return CMI_MOVING_QUAT(qx*scale,qy*scale,qz*scale,qw*scale);
}
CMI_MOVING_FN vec3 cmiMovingAxis(int axis){return vec3(axis==0?1.f:0.f,axis==1?1.f:0.f,axis==2?1.f:0.f);}

// Axis separation between the world AABB and one rigidly transformed local box.
CMI_MOVING_FN float cmiMovingAxisRadius(vec3 axis,vec3 extent,vec3 halfBox,vec3 x,vec3 y,vec3 z){
    return dot(cmiMovingAbs(axis),extent)+abs(dot(axis,x))*halfBox.x+abs(dot(axis,y))*halfBox.y+abs(dot(axis,z))*halfBox.z;
}
CMI_MOVING_FN float cmiMovingGap(vec3 position,vec3 extent,vec3 local,vec3 halfBox,vec3 origin,CMI_MOVING_Q q,
        CMI_MOVING_OUT(vec3) normal){
    vec3 x=cmiMovingRotate(cmiMovingAxis(0),q),y=cmiMovingRotate(cmiMovingAxis(1),q),z=cmiMovingRotate(cmiMovingAxis(2),q);
    vec3 delta=position-origin-cmiMovingRotate(local,q);
    float gap=-1e20f;normal=vec3(0.f,1.f,0.f);
    for(int i=0;i<15;i++){
        int j=(i-6)/3,k=(i-6)%3;
        vec3 axis=i<3?cmiMovingAxis(i):i<6?(i==3?x:i==4?y:z):cross(cmiMovingAxis(j),k==0?x:k==1?y:z);
        float norm=length(axis);if(norm<.00001f)continue;
        axis=axis*(1.f/norm);
        float side=dot(delta,axis);
        float distance=abs(side)-cmiMovingAxisRadius(axis,extent,halfBox,x,y,z);
        if(distance>gap){gap=distance;normal=axis*(side<0.f?-1.f:1.f);}
    }
    return gap;
}

CMI_MOVING_FN bool cmiMovingLinear(vec3 start,vec3 end,vec3 extent,vec3 local,vec3 halfBox,
        vec3 previous,vec3 current,CMI_MOVING_Q q,CMI_MOVING_OUT(float) enter,CMI_MOVING_OUT(vec3) normal){
    vec3 x=cmiMovingRotate(cmiMovingAxis(0),q),y=cmiMovingRotate(cmiMovingAxis(1),q),z=cmiMovingRotate(cmiMovingAxis(2),q);
    vec3 delta=start-previous-cmiMovingRotate(local,q),motion=(end-start)-(current-previous);
    float exit=1.f;enter=0.f;normal=vec3(0.f,1.f,0.f);
    for(int i=0;i<15;i++){
        int j=(i-6)/3,k=(i-6)%3;
        vec3 axis=i<3?cmiMovingAxis(i):i<6?(i==3?x:i==4?y:z):cross(cmiMovingAxis(j),k==0?x:k==1?y:z);
        float norm=length(axis);if(norm<.00001f)continue;
        axis=axis*(1.f/norm);
        float radius=cmiMovingAxisRadius(axis,extent,halfBox,x,y,z);
        float side=dot(delta,axis),travel=dot(motion,axis);
        if(abs(travel)<.000001f){if(abs(side)>radius)return false;continue;}
        float a=(-radius-side)/travel,b=(radius-side)/travel,first=min(a,b);
        if(first>enter){enter=first;normal=axis*(travel<0.f?1.f:-1.f);}
        exit=min(exit,max(a,b));
        if(exit<enter)return false;
    }
    if(enter==0.f){
        float gap=cmiMovingGap(start,extent,local,halfBox,previous,q,normal);
        if(gap>=-.00001f&&dot(motion,normal)>=0.f)return false;
    }
    return enter<=1.f;
}

CMI_MOVING_FN bool cmiMovingBroad(CMI_MOVING_PARAMETER vec3 lo,vec3 hi){
    if(!CMI_MOVING_ON)return false;
    return cmiMovingOverlap(lo,hi,cmiMovingRead(CMI_MOVING_ARGUMENT 4u),cmiMovingRead(CMI_MOVING_ARGUMENT 8u));
}

CMI_MOVING_FN uint cmiMovingStamp(CMI_MOVING_PARAMETER vec3 lo,vec3 hi){
    if(!cmiMovingBroad(CMI_MOVING_ARGUMENT lo,hi))return 0u;
    uint end=CMI_MOVING_WORD(0u),body=CMI_MOVING_WORD(1u),hash=0u;
    for(uint node=0u;node<end;){
        uint at=4u+node,value=CMI_MOVING_WORD(at+7u);
        if(!cmiMovingOverlap(lo,hi,cmiMovingRead(CMI_MOVING_ARGUMENT at),cmiMovingRead(CMI_MOVING_ARGUMENT at+4u))){node=CMI_MOVING_WORD(at+3u);continue;}
        node+=8u;
        if(value!=0xffffffffu)hash^=CMI_MOVING_WORD(body+value*20u+17u)*0x9e3779b9u;
    }
    return hash;
}

CMI_MOVING_FN CmiMovingResult cmiMovingQuery(CMI_MOVING_PARAMETER vec3 start,vec3 end,vec3 extent,float from,float to,bool overlap){
#ifdef CMI_MOVING_OWN
    CmiMovingResult result=CmiMovingResult(vec3(0.f),vec3(0.f),1.f,0.f,false,false,false);
#else
    CmiMovingResult result={vec3(0.f),vec3(0.f),1.f,0.f,false,false,false};
#endif
    vec3 lo=cmiMovingMin(start,end)-extent,hi=cmiMovingMax(start,end)+extent;
    if(!cmiMovingBroad(CMI_MOVING_ARGUMENT lo,hi))return result;
    uint worldEnd=CMI_MOVING_WORD(0u),bodies=CMI_MOVING_WORD(1u),visits=0u;
    for(uint node=0u;node<worldEnd;){
        uint at=4u+node,value=CMI_MOVING_WORD(at+7u);
        if(!cmiMovingOverlap(lo,hi,cmiMovingRead(CMI_MOVING_ARGUMENT at),cmiMovingRead(CMI_MOVING_ARGUMENT at+4u))){node=CMI_MOVING_WORD(at+3u);continue;}
        node+=8u;
        if(value==0xffffffffu)continue;
        uint body=bodies+value*20u,root=CMI_MOVING_WORD(body+3u),count=CMI_MOVING_WORD(body+7u);
        if(count==0u||count>CMI_RESOURCE_STORM_MOVING_WORDS-root){result.unknown=true;continue;}
        vec3 p0=cmiMovingRead(CMI_MOVING_ARGUMENT body),p1=cmiMovingRead(CMI_MOVING_ARGUMENT (body+4u));
        CMI_MOVING_Q q0=cmiMovingReadQuat(CMI_MOVING_ARGUMENT (body+8u)),q1=cmiMovingReadQuat(CMI_MOVING_ARGUMENT (body+12u));
        float angle=CMI_MOVING_FLOAT(CMI_MOVING_WORD(body+16u)),turn=angle*(to-from);
        vec3 previous=p0+(p1-p0)*from,current=p0+(p1-p0)*to;
        CMI_MOVING_Q qa=cmiMovingRotation(q0,q1,angle,from),qb=cmiMovingRotation(q0,q1,angle,to);
        vec3 a=cmiMovingInverse(start-previous,qa),b=cmiMovingInverse(end-current,qb);
        float radius=length(extent)+.001f+turn*max(length(a),length(b))*.5f;
        vec3 localLo=cmiMovingMin(a,b)-vec3(radius),localHi=cmiMovingMax(a,b)+vec3(radius);
        for(uint part=0u;part<count;){
            if(++visits>8192u){
                if(overlap)result.unknown=true;
                else{
                    vec3 motion=end-start;
                    result.hit=true;result.limited=true;result.time=0.f;
                    result.normal=motion*(-1.f/max(.000001f,length(motion)));
                }
                return result;
            }
            uint row=root+part,kind=CMI_MOVING_WORD(row+7u);
            vec3 minBox=cmiMovingRead(CMI_MOVING_ARGUMENT row),maxBox=cmiMovingRead(CMI_MOVING_ARGUMENT (row+4u));
            if(!cmiMovingOverlap(localLo,localHi,minBox,maxBox)){part=CMI_MOVING_WORD(row+3u);continue;}
            part+=8u;
            if(kind==0xffffffffu)continue;
            vec3 local=(minBox+maxBox)*.5f,halfBox=(maxBox-minBox)*.5f,normal=vec3(0.f);
            float t=0.f,depth=0.f;
            bool hit=false,uncertain=false;
            if(overlap){
                depth=-cmiMovingGap(end,extent,local,halfBox,current,qb,normal);
                hit=depth>.000001f;
            }else if(turn<.000001f){
                hit=cmiMovingLinear(start,end,extent,local,halfBox,previous,current,qa,t,normal);
            }else{
                vec3 relativeMotion=(end-start)-(current-previous);
                float rotationSpeed=turn*1.001f*length(cmiMovingAbs(local)+halfBox);
                for(int n=0;n<32;n++){
                    vec3 translation=previous+(current-previous)*t;
                    CMI_MOVING_Q q=cmiMovingRotation(q0,q1,angle,from+(to-from)*t);
                    float gap=cmiMovingGap(start+(end-start)*t,extent,local,halfBox,translation,q,normal);
                    if(gap<=.00008f){hit=true;break;}
                    float closing=max(0.f,-dot(relativeMotion,normal))+rotationSpeed;
                    float advance=gap/max(closing,.000001f);
                    if(t+advance>1.f)break;
                    t+=advance*.9f;
                    if(n==31){hit=true;uncertain=true;}
                }
            }
            if(!hit)continue;
            if(kind==1u){result.unknown=true;continue;}
            if(overlap?(depth<=result.depth):(result.hit&&t>=result.time))continue;
            result.hit=true;result.time=t;result.depth=depth;result.normal=normal;result.limited=uncertain;
            if(!overlap&&!uncertain){
                vec3 contact=start+(end-start)*t;
                vec3 translation=previous+(current-previous)*t;
                CMI_MOVING_Q q=cmiMovingRotation(q0,q1,angle,from+(to-from)*t);
                vec3 surface=current+cmiMovingRotate(cmiMovingInverse(contact-translation,q),qb)-contact;
                result.push=normal*max(0.f,dot(surface,normal));
            }else result.push=vec3(0.f);
        }
    }
    return result;
}

CMI_MOVING_FN vec3 cmiMovingFeet(){return vec3(0.f,.3f,0.f);}
CMI_MOVING_FN vec3 cmiMovingExtent(){return vec3(.17499f,.29999f,.17499f);}
CMI_MOVING_FN CmiMovingResult cmiMovingBody(CMI_MOVING_PARAMETER vec3 feet){
    vec3 center=feet+cmiMovingFeet();
    return cmiMovingQuery(CMI_MOVING_ARGUMENT center,center,cmiMovingExtent(),1.f,1.f,true);
}

CMI_MOVING_FN vec3 cmiMovingContact(vec3 start,vec3 end,CmiMovingResult contact){
    vec3 motion=end-start;
    vec3 safe=start+motion*max(0.f,contact.time-.0001f);
    if(contact.limited)return safe;
    vec3 remaining=motion*(1.f-contact.time);
    remaining=remaining-contact.normal*min(0.f,dot(remaining,contact.normal));
    return safe+remaining+contact.push;
}

#ifdef CMI_MOVING_OWN
#undef CMI_MOVING_OWN
#undef CMI_MOVING_FN
#undef CMI_MOVING_PARAMETER
#undef CMI_MOVING_ARGUMENT
#undef CMI_MOVING_OUT
#undef CMI_MOVING_INOUT
#undef CMI_MOVING_Q
#undef CMI_MOVING_QUAT
#undef CMI_MOVING_FLOAT
#undef CMI_MOVING_ON
#undef CMI_MOVING_WORD
#endif
