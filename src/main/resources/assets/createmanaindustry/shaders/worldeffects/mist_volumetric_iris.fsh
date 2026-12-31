#version 450 core
// Iris gbuffer variant of mist_volumetric.
//
// NOTE for comment writers: never start a comment word with the hash symbol
// here — the shader preprocessor treats such tokens as injection markers, and
// an active marker makes glsl-processor hash every node while re-serializing,
// which crashes on this file's plain return statements (0.2.3).
//
// Identical to the vanilla shader (depth-based ray endpoint + march cutoff at
// the scene surface, so solid geometry fully occludes the fog behind it), but
// compiled as a separate program: MistIrisHook manipulates its sampler
// uniforms manually, and doing that on the shared vanilla program polluted the
// vanilla post pipeline after a shaderpack switch (red screen). Keeping a
// dedicated program isolates all hook-side state.

#pragma cmi_include world_effect_space.glsl

uniform sampler2D DiffuseSampler0;
uniform sampler2D DiffuseDepthSampler;

uniform int AtomizerCount;
uniform float AtomizerData[192]; // packed: camera-relative x,y,z,invRadiusSq,colorIndex,absorptionScale per source, max 32
uniform int PaletteCount;

uniform vec4 MistPalette[32]; // packed: r,g,b,emission per distinct fluid color
uniform float MistOpacity;
uniform float MistDensity;
uniform float MistStepScale;
uniform vec3 SunDirection;
uniform float CmiMistLight[64];
uniform int CmiMistLocalLight;
uniform float CmiMistDaylight = 1.0;
uniform float CmiMistTime;
uniform float CmiMistEmissionScale = 1.0;
uniform usamplerBuffer CmiMistTiles;
uniform samplerCubeArray CmiMistBlockers;
uniform samplerCubeArray CmiMistFineDepth;
// Cube layer (-1 pending, -2 empty), mip, fine pool, source has local rotation.
uniform vec4 CmiMistOcclusion[32];
uniform vec4 CmiMistRotation[32];
uniform sampler3D CmiMistField;
uniform vec4 CmiMistGrid[32]; // side, samples per block, elapsed seconds, atlas slot
uniform sampler2D CmiMistHalfVolume;
uniform sampler2D CmiMistHalfDepth;
uniform ivec2 CmiMistExtent;
uniform int CmiMistPass; // 0 direct, 1 integrate half size, 2 resolve and refine depth edges

// Tyndall effect — sun occlusion from the iris shadow map. Bound by
// MistIrisHook to shadowtex0 (the pack's directional-sun depth map).
uniform sampler2D ShadowMap0;
uniform int ShadowMapBound;          // 1 when ShadowMap0 is valid and bound
uniform mat4 ShadowModelView;
uniform mat4 ShadowProjection;
uniform float ShadowMapResolution;   // actual shadow texture width (texels)

// Pack shadow-map distortion (mirrors the shaderpack's own shadow.vsh). The pack
// renders its shadow map with these baked into gl_Position, so the mist sampling
// must apply the same remap. Photon ships 0.85 / 0.2; packs without distortion
// use 1.0 / 1.0. Populated from the active pack by MistIrisHook.
uniform float ShadowDistortion;
uniform float ShadowDepthScale;
uniform float ShadowMargin;
// 0 = no radial distortion (depth scale still applies), 1 = quartic (Photon SHADOW_DISTORTION),
// 2 = euclidean (Complementary shadowMapBias), 3 = logarithmic
// (Bliss BiasShadowProjection / Sildur Nearshadowplane — curve parameters in ShadowLogParams),
// 4 = Sundial log-tile (SHADOW_DISTORTION_STRENGTH in ShadowDistortion),
// 5 = linear-with-margin (iterationT SHADOW_MAP_BIAS: constant-bias linear length
// compression plus a 0.95 coordinate margin, depth rebuilt from the view-space z
// because the pack ignores the ortho z row — see the mode 5 branch below).
// 7 = scaled radial (Kappa/Vanilla Plus: length(coord*scale)*bias + (1-bias);
// ShadowDistortion carries scale*bias and ShadowMargin carries 1-bias).
uniform int ShadowDistortionMode;
uniform sampler2D CmiRtwWarp;
uniform vec4 ShadowLogParams; // mode 3 only: x = k, y = a, z = b, w = z scale

// Colored translucent shadows (the pack's TRANSLUCENT_COLORED_SHADOWS option):
// where ONLY translucent geometry blocks the sun, transmit the caster's
// shadowcolor0 tint instead of dropping to black — mirroring the pack's own
// three-sample fog stage (shadowtex0 / shadowtex1 / shadowcolor0).
uniform sampler2D ShadowMap1;   // shadowtex1 — opaque-only depth (unit 4)
uniform int ShadowMap1Bound;
uniform sampler2D ShadowColor0; // shadowcolor0 RGBA (unit 5)
uniform int ColoredShadows;     // pack option active and both samplers bound

// Output composition target: 0 = composite over the sampled scene colour
// (scene-colour packs' colortex0), 1 = premultiplied under-operator into the
// translucent layer (Bliss-family colortex2, stored at 0.1x with coverage alpha).
uniform int MistTargetMode;
// Translucent mode only: the pack's colortex4, whose texel (10,37).r carries the
// auto-exposure scalar its final composite multiplies the frame by. The Sundial
// HDR fold instead binds colortex7, whose texel (0,0).w holds the adapted
// average brightness its final composite multiplies by.
uniform sampler2D ExposureSampler;
uniform int ExposureBound; // 1 when ExposureSampler is bound to the pack's exposure buffer
// Exposure compensation formula selector: 0 = none (scene-colour packs),
// 1 = translucent-layer RMW (ExposureParams = texel xy, storage scale; ExposureRange = clamp),
// 2 = HDR fold — ExposureParams.x carries the resolved constant compensation scale.
uniform int ExposureMode;
uniform vec4 ExposureParams;
uniform vec2 ExposureRange;

// DEBUG: when 1, mist is colored by the shadow sample (green = lit, red =
// occluded) so the Tyndall occlusion can be verified visually.
uniform float CmiMistTyndallStrength = 1.0;
uniform int DebugShadowVisualization;

in vec2 texCoord;
layout(location = 0) out vec4 fragColor;
layout(location = 1) out float CmiMistDepth;

#define MAX_STEPS 32
#define NOISE_SCALE 0.25
#define PI 3.14159265359
#define ISOTROPIC_PHASE (0.25 / PI)
#define FBM_OCTAVES 2

// ---------------------------------------------------------------------------
// Hash functions (IQ / Dave Hoskins style, from Photon)
// ---------------------------------------------------------------------------

float hash1(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

// ---------------------------------------------------------------------------
// 3D Value noise
// ---------------------------------------------------------------------------

float valueNoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash1(i + vec3(0,0,0)), hash1(i + vec3(1,0,0)), f.x),
                   mix(hash1(i + vec3(0,1,0)), hash1(i + vec3(1,1,0)), f.x), f.y),
               mix(mix(hash1(i + vec3(0,0,1)), hash1(i + vec3(1,0,1)), f.x),
                   mix(hash1(i + vec3(0,1,1)), hash1(i + vec3(1,1,1)), f.x), f.y), f.z);
}

float fbm(vec3 p) {
    float f = 0.0;
    float amp = 0.5;
    float freq = 1.0;
    for (int i = 0; i < FBM_OCTAVES; i++) {
        f += amp * valueNoise(p * freq);
        freq *= 2.0;
        amp *= 0.5;
    }
    return f;
}

// ---------------------------------------------------------------------------
// Phase function (from Photon phase_functions.glsl)
// ---------------------------------------------------------------------------

float henyey_greenstein_phase(float nu, float g) {
    float gg = g * g;
    float denom = 1.0 + gg - 2.0 * g * nu;
    return (ISOTROPIC_PHASE - ISOTROPIC_PHASE * gg) * inversesqrt(denom) / denom;
}

// ---------------------------------------------------------------------------
// Sun elevation model + Tyndall occlusion (mirrors Photon global.glsl /
// light_color.glsl / raymarched.glsl)
// ---------------------------------------------------------------------------

float linear_step(float edge0, float edge1, float x) {
    return clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
}

float sqr(float x) {
    return x * x;
}

/** Photon quartic_length — sqrt(sqrt(x^4 + y^4)). */
float quartic_length(vec2 v) {
    return sqrt(sqrt(v.x * v.x * v.x * v.x + v.y * v.y * v.y * v.y));
}

/**
 * Remaps undistorted shadow clip coords into the shaderpack's distorted shadow
 * space, mirroring the pack's own distortion (Photon uses quartic_length with
 * SHADOW_DISTORTION, Complementary uses euclidean length with shadowMapBias,
 * Bliss uses a logarithmic length compression with its own k/a/b curve and a
 * z scale of 1/6). The pack renders its shadow map with this remap baked into
 * gl_Position, so skipping it samples the wrong texels (everything reads as
 * lit). Mode 0 carries no radial remap; its depth scale still applies (1.0 for
 * packs without any distortion, or Bliss' optional DH shadowmap mode which
 * removes the xy distortion while keeping the unconditional z /= 6).
 * Mode 5 carries its post-factor xy margin in ShadowMargin.
 * <p>
 * Extension point: to adapt a new pack's radial-length function, add a
 * {@code ShadowDistortionMode == N} branch here (matching the glslMode returned
 * by the pack's {@code ShadowDistortionConvention} on the Java side).
 */
vec3 distort_shadow_space(vec3 shadowClipPos) {
    if (ShadowDistortionMode == 0)
        return vec3(shadowClipPos.xy, shadowClipPos.z * ShadowDepthScale);
    if (ShadowDistortionMode == 3) {
        // Bliss / Sildur: distortFactor = log(len * b + a) * k; xy /= distortFactor;
        // depth is compressed separately by gl_Position.z /= 6.
        float logFactor = log(length(shadowClipPos.xy) * ShadowLogParams.z + ShadowLogParams.y)
                * ShadowLogParams.x;
        return vec3(shadowClipPos.xy / logFactor, shadowClipPos.z * ShadowLogParams.w);
    }
    if (ShadowDistortionMode == 4) {
        // Sundial: curve = log(S*len + 1)/log(S + 1), S = exp(strength) - 1. The
        // pack renders its opaque shadow tile at screen.xy = dir*curve*0.25 + 0.75
        // and compresses depth to z*0.1 + 0.5; expressed back in clip space (the
        // caller remaps with *0.5 + 0.5) that is dir*curve*0.5 + 0.5 and z*0.2.
        // Zero-length coords land on the tile centre, like the pack's own helper.
        float len = length(shadowClipPos.xy);
        float curve = log(ShadowDistortion * len + 1.0) / log(ShadowDistortion + 1.0);
        vec2 direction = len > 1e-5 ? shadowClipPos.xy / len : vec2(0.0);
        return vec3(direction * curve * 0.5 + 0.5, shadowClipPos.z * ShadowDepthScale);
    }
    if (ShadowDistortionMode == 7) {
        // Kappa / Vanilla Plus: factor = length(coord * scale) * bias + (1 - bias).
        // ShadowDistortion carries scale*bias and ShadowMargin carries 1-bias.
        float factor = length(shadowClipPos.xy) * ShadowDistortion + ShadowMargin;
        return vec3(shadowClipPos.xy / factor, shadowClipPos.z * ShadowDepthScale);
    }
    if (ShadowDistortionMode == 5) {
        // iterationT: linear length compression with a constant bias, then an
        // extra 0.95 margin on the distorted coordinates. Its shadow stage
        // rebuilds clip z as viewZ * (-m00 * 0.5) instead of using the ortho z
        // row, so strip the constant z offset from our clip z and rescale by
        // ShadowDepthScale (= -m00*0.5 / m22 of the live projection).
        float len = length(shadowClipPos.xy);
        float distortionFactor = len * ShadowDistortion + (1.0 - ShadowDistortion);
        float z = (shadowClipPos.z - ShadowProjection[3].z) * ShadowDepthScale;
        return vec3(shadowClipPos.xy / distortionFactor * ShadowMargin, z);
    }
    float l = ShadowDistortionMode == 2
            ? length(shadowClipPos.xy)
            : quartic_length(shadowClipPos.xy);
    float distortionFactor = l * ShadowDistortion + (1.0 - ShadowDistortion);
    return vec3(shadowClipPos.xy / distortionFactor, shadowClipPos.z * ShadowDepthScale);
}

/**
 * Sun transmission at a camera-relative offset rotated into light space: 1 where lit, 0 where blocked,
 * and — when the pack's TRANSLUCENT_COLORED_SHADOWS option is active — the
 * caster's shadowcolor0 colour where ONLY translucent geometry blocks the sun
 * (mirrors the pack's own three-sample fog stage). Built on the iris shadow
 * map like Photon's raymarch_air_fog shadow block: transform to shadow clip
 * space (ortho projection — no perspective divide), apply the pack's shadow
 * distortion, then compare the clip z against the packed depth. Out-of-bounds
 * shadow texels are treated as lit, so geometry outside the shadow frustum
 * never darkens the mist.
 */
vec3 sampleSunTransmission(vec3 lightOffset) {
    if (ShadowMapBound == 0 || ShadowMapResolution < 1.0)
        return vec3(1.0);

    vec3 shadowViewPos = lightOffset + ShadowModelView[3].xyz;
    vec3 shadowClipPos = vec3(ShadowProjection[0].x, ShadowProjection[1].y, ShadowProjection[2].z)
                       * shadowViewPos + ShadowProjection[3].xyz;
    vec3 shadowScreen;
    if (ShadowDistortionMode == 6) {
        float scale = ShadowProjection[0].x;
        shadowScreen = lightOffset * vec3(scale, scale, -scale * 0.5) * 0.5 + 0.5;
        float size = float(textureSize(CmiRtwWarp, 0).x);
        vec2 p = shadowScreen.xy * size - 0.5;
        ivec2 i = clamp(ivec2(p), ivec2(0), ivec2(int(size)-2));
        vec2 f = fract(p);
        vec2 warp = vec2(
            mix(texelFetch(CmiRtwWarp, ivec2(i.x, 0), 0).x, texelFetch(CmiRtwWarp, ivec2(i.x+1, 0), 0).x, f.x),
            mix(texelFetch(CmiRtwWarp, ivec2(i.y, 1), 0).x, texelFetch(CmiRtwWarp, ivec2(i.y+1, 1), 0).x, f.y));
        shadowScreen.xy += warp * 2.0 - 1.0;
    } else {
        shadowScreen = distort_shadow_space(shadowClipPos) * 0.5 + 0.5;
    }
    vec2 inBounds = step(vec2(0.0), shadowScreen.xy) * step(shadowScreen.xy, vec2(1.0));
    if (inBounds.x * inBounds.y < 0.5 || shadowScreen.z < 0.0 || shadowScreen.z > 1.0)
        return vec3(1.0);
    ivec2 texel = ivec2(clamp(shadowScreen.xy * ShadowMapResolution,
            0.0, ShadowMapResolution - 1.0));
    if (ColoredShadows == 3) return vec3(step(shadowScreen.z, texelFetch(ShadowMap1, texel, 0).x));
    float depth = texelFetch(ShadowMap0, texel, 0).x;
    float lit = step(shadowScreen.z, depth);
    if (lit > 0.5 || ColoredShadows == 0 || ShadowMap1Bound == 0)
        return vec3(lit);

    // Occluded per shadowtex0 — is the blocker opaque (shadowtex1) or a
    // translucent caster whose shadowcolor0 tint should transmit?
    float opaqueDepth = texelFetch(ShadowMap1, texel, 0).x;
    if (step(shadowScreen.z, opaqueDepth) < 0.5)
        return vec3(0.0); // blocked by opaque geometry — fully shadowed
    vec4 tint = texture(ShadowColor0, shadowScreen.xy);
    if (ColoredShadows == 2) return tint.a < 1.0 ? pow(max(tint.rgb, vec3(0.0)), vec3(2.2)) : vec3(0.0);
    if (tint.a >= 0.9)
        return vec3(0.0); // the pack treats near-opaque alpha as blocking
    return normalize(tint.rgb + 0.0001);
}

// ---------------------------------------------------------------------------
// Mist concentration at a world-space position (our custom model)
// ---------------------------------------------------------------------------

uint sourceMask(vec2 uv) {
    if (CmiMistExtent.x == 0)
        return AtomizerCount >= 32 ? 0xffffffffu : (1u << uint(AtomizerCount)) - 1u;
    ivec2 pixel = clamp(ivec2(uv * vec2(CmiMistExtent)), ivec2(0), CmiMistExtent - 1);
    ivec2 tile = pixel / 16;
    return texelFetch(CmiMistTiles, tile.y * ((CmiMistExtent.x + 15) / 16) + tile.x).r;
}

float linearDepth(float depth) {
    if (depth >= 1.0) return 64.0;
    vec4 view = CmiWorldCamera.IProjMat * vec4(0.0, 0.0, depth * 2.0 - 1.0, 1.0);
    return min(abs(view.z / view.w), 64.0);
}

bool mistVisible(int index, vec3 delta, float distance2) {
    vec4 info = CmiMistOcclusion[index];
    if (info.x < 0.0) return info.x < -1.5;
    if (distance2 < 1e-9) return true;
    if (info.w > 0.5) {
        vec4 q = CmiMistRotation[index];
        delta += 2.0 * cross(q.xyz, cross(q.xyz, delta) + q.w * delta);
    }
    vec4 coord = vec4(delta, info.x);
    float depth = info.z > 0.5 ? textureLod(CmiMistFineDepth, coord, 0.0).r
                               : textureLod(CmiMistBlockers, coord, info.y).r;
    return depth >= 1.0 || distance2 < depth * 65536.0;
}

float visibleDensity(int index, vec3 delta, float invR2) {
    float worldD2 = dot(delta, delta);
    float d2 = worldD2 * invR2;
    if (d2 >= 1.0) return 0.0;
    vec4 grid = CmiMistGrid[index];
    float weight = 1.0;
    float detour = 0.0;
    if (grid.x > 0.0) {
        vec3 local = delta;
        if (CmiMistOcclusion[index].w > 0.5) {
            vec4 q = CmiMistRotation[index];
            local += 2.0 * cross(q.xyz, cross(q.xyz, local) + q.w * local);
        }
        vec3 cell = clamp(local * grid.y + grid.x * 0.5, vec3(0.5), vec3(grid.x - 0.5));
        int slot = int(grid.w);
        vec3 origin = 66.0 * vec3(slot & 3, (slot >> 2) & 3, slot >> 4);
        vec4 field = textureLod(CmiMistField, (origin + cell) / vec3(264,264,132), 0.0);
        if (field.r < 0.001) return 0.0;
        // Never interpolate across a closed face into a disconnected cell.
        if (field.r < 0.999 && texelFetch(CmiMistField, ivec3(origin + cell), 0).r == 0.0) return 0.0;
        field.gba /= field.r;
        detour = field.g * (grid.x - 1.0) * 0.5 / grid.y;
        float front = smoothstep(0.0, 0.30, grid.z - field.a * 1.15);
        weight = field.r * mix(1.0,front,field.b);
        if (weight <= 0.0) return 0.0;
    }
    // A cube centered on the emitter only represents direct paths reliably.
    if (!mistVisible(index,delta,worldD2)) weight *= smoothstep(0.0,1.5,detour);
    return weight * max(0.0,1.0 - (sqrt(worldD2)+detour)*sqrt(invR2));
}

// Stratify along the view ray, never blur depth across a wall. Only the cheap
// visibility and radial falloff are supersampled, not lighting or FBM.
float segmentDensity(int index, vec3 delta, vec3 stride, float invR2) {
    return (visibleDensity(index, delta - stride, invR2)
          + visibleDensity(index, delta, invR2)
          + visibleDensity(index, delta + stride, invR2)) / 3.0;
}

struct MistMaterial {
    vec3 color;
    float concentration;
    float absorption;
    float emission;
    vec2 localLight;
};

MistMaterial materialAt(int index, float distanceSquared, uint outside) {
    int offset = 6 * index;
    int palette = clamp(int(AtomizerData[offset + 4] + 0.5), 0, max(PaletteCount - 1, 0));
    float concentration = 1.0 - sqrt(distanceSquared);
    vec4 material = MistPalette[palette];
    vec2 light = vec2(1.0, 0.0);
    if (CmiMistLocalLight != 0) light = vec2(CmiMistLight[index * 2], CmiMistLight[index * 2 + 1]);
    float absorption = (outside & (1u << uint(index))) != 0u ? 0.25 : AtomizerData[offset + 5];
    return MistMaterial(material.rgb, concentration, absorption, material.a, light);
}

vec4 integrateMist(vec2 uv, float sceneDepth, uint tiles) {
    vec3 camera = CmiWorldCamera.CameraPosition;
    vec4 view = CmiWorldCamera.IProjMat * (vec4(uv - CmiSceneRaster.zw, sceneDepth, 1.0) * 2.0 - 1.0);
    vec3 end = sceneDepth >= 1.0 ? viewDirFromUv(uv) * 48.0 : (CmiWorldCamera.IViewMat * (view / view.w)).xyz;
    float distance = length(end);
    if (distance < 1e-4) return vec4(0.0);
    vec3 ray = end / distance;
    float limit = min(distance, 64.0);
    float nearT = limit;
    float farT = 0.0;
    uint candidates = 0u;
    uint outside = 0u;
    for (uint bits = tiles; bits != 0u; bits &= bits - 1u) {
        int index = findLSB(bits);
        int o = index * 6;
        float inverseRadiusSquared = AtomizerData[o + 3];
        if (inverseRadiusSquared <= 0.0 || CmiMistOcclusion[index].x == -1.0) continue;
        vec3 offset = vec3(AtomizerData[o], AtomizerData[o + 1], AtomizerData[o + 2]);
        float centerT = dot(offset, ray);
        float perpendicular2 = max(0.0, dot(offset, offset) - centerT * centerT);
        float span2 = 1.0 / inverseRadiusSquared - perpendicular2;
        if (span2 <= 0.0) continue;
        float span = sqrt(span2);
        float first = max(0.0, centerT - span);
        float last = min(limit, centerT + span);
        if (last <= first) continue;
        nearT = min(nearT, first);
        farT = max(farT, last);
        candidates |= 1u << uint(index);
        if (AtomizerData[o+5] > 0.25 && visibleDensity(index,-offset,inverseRadiusSquared) <= 0.0)
            outside |= 1u << uint(index);
    }
    if (candidates == 0u) return vec4(0.0);

    // Segment integrals stay stable when quality changes the step length.
    int stepCount = clamp(int(ceil((farT - nearT) / max(0.32, MistStepScale * 2.7))), 3, MAX_STEPS);
    float segmentLength = (farT - nearT) / float(stepCount);
    vec2 pixel = CmiMistExtent.x > 0 ? uv * vec2(CmiMistExtent) : gl_FragCoord.xy;
    float phaseNoise = fract(52.9829189 * fract(dot(floor(pixel), vec2(0.06711056, 0.00583715))));
    float dither = (1.0 + phaseNoise) / 3.0;
    vec3 stride = ray * (segmentLength / 3.0);
    float t = nearT + segmentLength * dither;
    float viewToLight = dot(ray, SunDirection);
    float phase = 0.78 * henyey_greenstein_phase(viewToLight, 0.57)
                + 0.22 * henyey_greenstein_phase(viewToLight, -0.21);
    float sun = smoothstep(-0.04, 0.085, SunDirection.y) * CmiMistDaylight;
    vec3 sunlight = mix(vec3(1.0, 0.57, 0.29), vec3(1.0, 0.95, 0.88), smoothstep(0.04, 0.55, SunDirection.y));
    vec3 radiance = vec3(0.0);
    float transmission = 1.0;
    vec3 visibility = vec3(1.0);
    bool debugShadow = DebugShadowVisualization == 1 && ShadowMapBound != 0;
    bool shafts = ShadowMapBound != 0 && sun > 0.001 && CmiMistTyndallStrength > 0.0;
    vec3 lightRay = (shafts || debugShadow) ? mat3(ShadowModelView) * ray : vec3(0.0);
    float lastShadowT = -1000.0;
    float cycle = CmiMistTime * (2.0 * PI);
    vec3 wind = vec3(sin(cycle)*3.2, sin(cycle*2.0)*-0.95, (cos(cycle)-1.0)*2.0);

    for (int stepIndex = 0; stepIndex < stepCount; stepIndex++, t += segmentLength) {
        if (transmission < 0.01) break;
        vec3 position = camera + ray * t;
        vec2 best = vec2(1.0);
        ivec2 index = ivec2(-1);
        for (uint bits = candidates; bits != 0u; bits &= bits - 1u) {
            int i = findLSB(bits);
            int o = i * 6;
            vec3 offset = ray * t - vec3(AtomizerData[o], AtomizerData[o + 1], AtomizerData[o + 2]);
            float invR2 = AtomizerData[o + 3];
            float d2 = dot(offset, offset) * invR2;
            if (CmiMistOcclusion[i].x >= 0.0 || CmiMistGrid[i].x > 0.0) {
                float falloff = 1.0 - (segmentLength > 0.5 ? segmentDensity(i, offset, stride, invR2)
                                                          : visibleDensity(i, offset, invR2));
                d2 = falloff * falloff;
            } else if (d2 < best.y && !mistVisible(i, offset, dot(offset,offset))) continue;
            if (d2 >= best.y) continue;
            if (d2 < best.x) {
                best = vec2(d2, best.x);
                index = ivec2(i, index.x);
            } else if (d2 < best.y) {
                best.y = d2;
                index.y = i;
            }
        }
        if (index.x < 0) continue;
        MistMaterial material = materialAt(index.x, best.x, outside);
        if (index.y >= 0) {
            MistMaterial next = materialAt(index.y, best.y, outside);
            float w = 0.5 * (1.0 - smoothstep(0.0, 0.22, material.concentration - next.concentration));
            material.color = mix(material.color, next.color, w);
            material.absorption = mix(material.absorption, next.absorption, w);
            material.emission = mix(material.emission, next.emission, w);
            material.localLight = mix(material.localLight, next.localLight, w);
        }
        vec3 flow = position * NOISE_SCALE + wind;
        float noise = fbm(flow);
        float density = material.concentration * mix(0.53, 0.94, noise) * MistDensity;
        float extinction = density * 0.5 * material.absorption;
        float segmentT = exp(-extinction * segmentLength);
        // Exact homogeneous integral, including the zero-extinction limit.
        float integral = extinction > 1e-4 ? (1.0 - segmentT) / extinction : segmentLength;

        // Reuse only adjacent short samples. Long steps and gaps between
        // volumes need independent visibility to keep narrow beams distinct.
        if (debugShadow || (shafts && t - lastShadowT >= 0.75)) {
            visibility = sampleSunTransmission(lightRay * t);
            lastShadowT = t;
        }
        float sky = material.localLight.x;
        float block = material.localLight.y;
        float ambient = 0.15 + 0.41 * sky + 0.40 * block;
        // Native shadow maps already encode outdoor occlusion and translucent tint.
        float core = smoothstep(0.27, 0.92, material.concentration);
        float direct = sun * (0.38 + phase * 3.1);
        if (shafts) {
            float glow = clamp(material.emission * CmiMistEmissionScale, 0.0, 1.0);
            direct *= CmiMistTyndallStrength * (1.0 - 0.35 * core) * (1.0 - 0.30 * glow);
        } else {
            direct *= sky * sky;
        }
        vec3 scatter = material.color * (ambient + direct * sunlight * visibility);
        vec3 emission = material.color * material.emission * mix(0.32, 1.40, core) * (0.80 + 0.52 * noise);
        emission /= 1.0 + 0.26 * max(emission.r, max(emission.g, emission.b));
        vec3 lit = scatter + emission * CmiMistEmissionScale;
        if (debugShadow) {
            lit = max(visibility.r, max(visibility.g, visibility.b)) > 0.5
                    ? vec3(0.2, 1.0, 0.2) : vec3(1.0, 0.1, 0.1);
        }
        radiance += lit * (density * MistOpacity * integral * transmission);
        transmission *= segmentT;
    }
    return vec4(radiance, 1.0 - transmission);
}

vec4 resolveMist(vec2 uv, float depth, uint tiles) {
    if (tiles == 0u) return vec4(0.0);
    if (CmiMistPass != 2) return integrateMist(uv, depth, tiles);
    ivec2 size = textureSize(CmiMistHalfVolume, 0);
    vec2 pixel = uv * vec2(size) - 0.5;
    ivec2 origin = ivec2(floor(pixel));
    vec2 ratio = fract(pixel);
    float z = linearDepth(depth);
    vec4 result = vec4(0.0);
    vec2 alphaRange = vec2(1.0, 0.0);
    for (int i = 0; i < 4; i++) {
        ivec2 offset = ivec2(i & 1, i >> 1);
        ivec2 p = clamp(origin + offset, ivec2(0), size - 1);
        float sampleDepth = texelFetch(CmiMistHalfDepth, p, 0).r;
        if (abs(sampleDepth - z) > max(0.08, 0.025 * z))
            return integrateMist(uv, depth, tiles);
        vec2 weight = mix(1.0 - ratio, ratio, vec2(offset));
        vec4 fog = texelFetch(CmiMistHalfVolume, p, 0);
        alphaRange = vec2(min(alphaRange.x, fog.a), max(alphaRange.y, fog.a));
        if (alphaRange.y - alphaRange.x > 0.08 || (alphaRange.x == 0.0 && alphaRange.y > 0.002))
            return integrateMist(uv, depth, tiles);
        result += fog * (weight.x * weight.y);
    }
    return result;
}

void main() {
    // The half-size framebuffer clips the integration while the scene viewport stays intact.
    vec2 uv = CmiMistPass == 1 ? gl_FragCoord.xy / vec2((CmiMistExtent + 1) / 2) : texCoord;
    float sceneDepth = texture(DiffuseDepthSampler, uv * CmiSceneRaster.xy).r;
    uint mask = sourceMask(uv);
    vec4 accumulatedMist = resolveMist(uv, sceneDepth, mask);
    if (CmiMistPass == 1) {
        fragColor = accumulatedMist;
        CmiMistDepth = linearDepth(sceneDepth);
        return;
    }
    if (accumulatedMist.a == 0.0 && all(equal(accumulatedMist.rgb, vec3(0.0)))) {
        if (MistTargetMode == 4) discard;
        fragColor = MistTargetMode == 3 ? vec4(0.0) : texture(DiffuseSampler0, texCoord);
        return;
    }
    vec4 sceneColor = MistTargetMode == 4 ? vec4(0.0) : texture(DiffuseSampler0, texCoord);
    float transmittance = 1.0 - accumulatedMist.a;
    if (MistTargetMode == 4) {
        fragColor = vec4(accumulatedMist.rgb * CmiRadianceScale, 1.0 - transmittance);
        return;
    }
    if (MistTargetMode == 3) {
        // Raw premultiplied layer for albedo-gbuffer packs (iterationT): their
        // lighting pass merges this side buffer over the lit image itself
        // (composing here would be relit as surface albedo). rgb carries the
        // premultiplied radiance in calibrated units, a the coverage; the
        // pack-side merge applies the radiance unit scale.
        fragColor = vec4(accumulatedMist.rgb, accumulatedMist.a);
        return;
    }

    if (MistTargetMode == 1) {
        // Translucent-layer RMW (Bliss colortex2): the pack stores lit translucent
        // colour at 0.1x scale with a coverage alpha and merges it via
        // color*(1-a) + rgb*10. Compose the mist as an extra layer UNDER the
        // existing translucent content (premultiplied under-operator), keeping
        // the pack's storage scale:
        //   rgb_out = dst.rgb + mistPremult * 0.1 * (1 - dst.a)
        //   a_out   = dst.a   + mistA * (1 - dst.a)
        float covA = clamp(sceneColor.a, 0.0, 1.0);
        float mistA = clamp(accumulatedMist.a, 0.0, 1.0);
        // Bliss-family auto-exposure compensation: the pack's final composite
        // multiplies the frame by an exposure scalar (~0.02 at high noon,
        // approaching ~1 at night) read from colortex4 texel (10,37). Our mist
        // radiance is calibrated for the non-exposed pipelines of the other
        // packs, so pre-multiplying by the inverse cancels the exposure pass and
        // keeps the on-screen mist identical across all of them — automatically
        // tracking day/night, rain and caves through the pack's own metric.
        float sceneScale = 1.0;
        if (ExposureBound == 1) {
            ivec2 texel = min(ivec2(int(ExposureParams.x), int(ExposureParams.y)), textureSize(ExposureSampler, 0) - 1);
            float exposure = texelFetch(ExposureSampler, texel, 0).r;
            if (exposure > 0.001)
                sceneScale = clamp(1.0 / exposure, ExposureRange.x, ExposureRange.y);
        }
        // Only the radiance scales — the alpha stays a geometric coverage and
        // must not grow with scene brightness.
        vec3 outRGB = sceneColor.rgb + accumulatedMist.rgb * sceneScale * ExposureParams.z * (1.0 - covA);
        fragColor = vec4(outRGB, covA + mistA * (1.0 - covA));
        return;
    }

    // Sundial HDR fold (mode 2): pre-compensate only OUR added radiance with
    // the constant scale the pack's exposure multiply implies so the calibrated
    // mist brightness survives; the native scene part must stay untouched.
    vec3 mistRadiance = accumulatedMist.rgb;
    if (ExposureMode == 2)
        mistRadiance *= ExposureParams.x;
    fragColor = vec4(cmiEncodeScene(cmiDecodeScene(sceneColor.rgb) * transmittance + mistRadiance), accumulatedMist.a);
    fragColor.a = sceneColor.a;
}
