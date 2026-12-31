// Shared by OpenGL, OptiX and DXR. Each pair of 256-seat strands has a
// fixed identity, including while outer cones open out of the gather pose.
#ifndef CMI_STORM_FN
#define CMI_STORM_FN
#define CMI_STORM_OUT(T) out T
#define CMI_SPEAR_LOCAL
#endif
CMI_STORM_FN void cmiSpearPose(vec3 seat, int squad, float age,
                              CMI_STORM_OUT(vec3) pos, CMI_STORM_OUT(vec3) vel) {
    // 1 = vanguard, 2 = hub, 3..8 = rim. Time zero is the exact gather pose.
    float ramp = clamp(age / .15f, 0.f, 1.f);
    float thrust = squad == 1 ? 28.f : 12.f;
    float speed = thrust * ramp;
    float travel = thrust * (age - .075f * ramp * (2.f - ramp));
    float pitch = squad == 1 ? -.05f : -.15707963268f;
    float angle = pitch * travel, spin = pitch * speed;
    float c = cos(angle), s = sin(angle);
    float y = c * seat.y - s * seat.z, z = s * seat.y + c * seat.z;
    float vy = -spin * z, vz = spin * y;
    // Mirror alternate cones, including the derivative and strand handedness.
    if ((squad & 1) == 0) { z = -z; vz = -vz; }
    if (squad <= 2) {
        pos = vec3(travel + seat.x + (squad == 1 ? 2.f : -32.f), y, z);
        vel = vec3(speed, vy, vz);
        return;
    }

    // Rotate each rigid cone about the inner edge of its tail. The tilt
    // and its first derivative both vanish at the end of the opening.
    float u = clamp(age / 1.75f, 0.f, 1.f);
    float tilt = .5f * (1.f - u*u*(3.f - 2.f*u));
    float rate = -3.f * u * (1.f - u) / 1.75f;
    float ct = cos(tilt), st = sin(tilt);
    float forward = ct * seat.x + st * (9.25f + y);
    float radial = ct * y - st * seat.x;
    float vx = speed + st * vy + rate * (radial + 9.25f * ct);
    float vr = ct * vy - rate * (forward - 9.25f * st);
    radial += 21.5f;
    int k = squad - 3;
    float a = k == 0 ? 1.f : k == 3 ? -1.f : (k == 1 || k == 5 ? .5f : -.5f);
    float b = k == 0 || k == 3 ? 0.f : (k < 3 ? .86602540378f : -.86602540378f);
    pos = vec3(travel - 32.f + forward, a*radial - b*z, b*radial + a*z);
    vel = vec3(vx, a*vr - b*vz, b*vr + a*vz);
}
#ifdef CMI_SPEAR_LOCAL
#undef CMI_SPEAR_LOCAL
#undef CMI_STORM_OUT
#undef CMI_STORM_FN
#endif
