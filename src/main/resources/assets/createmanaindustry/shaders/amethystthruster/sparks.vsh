#version 450 core
#define PLUME_VERTEX
#pragma cmi_include common.glsl

out vec2 sparkUv;
flat out vec3 sparkLight;

vec3 sparkPosition(float travel, float angle, float spread, float phase) {
    float width = (0.09 + 0.43 * pow(travel, 0.8)) * spread;
    angle += travel * 2.4 + sin(travel * 4.1 + phase) * 0.31;
    vec2 orbit = vec2(cos(angle), sin(angle)) * width;
    return vec3(orbit, 0.065 + travel * (plumeLength - 0.065));
}

flat out int shape;

vec3 spiral(float t, float seed, float arm) {
    float angle = arm * (8.6 * t + seed * 1.4) + arm * 1.57;
    float radius = .64 + (1. - t) * (1.6 + seed * .65);
    return vec3(cos(angle) * radius, sin(angle) * radius, (1. - t) * (seed * 3. - 1.5));
}

void localLight(Plume source, int particle) {
    float t = source.drift.x;
    float seed = hash11(source.sideSeed.w * 71. + float(particle));
    vec3 center = source.originSteps.xyz;
    mat3 basis = plumeBasis(source);
    vec2 uv = vertexCorner();
    sparkUv = uv;
    if (source.originSteps.w < -1.5) {
        shape = 1;
        float radius = (.085 + .1 * seed) * pow(.96, floor(source.drift.y));
        vec3 right = normalize(vec3(uViewProjection[0].x, uViewProjection[1].x, uViewProjection[2].x));
        vec3 up = normalize(vec3(uViewProjection[0].y, uViewProjection[1].y, uViewProjection[2].y));
        float a = seed * 6.283;
        vec2 v = mat2(cos(a),sin(a),-sin(a),cos(a)) * (2.*uv-1.);
        gl_Position = uViewProjection * vec4(center + radius * (right*v.x + up*v.y),1.);
        sparkLight = vec3(.537,.196,.722) * (.3 * (1.-t));
        return;
    }
    float arm = (particle & 1) == 0 ? 1. : -1.;
    float travel = clamp((t - seed * .14) * 2.4, 0., 1.);
    float pulse = exp(-pow(abs(t-.46)*10.,2.));
    vec3 head, tail;
    float width;
    vec3 color = particle % 4 == 0 ? vec3(1.,.57,.12) :
                 (arm > 0. ? vec3(.13,.68,1.) : vec3(.5,.26,1.));
    if (t < .46 && particle % 3 != 2) {
        head = spiral(travel,seed,arm);
        tail = spiral(max(0.,travel-.056),seed,arm);
        width = .014 + .026*travel;
    } else {
        float phase = 6.2831853 * float(particle) / source.axisSparks.w + source.sideSeed.w;
        float fade = max(0.,t-.4);
        vec3 dir = normalize(vec3(cos(phase),sin(phase),seed*2.-1.));
        float radius = .64 + fade*(particle % 3 == 2 ? 3.2 : 1.1+seed*1.5);
        head = dir * radius + vec3(0,0,fade*fade*1.7);
        tail = head - dir * (.08 + .37*pulse);
        width = .018 + .045*pulse;
    }
    head = center + basis*head;
    tail = center + basis*tail;
    vec3 lateral = cross(head-tail,-head);
    vec3 side = length(lateral) > 1e-6 ? normalize(lateral) : basis[0];
    gl_Position = uViewProjection * vec4(mix(tail,head,uv.x)+side*(2.*uv.y-1.)*width,1.);
    sparkLight = mix(color,vec3(.73,.96,1.),pulse*.8) * (.85+1.65*pulse) * (1.-smoothstep(.52,1.,t));
}

void main() {
    shape = 0;
    int plumeIndex = gl_InstanceID / maxSparksPerPlume;
    int particle = gl_InstanceID % maxSparksPerPlume;
    Plume plume = plumes[plumeIndex];
    if (particle >= int(plume.axisSparks.w)) {
        gl_Position = vec4(2, 2, 0, 1);
        sparkUv = vec2(0);
        sparkLight = vec3(0);
        return;
    }
    if (plume.originSteps.w < 0.) {
        localLight(plume,particle);
        return;
    }
    float id = float(particle) + plume.sideSeed.w * 89.0;
    float period = mix(0.22, 0.39, hash11(id + 6.1));
    float elapsed = uTime + hash11(id + 4.0) * period;
    float clock = mod(elapsed, period) / period;
    float generation = mod(floor(elapsed / period), 1024.0);
    float seed = id + generation * 7.73;
    float travel = pow(clock, 0.88);
    float fading = smoothstep(0.04, 0.19, travel) * (1.0 - smoothstep(0.48, 0.94, travel));
    float angle = hash11(seed + 2.1) * 6.2831853;
    float spread = mix(0.48, 1.32, hash11(seed + 0.61));
    float streak = mix(0.021, 0.081, hash11(seed + 15.0));
    float tail = max(0, travel - streak);
    mat3 basis = plumeBasis(plume);
    vec3 headPoint = sparkPosition(travel, angle, spread, seed);
    vec3 tailPoint = sparkPosition(tail, angle, spread, seed);
    headPoint.xy += tailDrift(plume, basis, travel);
    tailPoint.xy += tailDrift(plume, basis, tail);
    vec3 head = plume.originSteps.xyz + basis * headPoint;
    vec3 back = plume.originSteps.xyz + basis * tailPoint;
    vec3 toEye = -(head + back) * 0.5;
    vec3 lateral = cross(head - back, toEye);
    float scale = length(lateral);
    vec3 side = scale > 1e-6 ? lateral / scale : basis[0];
    float width = mix(0.010, 0.028, hash11(seed + 7.5));
    vec2 uv = vertexCorner();
    vec3 p = mix(back, head, uv.x) + side * (uv.y * 2.0 - 1.0) * width;
    gl_Position = uViewProjection * vec4(p, 1.0);
    sparkUv = uv;
    vec3 color = mix(vec3(0.20, 0.77, 1.0), vec3(0.68, 0.28, 1.0), travel);
    sparkLight = color * fading * mix(0.12, 0.42, hash11(seed + 9.7));
}
