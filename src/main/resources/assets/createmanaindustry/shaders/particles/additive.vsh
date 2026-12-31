layout(std430,binding=28) readonly buffer StarStateWrite {uint words[];} starState;
#pragma cmi_include chunks/starfall.glsl
// Additive billboard particle vertex shader. Draws via glDrawArraysIndirect:
// 6 vertices per instance (2 triangles), corner derived from gl_VertexID.
// Instances walk the additive permutation (orderAdd) written by keygen.comp —
// the frustum-culled dense list of visible additive particles. Per-instance
// data is fetched from the particle SSBO, presentation params (size/color
// curves, tint) from the emitter SSBO.
uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 uCamPos;
uniform vec3 uCamRight;
uniform vec3 uCamUp;

layout(std430, binding = BIND_POOL_WRITE) readonly buffer ParticleRead { vec4 data[]; } particles; // freshly written pool
layout(std430, binding = BIND_EMITTER) readonly buffer EmitterBuf { vec4 u[]; } emitters;
layout(std430, binding = BIND_ORDER_ADD) readonly buffer OrderAddBuf { uint order[]; } orderAdd;

out vec2 vUv;
out vec3 vColor;
out float vAlpha;
out float vDist;
// colorMode 4/5/6 (Hexcasting pigment/direct conjure and vine wheel) marker for the fsh:
// hexagonal cloud shape
flat out float vHex;
out vec4 vMana;
// camera-relative position, mana beam only: vDist interpolates linearly along the
// long core strip, so the fragment needs the exact position for a distance fade
out vec3 vManaRel;

#pragma cmi_include chunks/hex_color.glsl
#pragma cmi_include chunks/hex_record.glsl

float hash1(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

// The same cubic wheel interpolation used by Hex Spray. Keeping this in one
// helper makes the vine's deterministic sample use exactly the existing
// pigment-wheel colour path.
vec4 sampleHexWheel(uint hb, float phase) {
    float fIdx = clamp(phase, 0.0, 1.0) * 8.0;
    int wbase = min(7, int(floor(fIdx)));
    float tRaw = fract(fIdx);
    float t = hexCubic(tRaw);
    vec4 c0 = emitters.u[hb + 8u + uint(wbase)];
    vec4 c1 = emitters.u[hb + 8u + uint((wbase + 1) & 7)];
    return mix(c0, c1, t);
}

vec2 quadCorner(int v) {
    switch (v) {
        case 0: return vec2(0.0, 0.0);
        case 1: return vec2(1.0, 0.0);
        case 2: return vec2(0.0, 1.0);
        case 3: return vec2(0.0, 1.0);
        case 4: return vec2(1.0, 0.0);
        default: return vec2(1.0, 1.0);
    }
}

#pragma cmi_include chunks/shared_fate_draw.glsl
#pragma cmi_include chunks/mana_beam_draw.glsl

void main() {
    uint inst = orderAdd.order[gl_InstanceID];
    uint base = inst * 4u;
    vec4 p0 = particles.data[base + 0u];
    vec4 p1 = particles.data[base + 1u];
    vec4 p2 = particles.data[base + 2u];
    vec4 p3 = particles.data[base + 3u];

    uint eid = floatBitsToUint(p3.w);
    uint hb = eid * VEC4_PER_EMITTER;
    uint type = uint(emitters.u[hb].x);
    if (type == CMI_MANA_BEAM_TYPE) {
        cmiDrawManaBeam(p0, p1, p2, p3, quadCorner(gl_VertexID));
        return;
    }
    vMana = vec4(0);
    vManaRel = vec3(0);
    bool gold = type == CMI_GOLD_TYPE;
    float life = clamp(p3.x / max(p3.y, 1e-5), 0.0, 1.0);
    float spawnStyle=emitters.u[hb+17u].y;
    bool nativeHex=cmiNativeHexStyle(spawnStyle);
    float hexAge=floor(p3.x*20.+.0001);
    if(nativeHex)life=clamp(hexAge/max(1.,round(p3.y*20.)),0.,1.);
    if(abs(spawnStyle-9.0)<.25){cmiDrawFateRibbon(p1,true,quadCorner(gl_VertexID));return;}

    // size over lifetime (analytic curve, eased)
    float sizeStart = emitters.u[hb + 5u].z;
    float sizeEnd = emitters.u[hb + 5u].w;
    // pow(life, 0) at life=0 is undefined GLSL -- keep the exponent positive
    float sizeEase = max(emitters.u[hb + 6u].x, 0.001);
    float size = mix(sizeStart, sizeEnd, pow(life, sizeEase)) * p0.w;

    // color + alpha over lifetime (keyframe interpolation, blocks hb+8..hb+15)
    int cc = int(emitters.u[hb + 6u].z);
    cc = max(1, min(8, cc));
    vec3 col;
    float keyA = 1.0;
    if (cc <= 1) {
        vec4 c0 = emitters.u[hb + 8u];
        col = c0.rgb;
        keyA = c0.a;
    } else {
        float x = life * float(cc - 1);
        int i = min(cc - 2, int(floor(x)));
        float f = fract(x);
        vec4 c0 = emitters.u[hb + 8u + uint(i)];
        vec4 c1 = emitters.u[hb + 8u + uint(min(cc - 1, i + 1))];
        col = mix(c0.rgb, c1.rgb, f);
        keyA = mix(c0.a, c1.a, f);
    }
    float hexShape = 0.0;
    // colorMode (header 17.x): 4 = Hexcasting pigment wheel, 5 = direct
    // conjure RGB, 6 = deterministic random sample from the same wheel.
    // For wheel modes, the 8 keyframe slots hold a WHEEL sampled from the
    // caster's pigment at spray time (not
    // a life gradient): the phase is the particle's velocity direction
    // projected on the fixed gradient axis, cubic-eased between adjacent
    // wheel colors exactly like ADPigment.morphBetweenColors. The per-spray
    // time phase is baked into the samples (vanilla freezes each particle's
    // color at its spawn instant, so direction is the only live dimension
    // within one spray). Plus the exact ConjureParticle shrink: quadSize
    // ×= 0.96 per tick = e^(-ln(1/0.96)·20·age).
    float colorMode = emitters.u[hb + 17u].x;
    if (nativeHex) {
        col = cmiUnpackHexColor(p2.w);
        keyA = 0.3;
        hexShape = 1.0;
        size *= pow(.96,hexAge);
    } else if (colorMode > 5.5) {
        vec4 wheel = sampleHexWheel(hb, hash1(p3.z + 91.7));
        col = wheel.rgb;
        keyA = wheel.a;
        hexShape = 1.0;
        size *= exp(-0.816432 * p3.x);
    } else if (colorMode > 4.5) {
        // Direct conjure_particle freezes its ARGB color at construction time;
        // the original alpha byte is intentionally ignored by Hexcasting.
        col = p2.rgb;
        keyA = 0.3;
        hexShape = 1.0;
        size *= exp(-0.816432 * p3.x);
    } else if (colorMode > 3.5) {
        vec3 v = p1.xyz;
        float vlen = length(v);
        vec3 n = vlen > 1e-5 ? v / vlen : vec3(0.0, 1.0, 0.0);
        // MUST match HexSpecs.GRADIENT_DIR = normalize(0.3, 0.8, 0.5)
        float g = dot(n, normalize(vec3(0.3, 0.8, 0.5))) * 0.5 + 0.5;
        vec4 wheel = sampleHexWheel(hb, g);
        col = wheel.rgb;
        keyA = wheel.a;
        hexShape = 1.0;
        size *= exp(-0.816432 * p3.x);
    }
    if (colorMode < 4.5&&!gold&&!nativeHex)
        col *= p2.rgb;

    // per-emitter glow multiplier (header u[hb+6].w) — the additive brightness
    // is allowed to exceed 1.0 (saturates against the user's target while
    // still reading correctly through additive blending).
    float emitterGlow = emitters.u[hb + 6u].w;

    // camera-facing billboard corner (with per-particle roll)
    vec2 corner = quadCorner(gl_VertexID) - 0.5;
    float ang = p1.w;
    vec2 roll = vec2(cos(ang) * corner.x - sin(ang) * corner.y,
                     sin(ang) * corner.x + cos(ang) * corner.y);
    // The level stage model-view on NeoForge is the camera rotation only
    // (geometry is camera-relative). Apply the quad offset in camera space
    // so distant world coordinates cannot quantize the corners of a small sprite.
    bool sharedFate = abs(spawnStyle - 8.0) < .25;
    vec3 relativeCenter = cmiCameraRelative(type) ? p0.xyz : p0.xyz - uCamPos;
    vec3 right = uCamRight, up = uCamUp;
    // External Partition membrane particles encode the face axis in the otherwise unused velocity.
    if (sharedFate && p1.x >= 1.0) {
        int axis = int(p1.x) - 1;
        right = vec3(0);
        up = vec3(0);
        right[(axis+1)%3] = relativeCenter[axis] <= 0.0 ? 1.0 : -1.0;
        up[(axis+2)%3] = 1.0;
    }
    vec3 relativePos = relativeCenter + right * (roll.x * size) + up * (roll.y * size);
    vec4 clip = ProjMat * ModelViewMat * vec4(relativePos, 1.0);
    gl_Position = clip;

    vUv = corner + 0.5;
    vDist = length(relativePos);
    // alpha: per-particle intensity × keyframe alpha × lifetime fade × emitter glow
    // (additive allows >1.0 here; brightness is trimmed per-emitter in the headers)
    float intensity = nativeHex ? 1.0 : gold ? p3.z : colorMode > 4.5 ? abs(p2.w) : p2.w;
    vAlpha = intensity * keyA * (1.0 - life) * emitterGlow;
    vColor = col;
    if(gold)vAlpha*=smoothstep(0.,.08,life);
    vHex=gold?(p0.w>.07?3.:4.):hexShape;
}
