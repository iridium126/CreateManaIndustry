uniform sampler2D cmiOpaqueDepth;
uniform bool cmiDepthCull;
uniform mat4 cmiCullProjection;
uniform ivec2 cmiDepthExtent;

bool cmiDepthHidden(vec3 center, float radius) {
    // Do not reject bounds crossing the near plane or the edge of the supported raster.
    if (!cmiDepthCull || !(radius > 0.0)) return false;
    vec2 lo = vec2(1.0), hi = vec2(0.0);
    float nearest = 1.0e30;
    for (int i = 0; i < 8; i++) {
        vec3 offset = vec3((i & 1) != 0, (i & 2) != 0, (i & 4) != 0) * (2.0 * radius) - radius;
        vec4 clip = cmiCullProjection * vec4(center + offset, 1.0);
        if (clip.w <= 0.0 || clip.z <= -clip.w || any(isnan(clip)) || any(isinf(clip))) return false;
        vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
        lo = min(lo, uv);
        hi = max(hi, uv);
        nearest = min(nearest, clip.w);
    }
    ivec2 first = ivec2(floor(lo * vec2(cmiDepthExtent))) - 2;
    ivec2 last = ivec2(floor(hi * vec2(cmiDepthExtent))) + 2;
    if (any(lessThan(first, ivec2(0))) || any(greaterThanEqual(last, cmiDepthExtent))) return false;
    ivec2 size = textureSize(cmiOpaqueDepth, 0);
    // These mappings invert the integer partition at each mip, including odd sizes.
    first = ((first + 1) * size - 1) / cmiDepthExtent;
    last = ((last + 1) * size - 1) / cmiDepthExtent;
    int level = 0, levels = textureQueryLevels(cmiOpaqueDepth);
    while (level + 1 < levels && any(greaterThan(last - first, ivec2(2)))) {
        ivec2 next = textureSize(cmiOpaqueDepth, ++level);
        first = ((first + 1) * next - 1) / size;
        last = ((last + 1) * next - 1) / size;
        size = next;
    }
    float margin = max(0.05, nearest * 0.00002);
    for (int y = first.y; y <= last.y; y++)
        for (int x = first.x; x <= last.x; x++)
            if (!(texelFetch(cmiOpaqueDepth, ivec2(x, y), level).r + margin < nearest)) return false;
    return true;
}
