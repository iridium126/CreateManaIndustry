#version 150
in vec3 relativePosition;
uniform vec4 Shape;
uniform vec2 ProjectionStyle;
out float distanceToJulia;
uniform mat4 View, NearInverse, FarInverse;
uniform sampler2D OpaqueDepth, FarDepth, FarBlitDepth;
uniform int CullOpaque, CullFar;

bool opaqueInFront(mat4 inverseProjection, float ndcDepth, float surfaceDepth) {
    vec4 viewHit = inverseProjection * vec4(0.0, 0.0, ndcDepth, 1.0);
    float obstacle = -viewHit.z / viewHit.w;
    return obstacle > 0.0 && obstacle + max(0.05, surfaceDepth * 0.00002) < surfaceDepth;
}
void main() {
    if (CullOpaque != 0) {
        ivec2 pixel = ivec2(gl_FragCoord.xy);
        float z = texelFetch(OpaqueDepth, pixel, 0).r;
        if ((CullFar & 4) != 0) {
            float blit = texelFetch(FarBlitDepth, pixel, 0).r;
            if (blit > 0.0 && blit < 1.0) z = 1.0;
        }
        float surfaceDepth = -(View * vec4(relativePosition, 1.0)).z;
        if (z >= 0.0 && z < 1.0 && opaqueInFront(NearInverse, z * 2.0 - 1.0, surfaceDepth)) discard;
        if (z == 1.0 && CullFar != 0) {
            float farZ = texelFetch(FarDepth, pixel, 0).r;
            if (farZ > 0.0 && farZ < 1.0 && opaqueInFront(FarInverse, (CullFar & 2) != 0 ? farZ : farZ * 2.0 - 1.0, surfaceDepth)) discard;
        }
    }
    distanceToJulia=length(relativePosition);
    gl_FragDepth=min(.99999,distanceToJulia/max(.001,length(Shape.xyz)+2.0*Shape.w*ProjectionStyle.y));
}
