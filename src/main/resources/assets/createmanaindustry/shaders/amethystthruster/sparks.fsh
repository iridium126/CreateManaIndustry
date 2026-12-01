#version 450 core
#pragma cmi_include depth.glsl

in vec2 sparkUv;
flat in vec3 sparkLight;
layout(location = 0) out vec4 fragColor;

void main() {
    if (gl_FragCoord.z > sceneDepth()) discard;
    float crossSection = 2.0 * sparkUv.y - 1.0;
    float edge = 1.0 - smoothstep(0.30, 1.0, abs(crossSection));
    float head = exp(-crossSection * crossSection * 6.5) * sparkUv.x;
    float lengthFade = smoothstep(0.0, 0.81, sparkUv.x) * (1.0 - smoothstep(0.86, 1.0, sparkUv.x));
    fragColor = vec4(sparkLight * (0.48 * edge + head) * lengthFade, 0.0);
}
