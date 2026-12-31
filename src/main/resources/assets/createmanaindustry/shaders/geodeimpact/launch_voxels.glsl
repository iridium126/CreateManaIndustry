// First solid along a segment in the original plot. One means an unobstructed segment.
// March block boundaries, so even the low quality grid cannot step over a thin wall.
float tracePlot(vec3 q,vec3 delta,out vec3 normal){
    ivec3 size=textureSize(uSolidMask,0);
    normal=vec3(0.);
    if(any(lessThan(max(q,q+delta),vec3(0.)))||any(greaterThanEqual(min(q,q+delta),vec3(size))))return 1.;
    bvec3 parallel=lessThan(abs(delta),vec3(1e-8));
    vec3 inv=1./mix(delta,vec3(1.),parallel);
    vec3 a=-q*inv,b=(vec3(size)-q)*inv;
    vec3 lo=mix(min(a,b),vec3(-1e10),parallel), hi=mix(max(a,b),vec3(1e10),parallel);
    float t=max(max(lo.x,lo.y),max(lo.z,0.));
    float end=min(min(hi.x,hi.y),min(hi.z,1.));
    if(t>=end)return 1.;
    vec3 dir=sign(delta);
    ivec3 cell=ivec3(clamp(floor(q+t*delta+dir*.00001),vec3(0.),vec3(size-1)));
    vec3 next=mix((vec3(cell)+max(dir,vec3(0.))-q)*inv,vec3(1e10),parallel);
    normal=-step(vec3(t),lo)*dir;
    for(int i=0;i<size.x+size.y+size.z && t<end;i++){
        if(texelFetch(uSolidMask,cell,0).r!=0u)return t;
        t=min(next.x,min(next.y,next.z));
        vec3 hit=step(next,vec3(t));
        normal=-hit*dir;
        cell-=ivec3(normal);
        if(any(lessThan(cell,ivec3(0)))||any(greaterThanEqual(cell,size)))break;
        next+=hit*abs(inv);
    }
    return 1.;
}

vec3 clipAdvection(vec3 uvw,vec3 target){
    vec3 delta=target-uvw;
    vec3 normal;
    float t=tracePlot(plotCoord(uvw*uBox-uBlast),plotVector(delta*uBox),normal);
    return t==1.?target:uvw+delta*max(0.,t-.001);
}
