package com.iridium126.createmanaindustry.client.particles.engine;

import net.minecraft.world.phys.Vec3;

/** Integer translation shared by a simulation generation. Never cast before subtracting. */
public record ParticleSpace(int x, int y, int z) {
    public static final ParticleSpace ZERO = new ParticleSpace(0, 0, 0);
    private static final int GRID = 256, LIMIT = 192;

    public ParticleSpace follow(Vec3 camera) {
        if (Math.abs(camera.x - x) <= LIMIT && Math.abs(camera.y - y) <= LIMIT
                && Math.abs(camera.z - z) <= LIMIT) return this;
        return new ParticleSpace(snap(camera.x), snap(camera.y), snap(camera.z));
    }
    private static int snap(double v) { return (int) Math.floor(v / GRID + .5) * GRID; }

    public float localX(double v) { return (float)(v - x); }
    public float localY(double v) { return (float)(v - y); }
    public float localZ(double v) { return (float)(v - z); }
    public float localAxis(int axis, double value) {
        return (float)(value - (axis == 0 ? x : axis == 1 ? y : z));
    }
    public Vec3 local(Vec3 world) { return world.subtract(x, y, z); }
    public Vec3 world(Vec3 local) { return local.add(x, y, z); }

    // Render thread. A staged frame can fail before the pool swap.
    private static ParticleSpace previous = ZERO, current = ZERO, staged = ZERO;
    // Storm motion, terrain and surface effects share a stable coordinate system.
    // Keep the ordinary pool independent even when the camera leaves the Storm.
    private static ParticleSpace storm = ZERO;
    private static ParticleSpace previousEffects = ZERO, effects = ZERO, stagedEffects = ZERO;
    public static ParticleSpace effects() { return effects; }
    public static ParticleSpace stagedEffects() { return stagedEffects; }
    static ParticleSpace previousEffects() { return previousEffects; }

    public void bindDelta(int program, String uniform, ParticleSpace destination) {
        com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.setFloatUniform(
                program, uniform, x-destination.x, y-destination.y, z-destination.z);
    }
    public static ParticleSpace current() { return current; }
    public static ParticleSpace staged() { return staged; }
    public static ParticleSpace storm() { return storm; }
    public static void beginStorm(Vec3 anchor) { storm = ZERO.follow(anchor); }
    static void begin(Vec3 camera, boolean active) {
        staged = current.follow(camera);
        stagedEffects = active ? storm : staged;
    }
    static void commit() {
        previous = current;
        current = staged;
        previousEffects = effects;
        effects = stagedEffects;
    }
    static void abort() { staged = current; stagedEffects = effects; }
    static void reset() {
        previous = current = staged = ZERO;
        previousEffects = effects = stagedEffects = ZERO;
    }
    static ParticleSpace previous() { return previous; }
}
