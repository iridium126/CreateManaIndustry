// Admission is evaluated only on a release edge. A latched waypoint never
// sends a member outside the cylinder horizontally back through the wall.
CMI_GEODE_FN float cmiShaftClearance(vec3 position, vec3 mouth, float radius, float bottom) {
    if (position.y < bottom || position.y >= mouth.y || radius <= 0.f) return -1.f;
    vec3 radial=vec3(position.x-mouth.x,0.f,position.z-mouth.z);
    return radius-length(radial);
}

CMI_GEODE_FN bool cmiShaftFinished(float height,float mouth,float elapsed) {
    // 1200 fp32 additions of .05 can fall just short of 60.
    return height>=mouth || elapsed>=60.f-.001f;
}

CMI_GEODE_FN vec3 cmiShaftWaypoint(vec3 position,vec3 mouth,float radius,float scale,uint seed) {
    seed=(seed^(seed>>16u))*0x7feb352du;
    seed=(seed^(seed>>15u))*0x846ca68bu;
    seed^=seed>>16u;
    float angle=float(seed&65535u)*(6.283185307f/65536.f);
    float safe=max(0.f,radius-(.5f+.2475f*scale)*1.414213562f);
    vec3 radial=vec3(position.x-mouth.x,0.f,position.z-mouth.z);
    radial=radial+vec3(cos(angle),0.f,sin(angle))*min(.35f,safe*.25f);
    return mouth+radial*min(1.f,safe/max(.000001f,length(radial)));
}

// Grid origin and mouth in particle space. Descriptor = world Y origin, width,
// depth, one-based word address. No global search or per-member grid allocation.
CMI_GEODE_FN uint cmiShaftCell(CMI_GRID_PARAM vec4 grid,int x,int z) {
    if(x<0||z<0||x>=int(grid.y)||z>=int(grid.z))return 0u;
    uint address=uint(grid.w)-1u+uint(z)*uint(grid.y)+uint(x);
    return CMI_GRID_READ(address);
}

CMI_GEODE_FN bool cmiClearShaftCell(uint cell,float height) {
    return cell!=0u && height+.001f>=float(cell&65535u)-8192.f;
}

CMI_GEODE_FN float cmiShaftTarget(CMI_GRID_PARAM vec3 position,vec3 mouth,float radius,vec4 grid,
        float scale,uint seed,CMI_GEODE_OUT(vec3) goal) {
    goal=position;
    if(grid.w==0.f){
        float space=cmiShaftClearance(position,mouth,radius,grid.x);
        if(space>=0.f)goal=cmiShaftWaypoint(position,mouth,radius,scale,seed);
        return space;
    }
    if(position.y>=mouth.y)return -1.f;
    int x=int(floor(position.x-mouth.x)),z=int(floor(position.z-mouth.z));
    uint cell=cmiShaftCell(CMI_GRID_ARG grid,x,z);
    if(cell==0u)return -1.f;
    float height=position.y-grid.x;
    bool direct=cmiClearShaftCell(cell,height);
    if(!direct){
        if((cell>>16u)==0u || height<float(cell>>16u)-8192.f)return -1.f;
        bool found=false;
        for(int i=0;i<4;i++){
            int nx=x+(i==0?1:i==1?-1:0),nz=z+(i==2?1:i==3?-1:0);
            if(!cmiClearShaftCell(cmiShaftCell(CMI_GRID_ARG grid,nx,nz),height))continue;
            x=nx;z=nz;found=true;break;
        }
        if(!found)return -1.f;
    }
    vec3 center=vec3(mouth.x+float(x)+.5f,mouth.y,mouth.z+float(z)+.5f);
    float spread=max(0.f,min(.22f,.48f-.2475f*scale));
    float angle=float((seed*2654435761u)>>16u)*.0000958738f;
    goal=center+vec3(cos(angle),0.f,sin(angle))*spread;
    return direct?1.f:.5f;
}

// The horizontal leg stays below the overhang. Once inside the exit cell the
// caller latches ascent, even if separation later nudges the member sideways.
CMI_GEODE_FN vec3 cmiShaftLeg(vec3 position,vec3 goal,bool lateral) {
    vec3 delta=vec3(goal.x-position.x,0.f,goal.z-position.z);
    if(lateral&&dot(delta,delta)>.0324f)goal.y=position.y;
    return goal;
}
