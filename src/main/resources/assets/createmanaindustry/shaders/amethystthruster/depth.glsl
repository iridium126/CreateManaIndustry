layout(binding = 0) uniform sampler2D uSceneDepth;

float sceneDepth() {
    return texelFetch(uSceneDepth, ivec2(gl_FragCoord.xy), 0).r;
}

vec2 pixelNdc() {
    return gl_FragCoord.xy * (2.0 / vec2(textureSize(uSceneDepth, 0))) - 1.0;
}
