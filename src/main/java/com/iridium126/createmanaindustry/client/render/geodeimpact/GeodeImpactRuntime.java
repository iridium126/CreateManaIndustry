package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;
import com.iridium126.createmanaindustry.client.gpu.GpuCapabilities;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.client.render.shaderpack.WorldEffectState;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Client owner of the storm geode impact volume: pending events, at most two
 * fixed-step simulations, gas/light/raymarch dispatch, sparks and compositing.
 */
public final class GeodeImpactRuntime {
    public static final GeodeImpactRuntime INSTANCE = new GeodeImpactRuntime();
    private static final double DISSIPATE_TIME = 1.5;
    private static final float MAX_DISTANCE = 256f;
    private record Pending(Vec3 point, float power, int seed, GeodeImpactMode mode) {}

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final ArrayList<GeodeImpactState> impacts = new ArrayList<>(2);
    private final GeodeImpactSlots slots = new GeodeImpactSlots();
    private final Matrix4f viewProjection = new Matrix4f(), inverseViewProjection = new Matrix4f();
    private GeodeImpactGpu gpu;
    private GpuComputeState bindings;
    private boolean failed;
    private ClientLevel level;
    private long nextId = 1, lastPrepareToken = -1, frame;
    private long cameraToken = -1;
    private long lastNanos;
    private Vec3 camera = Vec3.ZERO, previousCamera, previousForward;
    private Frustum frustum;
    private boolean cameraCut;
    private int combined, combinedWidth, combinedHeight;
    private long combinedToken = -1;

    private GeodeImpactRuntime() {}

    /** Render-thread queue entry; validation happens on the next frame. */
    public boolean spawn(Vec3 point, float power, int seed, GeodeImpactMode mode) {
        var mc = Minecraft.getInstance();
        syncLevel(mc.level);
        if (!enabled(mc) || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)
                || !Float.isFinite(power)) return false;
        while (pending.size() >= 2) pending.removeFirst();
        pending.addLast(new Pending(point, power, seed, mode));
        return true;
    }

    /** Main-camera matrices for this frame; called at AFTER_SKY. */
    public void captureCamera(RenderLevelStageEvent event) {
        var mc = Minecraft.getInstance();
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        if (event.getCamera() != mc.gameRenderer.getMainCamera() || token <= 0 || token == cameraToken) return;
        syncLevel(mc.level);
        if (pending.isEmpty() && impacts.isEmpty()) return;
        cameraToken = token;
        frustum = event.getFrustum();
        viewProjection.set(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
        inverseViewProjection.set(viewProjection).invert();
        camera = event.getCamera().getPosition();
        var look = event.getCamera().getLookVector();
        Vec3 forward = new Vec3(look.x, look.y, look.z);
        if (previousCamera != null) {
            if (camera.distanceToSqr(previousCamera) > 64) cameraCut = true;
            else if (previousForward != null && previousForward.dot(forward) < .85) cameraCut = true;
        }
        previousCamera = camera;
        previousForward = forward;
    }

    public void render(RenderLevelStageEvent event) {
        var mc = Minecraft.getInstance();
        if (event.getCamera() != mc.gameRenderer.getMainCamera()) return;
        syncLevel(mc.level);
        if (!enabled(mc)) {
            if (gpu != null || !pending.isEmpty()) shutdown();
            return;
        }
        if (failed) return;
        if (pending.isEmpty() && impacts.isEmpty()) {
            lastNanos = 0;
            return;
        }
        // Advance off-screen simulations as well, so their queues and fixed-step clocks remain bounded.
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        if (token > 0 && token == cameraToken && !anyVisible() && pending.isEmpty()) prepareFrame(token, 0, 0, 0, 1, 1, 0, 0);
    }

    private void drawSparks(int depth, float sx, float sy, float jx, float jy) {
        try (var ignored = new WorldEffectState()) {
            gpu.beginSparkLayer(combined);
            try {
                RenderSystem.viewport(0, 0, combinedWidth, combinedHeight);
                RenderSystem.disableDepthTest();
                RenderSystem.depthMask(false);
                RenderSystem.disableCull();
                RenderSystem.enableBlend();
                RenderSystem.colorMask(true, true, true, false);
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
                RenderSystem.blendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);
                for (GeodeImpactState state : impacts) {
                    if (!hasSparks(state)) continue;
                    gpu.sparksDraw(state.sim, viewProjection, state.look.sparkCount(), combinedWidth, combinedHeight,
                            camera.x, camera.y, camera.z, state.visibility(), depth, sx, sy, jx, jy);
                }
            } finally {
                gpu.endSparkLayer();
            }
        }
    }

    private static boolean hasSparks(GeodeImpactState state) {
        return state.prepared && state.sim.sparks != 0 && state.simTime < GeodeImpactLook.SPARK_END;
    }

    private static boolean enabled(Minecraft mc) {
        return mc.level != null && ClientConfig.stormGeodeImpactEnabled;
    }

    private boolean prepareFrame(long token, int depthTexture, int width, int height, float sx, float sy, float jx, float jy) {
        if (token == lastPrepareToken) return !failed;
        if (!GpuCapabilities.current().openGl45()) return false;
        if (bindings == null) bindings = new GpuComputeState(false, true);
        bindings.capture();
        try {
            if (gpu == null) gpu = new GeodeImpactGpu();
            prepare(token,depthTexture,width,height,sx,sy,jx,jy);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            disable(failure);
            return false;
        } finally {
            bindings.restore();
        }
    }

    private void disable(Throwable failure) {
        failed = true;
        shutdown();
        CreateManaIndustry.LOGGER.warn("Geode impact volume unavailable", failure);
    }

    private void prepare(long token, int depthTexture, int width, int height, float sx, float sy, float jx, float jy) {
        lastPrepareToken = token;
        var scope = ParticleFrameStages.begin("geode.impact");
        boolean ok = false;
        try {
            var mc = Minecraft.getInstance();
            long now = System.nanoTime();
            double dt = lastNanos == 0 ? 0 : (now - lastNanos) / 1e9;
            lastNanos = now;
            boolean paused = frozen(mc.isPaused(), mc.level.tickRateManager().runsNormally());
            if (!paused) drainPending(mc);
            boolean depth = width > 0 && height > 0 && anyVisible() && GL11.glIsTexture(depthTexture);
            for (GeodeImpactState state : impacts) {
                var sim = state.sim;
                int steps = paused ? 0 : state.clock.advance(Math.min(dt, .25));
                if (!paused && state.simTime == 0 && steps == 0 && dt == 0) steps = 1;
                if (steps > 0 && rasterNeeded(state)) gpu.rasterize(sim);
                for (int i = 0; i < steps; i++) {
                    state.simTime += GeodeImpactClock.STEP;
                    if (state.simTime >= state.endTime) break;
                    gpu.step(sim, state, GeodeImpactClock.STEP_F, (float) state.simTime);
                    if (sim.sparks != 0 && state.simTime < GeodeImpactLook.SPARK_END) {
                        gpu.sparksUpdate(sim, state, GeodeImpactClock.STEP_F, (float) state.simTime);
                    }
                }
                if (state.simTime < state.endTime && steps > 0) gpu.lights(sim, state);
                state.prepared = depth && state.simTime > 0 && state.simTime < state.endTime && visible(state);
                if (state.prepared) {
                    sim.resize(width, height);
                    gpu.march(sim, state, inverseViewProjection, camera.x, camera.y, camera.z, frame, depthTexture, sx, sy, jx, jy);
                    gpu.temporal(sim, cameraCut);
                } else {
                    sim.historyValid = false;
                }
            }
            cleanupFinished();
            if (!paused) frame++;
            cameraCut = false;
            combineIfNeeded(token,depthTexture,sx,sy,jx,jy);
            ok = true;
        } finally {
            if (scope != null) scope.end(ok);
        }
    }

    private static boolean rasterNeeded(GeodeImpactState state) {
        if (state.rasterized && state.simTime < state.nextRaster) return false;
        state.rasterized = true;
        state.nextRaster = state.simTime + .5;
        return true;
    }

    /** Pause menu and /tick freeze both hold the simulation at its current frame. */
    static boolean frozen(boolean paused, boolean runsNormally) {
        return paused || !runsNormally;
    }

    private void drainPending(Minecraft mc) {
        if (pending.isEmpty()) return;
        var preset = GeodeImpactPreset.of(ClientConfig.stormGeodeImpactQuality);
        while (!pending.isEmpty() && slots.size() < 2) {
            var request = pending.removeFirst();
            long id = nextId++;
            var sim = new GeodeImpactSim(preset, request.point(), request.mode());
            var lease = leaseSections(sim.bounds, mc.level);
            impacts.add(new GeodeImpactState(id, request.point(), request.power(), request.seed(),
                    request.mode(), sim, lease));
            slots.admit(id);
            StormCollisionRuntime.retainImpact(lease);
        }
        if (!pending.isEmpty()) impacts.getFirst().dissipate(DISSIPATE_TIME);
    }

    private static List<Section> leaseSections(AABB bounds, ClientLevel level) {
        int x0 = (int) Math.floor(bounds.minX / 16), x1 = (int) Math.floor(bounds.maxX / 16);
        int z0 = (int) Math.floor(bounds.minZ / 16), z1 = (int) Math.floor(bounds.maxZ / 16);
        int y0 = Math.max(level.getMinSection(), (int) Math.floor(bounds.minY / 16));
        int y1 = Math.min(level.getMaxSection() - 1, (int) Math.floor(bounds.maxY / 16));
        if (y0 > y1) return List.of();
        var sections = new ArrayList<Section>((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1));
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            sections.add(new Section(x, y, z));
        }
        return sections;
    }

    private boolean visible(GeodeImpactState state) {
        return camera.distanceToSqr(state.point) <= (double) MAX_DISTANCE * MAX_DISTANCE
                && (frustum == null || frustum.isVisible(state.sim.bounds));
    }

    private boolean anyVisible() {
        for (GeodeImpactState state : impacts) if (visible(state)) return true;
        return false;
    }

    private GeodeImpactState nearestVisible() {
        GeodeImpactState nearest = null;
        double best = Double.MAX_VALUE;
        for (GeodeImpactState state : impacts) {
            if (!state.prepared) continue;
            double distance = camera.distanceToSqr(state.point);
            if (distance < best) {
                best = distance;
                nearest = state;
            }
        }
        return nearest;
    }

    private void combineIfNeeded(long token,int depth,float sx,float sy,float jx,float jy) {
        GeodeImpactState first = null, second = null;
        boolean sparks = false;
        for (GeodeImpactState state : impacts) {
            if (!state.prepared) continue;
            if (first == null) first = state;
            else if (second == null) second = state;
            sparks |= hasSparks(state);
        }
        if (first == null || (second == null && !sparks)) return;
        if (second != null && camera.distanceToSqr(first.point) > camera.distanceToSqr(second.point)) {
            var farther = first;
            first = second;
            second = farther;
        }
        // A configuration change can leave an older impact alive at a different resolution.
        int width = first.sim.marchW;
        int height = first.sim.marchH;
        if (second != null) {
            width = Math.max(width, second.sim.marchW);
            height = Math.max(height, second.sim.marchH);
        }
        ensureCombined(width, height);
        if (combined != 0) {
            gpu.combine(first.sim, second == null ? null : second.sim, combined, width, height);
            if (sparks) drawSparks(depth,sx,sy,jx,jy);
            combinedToken = token;
        }
    }

    private void ensureCombined(int width, int height) {
        if (combined != 0 && combinedWidth == width && combinedHeight == height) return;
        releaseCombined();
        combined = GeodeImpactGpu.texture2D(width, height, true);
        combinedWidth = width;
        combinedHeight = height;
        combinedToken = -1;
    }

    private int volumeTexture(long token) {
        if (combinedToken == token) return combined;
        GeodeImpactState nearest = nearestVisible();
        return nearest == null ? 0 : nearest.sim.out;
    }

    private void cleanupFinished() {
        for (var iterator = impacts.iterator(); iterator.hasNext(); ) {
            GeodeImpactState state = iterator.next();
            if (state.simTime < state.endTime) continue;
            state.sim.close();
            StormCollisionRuntime.releaseImpact(state.lease);
            slots.remove(state.id);
            iterator.remove();
        }
        if (impacts.isEmpty()) releaseCombined();
    }

    private void releaseCombined() {
        GpuObjectNames.deleteTexture(combined);
        combined = 0;
        combinedToken = -1;
    }

    private void syncLevel(ClientLevel current) {
        if (level == current) return;
        shutdown();
        level = current;
    }

    public void unload(ClientLevel unloaded) {
        if (level == unloaded) syncLevel(null);
    }

    /** F3+T and world teardown: every GPU field is rebuilt lazily. */
    public void reload() {
        shutdown();
        failed = false;
    }

    private void shutdown() {
        if (gpu != null) {
            for (GeodeImpactState state : impacts) {
                state.sim.close();
                StormCollisionRuntime.releaseImpact(state.lease);
            }
            gpu.close();
            gpu = null;
        } else {
            for (GeodeImpactState state : impacts) StormCollisionRuntime.releaseImpact(state.lease);
        }
        impacts.clear();
        pending.clear();
        slots.clear();
        releaseCombined();
        lastPrepareToken = -1;
        cameraToken = -1;
        lastNanos = 0;
        cameraCut = false;
        previousCamera = null;
        previousForward = null;
        frustum = null;
    }

    // ---- Iris native path ---------------------------------------------------

    public boolean irisEnabled() {
        var mc = Minecraft.getInstance();
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        return enabled(mc) && !failed && token > 0 && cameraToken == token
                && (lastPrepareToken == token ? volumeTexture(token) != 0
                : !pending.isEmpty() || anyVisible());
    }

    public boolean prepareForComposition(int depth,int width,int height,float sx,float sy,float jx,float jy) {
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        return token > 0 && token == cameraToken && !failed
                && prepareFrame(token,depth,width,height,sx,sy,jx,jy);
    }

    /** Camera-relative placement of one impact's light diffusion field. */
    record LightFrame(int texture, double originX, double originY, double originZ,
                      double blastX, double blastY, double blastZ, float gain) {}

    LightFrame lightFrame(int index) {
        if (index >= impacts.size()) return null;
        var state = impacts.get(index);
        float gain = state.spillGain();
        if (!state.prepared || gain <= 0) return null;
        var sim = state.sim;
        return new LightFrame(sim.farA, sim.originX - camera.x, sim.originY - camera.y, sim.originZ - camera.z,
                sim.blastX - camera.x, sim.blastY - camera.y, sim.blastZ - camera.z, gain);
    }

    public com.iridium126.createmanaindustry.client.render.shaderpack.ScreenEffectBounds.Rect screenBounds(
            org.joml.Matrix4fc clip, int width, int height) {
        com.iridium126.createmanaindustry.client.render.shaderpack.ScreenEffectBounds.Rect bounds = null;
        var corner = new org.joml.Vector4f();
        for (var impact : impacts) {
            if (!impact.prepared) continue;
            var box = impact.sim.bounds;
            // Light spill is sampled outside the simulated volume as well.
            double padding = GeodeImpactPreset.BOX_SIZE * .75;
            var projected = com.iridium126.createmanaindustry.client.render.shaderpack.ScreenEffectBounds.project(
                    clip, corner, width, height, box.minX - camera.x - padding, box.minY - camera.y - padding,
                    box.minZ - camera.z - padding, box.maxX - camera.x + padding, box.maxY - camera.y + padding,
                    box.maxZ - camera.z + padding);
            if (projected != null) bounds = bounds == null ? projected : bounds.union(projected);
        }
        return bounds;
    }

    public int irisVolume() {
        return lastPrepareToken == ClientGpuScene.INSTANCE.renderFrameToken() ? volumeTexture(lastPrepareToken) : 0;
    }
}
