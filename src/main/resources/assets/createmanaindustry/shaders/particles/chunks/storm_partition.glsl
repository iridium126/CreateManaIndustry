// Shared by GLSL, CUDA and HLSL. The host supplies rows of inclusive-low and
// exclusive-high world coordinates from the existing Partition domains.
CMI_PARTITION_FN vec3 cmiPartitionMin(vec3 a, vec3 b) {
    return vec3(min(a.x, b.x), min(a.y, b.y), min(a.z, b.z));
}

CMI_PARTITION_FN vec3 cmiPartitionMax(vec3 a, vec3 b) {
    return vec3(max(a.x, b.x), max(a.y, b.y), max(a.z, b.z));
}

CMI_PARTITION_FN bool cmiPartitionDisjoint(vec3 pathLow, vec3 pathHigh, vec3 lower, vec3 upper, float margin) {
    return pathHigh.x < lower.x - margin || pathLow.x > upper.x + margin
        || pathHigh.y < lower.y - margin || pathLow.y > upper.y + margin
        || pathHigh.z < lower.z - margin || pathLow.z > upper.z + margin;
}

CMI_PARTITION_FN bool cmiPartitionStraddles(vec3 from, vec3 lower, vec3 upper, float scale) {
    const float skin = .0001;
    float x[3] = {from.x, from.y, from.z};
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
            if (x[i] + bottom[i] < face - skin && x[i] + top[i] > face + skin) return true;
        }
    }
    return false;
}

CMI_PARTITION_FN float cmiPartitionContact(vec3 from, vec3 delta, vec3 lower, vec3 upper,
        float scale, int axis) {
    const float skin = .0001;
    float x[3] = {from.x, from.y, from.z};
    float d[3] = {delta.x, delta.y, delta.z};
    if (abs(d[axis]) < 1e-7) return 2.;
    float lo[3] = {lower.x, lower.y, lower.z};
    float hi[3] = {upper.x, upper.y, upper.z};
    float bottom[3] = {-.175f * scale, 0.f, -.175f * scale};
    float top[3] = {.175f * scale, .6f * scale, .175f * scale};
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
    float margin = .6 * scale;
    for (int slide = 0; slide < 3; slide++) {
        float time = 1.;
        int axis = -1;
        vec3 end = from + remaining;
        vec3 pathLow = cmiPartitionMin(from, end), pathHigh = cmiPartitionMax(from, end);
        for (int i = 0; i < count; i++) {
            vec3 lower = CMI_PARTITION_LOW(i), upper = CMI_PARTITION_HIGH(i);
            if (cmiPartitionDisjoint(pathLow, pathHigh, lower, upper, margin)
                    || cmiPartitionStraddles(from, lower, upper, scale)) continue;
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

// A reconstructed curve or an overlap escape can still cross a finite face.
// Check the candidate before it claims the attack's report slot.
CMI_PARTITION_FN bool cmiPartitionBlocksContact(vec3 from, vec3 contact, int count CMI_PARTITION_PARAMETERS) {
    vec3 delta = contact - from;
    vec3 pathLow = cmiPartitionMin(from, contact), pathHigh = cmiPartitionMax(from, contact);
    float start[3] = {from.x, from.y, from.z};
    float travel[3] = {delta.x, delta.y, delta.z};
    for (int i = 0; i < count; i++) {
        vec3 low = CMI_PARTITION_LOW(i), high = CMI_PARTITION_HIGH(i);
        if (cmiPartitionDisjoint(pathLow, pathHigh, low, high, 0.f)) continue;
        float lo[3] = {low.x, low.y, low.z};
        float hi[3] = {high.x, high.y, high.z};
        float entry = -1.e30f, exit = 1.e30f;
        for (int axis = 0; axis < 3; axis++) {
            float a = start[axis], d = travel[axis];
            if (d == 0.f) {
                if (a <= lo[axis] || a >= hi[axis]) { entry = 1.e30f; break; }
                continue;
            }
            float nearTime = ((d > 0.f ? lo[axis] : hi[axis]) - a) / d;
            float farTime = ((d > 0.f ? hi[axis] : lo[axis]) - a) / d;
            if (nearTime > entry) entry = nearTime;
            if (farTime < exit) exit = farTime;
            if (entry >= exit || entry > 1.f || exit < 0.f) break;
        }
        if (entry < exit && (entry >= 0.f ? entry <= 1.f : exit >= 0.f && exit <= 1.f))
            return true;
    }
    return false;
}
