struct Plume {
    vec4 originSteps;
    vec4 axisSparks;
    vec4 sideSeed;
    vec4 drift;
};

layout(std430, binding = 0) readonly buffer Plumes {
    Plume plumes[];
};

uniform mat4 uViewProjection;
uniform mat4 uInverseViewProjection;
uniform float uTime;
const float plumeLength = 4.0;
const float plumeRadius = 0.80;
const int maxSparksPerPlume = 24;

float hash11(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    return fract(p * (p + p));
}

#ifdef PLUME_VERTEX
vec2 vertexCorner() {
    const vec2 corners[6] = vec2[6](
        vec2(0, 0), vec2(1, 0), vec2(1, 1),
        vec2(0, 0), vec2(1, 1), vec2(0, 1)
    );
    return corners[gl_VertexID];
}
#endif

mat3 plumeBasis(Plume plume) {
    return mat3(plume.sideSeed.xyz, cross(plume.axisSparks.xyz, plume.sideSeed.xyz),
        plume.axisSparks.xyz);
}

vec2 tailDrift(Plume plume, mat3 basis, float travel) {
    return (transpose(basis) * plume.drift.xyz).xy * travel * travel;
}

vec3 projectViewRay(vec2 ndc, float depth) {
    vec4 projected = uInverseViewProjection * vec4(ndc, depth * 2.0 - 1.0, 1.0);
    return projected.xyz / projected.w;
}
