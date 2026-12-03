// Shared by GLSL, CUDA and HLSL. The host supplies rows of inclusive-low and
// exclusive-high world coordinates from the existing Partition domains.
CMI_PARTITION_FN float cmiPartitionContact(vec3 from, vec3 delta, vec3 lower, vec3 upper,
        float scale, int axis) {
    const float skin = .0001;
    float x[3] = {from.x, from.y, from.z};
    float d[3] = {delta.x, delta.y, delta.z};
    float lo[3] = {lower.x, lower.y, lower.z};
    float hi[3] = {upper.x, upper.y, upper.z};
    float bottom[3] = {-.175f * scale, 0.f, -.175f * scale};
    float top[3] = {.175f * scale, .6f * scale, .175f * scale};
    // A body already cut by any face may clear that partition. With swept
    // contact, ordinary updates can only be in this state for newly added
    // geometry (or if a body grew across the face).
    for (int i = 0; i < 3; i++) {
        int j = (i + 1) % 3, k = (i + 2) % 3;
        if (x[j] + top[j] <= lo[j] || x[j] + bottom[j] >= hi[j]
                || x[k] + top[k] <= lo[k] || x[k] + bottom[k] >= hi[k]) continue;
        for (int side = 0; side < 2; side++) {
            float face = side == 0 ? lo[i] : hi[i];
            if (x[i] + bottom[i] < face - skin && x[i] + top[i] > face + skin) return 2.;
        }
    }
    if (abs(d[axis]) < 1e-7) return 2.;
    int j = (axis + 1) % 3, k = (axis + 2) % 3;
    float reach = x[axis] + (d[axis] > 0. ? top[axis] : bottom[axis]);
    float time = 2.;
    for (int side = 0; side < 2; side++) {
        float face = side == 0 ? lo[axis] : hi[axis];
        float t = (face - reach) / d[axis];
        if (t < -skin || t > 1.) continue;
        t = clamp(t, 0., 1.);
        float a = x[j] + t * d[j], b = x[k] + t * d[k];
        if (a + top[j] < lo[j] || a + bottom[j] > hi[j]
                || b + top[k] < lo[k] || b + bottom[k] > hi[k]) continue;
        if ((a + top[j] <= lo[j] + skin && d[j] <= 0.) || (a + bottom[j] >= hi[j] - skin && d[j] >= 0.)
                || (b + top[k] <= lo[k] + skin && d[k] <= 0.) || (b + bottom[k] >= hi[k] - skin && d[k] >= 0.)) continue;
        if (t < time) time = t;
    }
    return time;
}

CMI_PARTITION_FN vec3 cmiPartitionMove(vec3 from, vec3 to, float scale, int count CMI_PARTITION_PARAMETERS) {
    vec3 remaining = to - from;
    for (int slide = 0; slide < 3; slide++) {
        float time = 1.;
        int axis = -1;
        for (int i = 0; i < count; i++) {
            vec3 lower = CMI_PARTITION_LOW(i), upper = CMI_PARTITION_HIGH(i);
            // Reject remote rows before testing the six finite faces.
            vec3 end = from + remaining;
            float margin = .6 * scale;
            if ((from.x < lower.x - margin && end.x < lower.x - margin) || (from.x > upper.x + margin && end.x > upper.x + margin)
                    || (from.y < lower.y - margin && end.y < lower.y - margin) || (from.y > upper.y + margin && end.y > upper.y + margin)
                    || (from.z < lower.z - margin && end.z < lower.z - margin) || (from.z > upper.z + margin && end.z > upper.z + margin))
                continue;
            for (int candidate = 0; candidate < 3; candidate++) {
                float contact = cmiPartitionContact(from, remaining, lower, upper, scale, candidate);
                if (contact < time) {
                    time = contact;
                    axis = candidate;
                }
            }
        }
        from = from + remaining * time;
        if (axis < 0) break;
        remaining = remaining * (1. - time);
        if (axis == 0) remaining.x = 0.;
        if (axis == 1) remaining.y = 0.;
        if (axis == 2) remaining.z = 0.;
    }
    return from;
}
