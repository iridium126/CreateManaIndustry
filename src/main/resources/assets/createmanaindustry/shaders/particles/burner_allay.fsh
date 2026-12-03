uniform sampler2D uAllay;
uniform vec4 uFogColor;
uniform vec2 uFogRange;
in vec2 texCoord;
in float fogDistance;
layout(location = 0) out vec4 color;

void main() {
    vec4 texel = texture(uAllay, texCoord);
    if (texel.a <= 0.1) discard;
    float fog = smoothstep(uFogRange.x, max(uFogRange.x + 0.01, uFogRange.y), fogDistance);
    color = vec4(mix(texel.rgb, uFogColor.rgb, fog * uFogColor.a), texel.a);
}
