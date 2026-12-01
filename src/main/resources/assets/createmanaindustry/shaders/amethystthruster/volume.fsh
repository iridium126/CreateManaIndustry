#version 450 core
#pragma cmi_include common.glsl
#pragma cmi_include depth.glsl

flat in int plumeIndex;
layout(location = 0) out vec4 fragColor;

float valueNoise(vec3 p) {
    vec3 cell = floor(p);
    vec3 f = fract(p);
    vec3 s = f * f * (3.0 - 2.0 * f);
    float xy = dot(cell.xy, vec2(1.0, 57.0));
    // Wrap lattice indices, not the moving coordinates, to preserve interpolation at the seam.
    float k = xy + (mod(cell.z + 512.0, 1024.0) - 512.0) * 113.0;
    float next = xy + (mod(cell.z + 513.0, 1024.0) - 512.0) * 113.0;
    return mix(
        mix(mix(hash11(k), hash11(k + 1.0), s.x),
            mix(hash11(k + 57.0), hash11(k + 58.0), s.x), s.y),
        mix(mix(hash11(next), hash11(next + 1.0), s.x),
            mix(hash11(next + 57.0), hash11(next + 58.0), s.x), s.y), s.z);
}

// The volume lives in nozzle coordinates. Its broad vortices expand and slow down
// as they travel down the axis, while finer ridges persist around the bright core.
vec4 medium(vec3 p, float seed, vec2 driftEnd, bool detail) {
    float travel = p.z / plumeLength;
    p.xy -= driftEnd * travel * travel;
    float spread = smoothstep(0.03, 0.83, travel);
    float pulse = uTime * 8.3;
    float wakeTime = p.z * (1.7 + 0.12 * p.z) - pulse;
    vec2 eddy = vec2(sin(wakeTime * 1.48 + seed), cos(wakeTime * 1.1 - seed));
    vec2 wake = p.xy - eddy * (0.025 + 0.11 * spread) * smoothstep(0.0, 0.62, p.z);
    float angle = wakeTime * 0.54 + seed;
    mat2 twist = mat2(cos(angle), sin(angle), -sin(angle), cos(angle));
    vec2 swirl = twist * wake;
    float radius = length(wake);
    float outerWidth = (0.19 + 0.40 * spread) * (0.98 + 0.08 * sin(wakeTime * 1.2 + seed));
    if (radius > outerWidth * 1.25) return vec4(0);

    float coarse = valueNoise(vec3(swirl * 9.0 / (1.0 + spread), wakeTime * 0.65 + seed));
    float finer = detail ? valueNoise(vec3(swirl * 21.0, wakeTime * 1.30 - seed)) : 0.5;
    float ridge = 1.0 - abs(finer * 2.0 - 1.0);
    float folded = radius / outerWidth + (0.59 - coarse) * (0.20 + spread * 0.76);
    float cloud = 1.0 - smoothstep(0.45, 1.03, folded);
    float halo = 1.0 - smoothstep(0.64, 1.23, folded);
    float throat = smoothstep(0.0, 0.035, p.z);
    float tail = 1.0 - smoothstep(0.58, 1.0, travel);

    float constriction = (p.z - 0.42) * 2.3;
    float pinch = exp(-constriction * constriction);
    float coreWidth = (0.137 - 0.035 * pinch + 0.031 * spread) * (0.91 + 0.22 * coarse);
    float core = exp(-pow(radius / coreWidth, 2.0) * 1.5) * exp(-p.z * 0.71);
    float shockPhase = 9.0 * log(1.0 + p.z * 1.65) - 0.18 * sin(pulse * 0.52);
    float shock = 0.81 + 0.19 * cos(shockPhase - radius * 24.0);
    float knots = smoothstep(0.27, 0.78, coarse + 0.18 * finer);
    float strands = pow(ridge, 4.0) * cloud * knots;
    float turbulence = cloud * (0.11 + 1.21 * knots);
    float turn = wakeTime * 0.95 + seed;
    vec2 rail = vec2(sin(turn), cos(turn)) * (0.07 + 0.18 * spread);
    vec2 railA = (wake - rail) / (0.032 + 0.035 * spread);
    vec2 railB = (wake + rail * 1.24) / (0.041 + 0.072 * spread);
    float threads = exp(-dot(railA, railA)) * (0.3 + 0.7 * coarse)
        + exp(-dot(railB, railB)) * (0.15 + 0.65 * finer);
    threads *= (1.0 - smoothstep(0.48, 0.90, travel)) * smoothstep(0.0, 0.15, p.z);
    vec3 violet = mix(vec3(0.21, 0.13, 0.89), vec3(0.58, 0.28, 1.0), knots);
    vec3 sheath = mix(vec3(0.09, 0.56, 1.0), violet, smoothstep(0.14, 0.91, travel));
    vec3 hot = mix(vec3(1.02, 1.24, 1.30), vec3(0.15, 0.76, 1.10), smoothstep(0.10, 0.64, travel));
    vec3 glow = hot * core * shock * 5.4
        + sheath * (turbulence * 0.96 + strands * 1.30)
        + mix(vec3(0.26, 0.73, 1.06), sheath, spread) * threads * 2.9
        + violet * halo * 0.10;
    float sigma = core * 1.40 + turbulence * (0.43 + 0.86 * spread);
    return vec4(glow, sigma) * throat * tail;
}

bool rayInterval(vec3 origin, vec3 ray, vec3 lo, vec3 hi, inout float enter, inout float exitAt) {
    for (int i = 0; i < 3; ++i) {
        if (abs(ray[i]) < 1e-6) {
            if (origin[i] < lo[i] || origin[i] > hi[i]) return false;
        } else {
            vec2 ends = (vec2(lo[i], hi[i]) - origin[i]) / ray[i];
            enter = max(enter, min(ends.x, ends.y));
            exitAt = min(exitAt, max(ends.x, ends.y));
        }
    }
    return exitAt > enter;
}

void main() {
    Plume plume = plumes[plumeIndex];
    mat3 basis = plumeBasis(plume);
    vec2 ndc = pixelNdc();
    vec3 nearPoint = projectViewRay(ndc, 0.0);
    vec3 worldRay = normalize(nearPoint);
    vec3 localRay = transpose(basis) * worldRay;
    vec3 localEye = transpose(basis) * -plume.originSteps.xyz;
    vec2 drift = tailDrift(plume, basis, 1.0);
    vec3 lo = vec3(-plumeRadius + min(drift, vec2(0)), 0);
    vec3 hi = vec3(plumeRadius + max(drift, vec2(0)), plumeLength);
    float tNear = length(nearPoint);
    float depth = sceneDepth();
    float tFar = depth < 1.0 ? length(projectViewRay(ndc, depth)) : 128.0;
    if (!rayInterval(localEye, localRay, lo, hi, tNear, tFar)) discard;

    vec3 light = vec3(0);
    float transmittance = 1.0;
    int steps = min(32, max(8, int(plume.originSteps.w)));
    float dl = (tFar - tNear) / float(steps);
    // Static pixel jitter removes banding without flickering on a parked camera.
    float jitter = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    vec3 p = localEye + localRay * (tNear + dl * (0.25 + 0.50 * jitter));
    vec3 dp = localRay * dl;
    for (int i = 0; i < steps; ++i) {
        vec4 gas = medium(p, plume.sideSeed.w, drift, steps > 12);
        float attenuation = exp(-gas.a * dl);
        float segment = gas.a > 0.0001 ? (1.0 - attenuation) / gas.a : dl;
        light += gas.rgb * segment * transmittance;
        transmittance *= attenuation;
        if (transmittance < 0.02) break;
        p += dp;
    }
    // Compress along the color vector to preserve the blue-violet edges in bright regions.
    float peak = max(light.r, max(light.g, light.b));
    vec3 display = light * (0.96 / (1.0 + 0.56 * peak));
    fragColor = vec4(display, (1.0 - transmittance) * 0.64);
}
