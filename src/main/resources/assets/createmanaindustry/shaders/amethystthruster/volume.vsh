#version 450 core
#define PLUME_VERTEX
#pragma cmi_include common.glsl

flat out int plumeIndex;

void main() {
    plumeIndex = gl_InstanceID;
    Plume plume = plumes[plumeIndex];
    mat3 basis = plumeBasis(plume);
    vec2 drift = tailDrift(plume, basis, 1.0);
    vec2 lo = vec2(plumeRadius) * -1.0 + min(drift, vec2(0));
    vec2 hi = vec2(plumeRadius) + max(drift, vec2(0));
    vec2 lower = vec2(1e20);
    vec2 upper = vec2(-1e20);
    bool beforeNear = false;
    bool beyondNear = false;
    for (int i = 0; i < 8; ++i) {
        vec3 corner = vec3((i & 1) == 0 ? lo.x : hi.x, (i & 2) == 0 ? lo.y : hi.y,
            (i & 4) == 0 ? 0.0 : plumeLength);
        vec4 p = uViewProjection * vec4(plume.originSteps.xyz + basis * corner, 1.0);
        if (p.z + p.w > 0.0) {
            vec2 ndc = p.xy / p.w;
            lower = min(lower, ndc);
            upper = max(upper, ndc);
            beyondNear = true;
        } else {
            beforeNear = true;
        }
    }
    vec2 ndc = vec2(2.0);
    if (beyondNear) {
        if (beforeNear) {
            lower = vec2(-1);
            upper = vec2(1);
        }
        ndc = mix(clamp(lower, -1.0, 1.0), clamp(upper, -1.0, 1.0), vertexCorner());
    }
    gl_Position = vec4(ndc, 0, 1);
}
