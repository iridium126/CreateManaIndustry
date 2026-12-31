// Use filtered distance only for heating and slip. Occupancy always uses the unfiltered plot.
layout(binding=10) uniform sampler3D uSurfaceDistance;
uniform float uSamples;
float surfaceGap(vec3 q,out vec3 uv){
    vec3 halfSize=vec3(textureSize(uSolidMask,0))*.5;
    vec3 outside=(abs(q-halfSize)-halfSize)*uPitch;
    float lower=max(outside.x,max(outside.y,outside.z));
    uv=.5+(q-halfSize)*uSamples/vec3(textureSize(uSurfaceDistance,0));
    if(lower>1.55)return lower;
    return max(lower,texture(uSurfaceDistance,uv).r);
}

vec3 surfaceNormal(vec3 uv){
    // Average over adjacent voxels at a step edge, keeping the broad shock continuous.
    vec3 d=max(vec3(1.),.19*uSamples/uPitch)/vec3(textureSize(uSurfaceDistance,0));
    vec3 g=vec3(texture(uSurfaceDistance,uv+vec3(d.x,0,0)).r-texture(uSurfaceDistance,uv-vec3(d.x,0,0)).r,
                texture(uSurfaceDistance,uv+vec3(0,d.y,0)).r-texture(uSurfaceDistance,uv-vec3(0,d.y,0)).r,
                texture(uSurfaceDistance,uv+vec3(0,0,d.z)).r-texture(uSurfaceDistance,uv-vec3(0,0,d.z)).r);
    g/=d*vec3(textureSize(uSurfaceDistance,0))*uPitch;
    return plotToTunnel()*g*inversesqrt(max(dot(g,g),1.e-9));
}
