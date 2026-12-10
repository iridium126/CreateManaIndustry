uniform sampler2D uColors[8];
uniform sampler2D uLodDepth,uSceneDepth;
// Per-projection scalars instead of full matrices: a standard perspective
// projection maps view (x,y,z) to clip (P00*x + P20*z, P11*y + P21*z,
// P22*z + P32, -z), so ndc.z = -P22 + P32/d with d = -z the positive view
// depth, and the view position is d * ((ndc.xy + P2.xy) * invP00P11, -1).
// uLodRay/uSceneRay = (1/P00, 1/P11, P20, P21); uLodRange/uSceneRange =
// (P22, P32). StormLodGpu.extended() keeps P00/P11/P20/P21 and only rewrites
// P22/P32, so the LOD and scene rays coincide; both are still evaluated so the
// comparison stays exact if a projection ever differs in more than the depth
// range (jitter included).
uniform vec4 uLodRay,uSceneRay;
uniform vec2 uLodRange,uSceneRange;
uniform int uDepthOnly;
uniform int uWriteDepth;
// Bit i set = draw buffer i is active, so its colour fetch is the only one
// that can land in the framebuffer. Inactive slots still get a sampler bound
// (the fallback texture), so the fetch would be pure waste without this mask.
uniform int uAttachmentMask;
in vec2 texCoord;
layout(location=0) out vec4 color0;
layout(location=1) out vec4 color1;
layout(location=2) out vec4 color2;
layout(location=3) out vec4 color3;
layout(location=4) out vec4 color4;
layout(location=5) out vec4 color5;
layout(location=6) out vec4 color6;
layout(location=7) out vec4 color7;
void main(){
    float depth=texture(uLodDepth,texCoord).r;
    if(depth>=1.)discard;
    vec2 ndc=texCoord*2.-1.;
    float lodDistance=uLodRange.y/(depth*2.-1.+uLodRange.x);
    // projected = uSceneProjection * (view, 1): w = lodDistance, z = -P22*d + P32
    float sceneDepth=((uSceneRange.y-uSceneRange.x*lodDistance)/lodDistance)*.5+.5;
    bool representable=lodDistance>0. && sceneDepth>=0. && sceneDepth<1.;
    if(uDepthOnly!=0){
        if(!representable)discard;
        gl_FragDepth=sceneDepth;
        return;
    }
    float scene=texelFetch(uSceneDepth,ivec2(texCoord*vec2(textureSize(uSceneDepth,0))),0).r;
    if(scene<1.){
        float sceneDistance=uSceneRange.y/(scene*2.-1.+uSceneRange.x);
        vec2 lodRay=(ndc+uLodRay.zw)*uLodRay.xy;
        vec2 sceneRay=(ndc+uSceneRay.zw)*uSceneRay.xy;
        if(sceneDistance*sceneDistance*(dot(sceneRay,sceneRay)+1.)
                <=lodDistance*lodDistance*(dot(lodRay,lodRay)+1.))discard;
    }
    // Far colors remain visible, but an unrepresentable hit must never become
    // a false surface at the main camera's far plane. The direct path masks
    // depth writes off for this pass, so the export is skipped there instead
    // of paying a late-Z depth export for nothing.
    if(uWriteDepth!=0)gl_FragDepth=representable ? sceneDepth : scene;
    if((uAttachmentMask&1)!=0)color0=texture(uColors[0],texCoord);
    if((uAttachmentMask&2)!=0)color1=texture(uColors[1],texCoord);
    if((uAttachmentMask&4)!=0)color2=texture(uColors[2],texCoord);
    if((uAttachmentMask&8)!=0)color3=texture(uColors[3],texCoord);
    if((uAttachmentMask&16)!=0)color4=texture(uColors[4],texCoord);
    if((uAttachmentMask&32)!=0)color5=texture(uColors[5],texCoord);
    if((uAttachmentMask&64)!=0)color6=texture(uColors[6],texCoord);
    if((uAttachmentMask&128)!=0)color7=texture(uColors[7],texCoord);
}
