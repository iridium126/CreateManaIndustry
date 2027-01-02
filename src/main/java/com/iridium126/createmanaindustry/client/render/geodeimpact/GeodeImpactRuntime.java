package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.GeodeImpactProfile;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionPages.Section;
import com.iridium126.createmanaindustry.client.allaystorm.StormCollisionRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.StormFormationClient;
import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeEffects;
import com.iridium126.createmanaindustry.client.gpu.GpuCapabilities;
import com.iridium126.createmanaindustry.client.gpu.state.GpuComputeState;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.particles.engine.ParticleFrameStages;
import com.iridium126.createmanaindustry.client.render.scene.ClientGpuScene;
import com.iridium126.createmanaindustry.client.render.shaderpack.ScreenEffectBounds;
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
import java.util.UUID;

/**
 * Shared frame and compositor for airborne and impacting geodes. Flights have
 * their own budget so they never wait for an old impact's smoke to clear.
 */
public final class GeodeImpactRuntime {
    public static final GeodeImpactRuntime INSTANCE = new GeodeImpactRuntime();
    private static final double DISSIPATE_TIME = 1.5;
    private static final float MAX_DISTANCE = 256f;
    private static final int MAX_LAUNCHES = 2;
    private record Pending(Vec3 point, GeodeImpactProfile profile, int seed, UUID uuid,
                           GeodeImpactBody body, GeodeLaunch source) {}

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final ArrayList<GeodeImpactState> impacts = new ArrayList<>(GeodeImpactSlots.CAPACITY);
    private final ArrayList<GeodeLaunch> launches = new ArrayList<>(MAX_LAUNCHES);
    // One extra, short-lived low-resolution smoke volume while both main slots are hot.
    private final GeodeVolume[] layers = new GeodeVolume[GeodeImpactSlots.CAPACITY + MAX_LAUNCHES + 1];
    private int layerCount;
    private double lastFlightTick = Double.NaN;
    private double flightDelta;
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
    public boolean spawn(Vec3 point, GeodeImpactProfile profile, int seed, UUID body) {
        var mc = Minecraft.getInstance();
        syncLevel(mc.level);
        if (mc.level == null || !ClientConfig.stormGeodeImpactEnabled || failed
                || !Double.isFinite(point.lengthSqr()) || !Float.isFinite(profile.power()) || !Float.isFinite(profile.radius())
                || !GpuCapabilities.current().openGl45()) return false;
        GeodeLaunch source = null;
        if (body != null) for (var flight : launches) {
            if (body.equals(flight.body) && flight.seed == seed) source = flight;
        }
        enqueue(point, profile, seed, body, source);
        return true;
    }

    private void enqueue(Vec3 point, GeodeImpactProfile profile, int seed, UUID body, GeodeLaunch source) {
        while (pending.size() >= GeodeImpactSlots.CAPACITY) pending.removeFirst();
        var snapshot = GeodeImpactBody.capture(source, point, profile.radius());
        pending.addLast(new Pending(point, profile, seed, body, snapshot,
                source != null && source.voxels == snapshot.cells() ? source : null));
    }

    public boolean previewStrike(Vec3 point, Vec3 right, float radius, float power, int seed, GeodeImpactMode mode) {
        if (!canLaunch() || !ClientConfig.stormGeodeImpactEnabled || !Double.isFinite(point.lengthSqr())
                || !(right.lengthSqr() > .99) || !(radius >= 2 && radius <= 12) || !(power >= 10 && power <= 20)) return false;
        var shot = GeodeLaunch.strike(point, right, radius, power, seed);
        shot.strikeMode = mode;
        admit(shot);
        return true;
    }

    public void launch(UUID body, Vec3 point, float radius, int seed) {
        if (body == null || !Float.isFinite(radius) || !Double.isFinite(point.lengthSqr()) || !canLaunch()) return;
        for (var launch : launches) if (body.equals(launch.body)) return;
        admit(GeodeLaunch.tracking(body, point, radius, seed));
    }

    public boolean previewLaunch(Vec3 eye, Vec3 look, Vec3 right, float radius, int seed) {
        if (!canLaunch() || !(radius >= 2 && radius <= 12) || !Double.isFinite(eye.lengthSqr())
                || !(right.cross(look).lengthSqr() > .99)) return false;
        admit(GeodeLaunch.preview(eye, look, right, radius, seed));
        return true;
    }

    private boolean canLaunch() {
        syncLevel(Minecraft.getInstance().level);
        return level != null && !failed && ClientConfig.stormGeodeLaunchEnabled && GpuCapabilities.current().openGl45();
    }

    private void admit(GeodeLaunch launch) {
        if (launches.size() == MAX_LAUNCHES) {
            var oldest = launches.removeFirst();
            if (oldest.sim != null) oldest.sim.close();
        }
        launches.add(launch);
    }

    public void stopLaunch(UUID body, int seed) {
        for (var launch : launches) {
            if (!launch.preview() && launch.seed == seed && (body == null || body.equals(launch.body))) launch.stop();
        }
    }

    public void plotChanged(ClientLevel source, UUID body) {
        if (source != level) return;
        for (int i = 0; i < launches.size(); i++) {
            var launch = launches.get(i);
            if (body.equals(launch.body) && launch.emitting()) launch.plotDirty = true;
        }
    }

    private void trackFlights(float partial, boolean paused) {
        double tick = level.getGameTime() + (double) partial;
        flightDelta = paused || Double.isNaN(lastFlightTick) ? 0 : Math.max(0, tick - lastFlightTick) / 20;
        lastFlightTick = tick;
        for (int i = launches.size() - 1; i >= 0; i--) {
            var launch = launches.get(i);
            if (!paused) {
                var pose = launch.preview() || !launch.emitting() ? null
                        : StormFormationClient.flightPose(launch.body, partial, launch.plotDirty ? null : launch.voxels);
                launch.advance(flightDelta, pose);
                if (launch.target != null && !launch.emitting() && ClientConfig.stormGeodeImpactEnabled) {
                    StormGeodeEffects.playImpact(launch.target, launch.strikePower, launch.strikeMode == GeodeImpactMode.STEAM);
                    enqueue(launch.target, GeodeImpactProfile.of(launch.scale * 2, launch.strikePower,
                            launch.strikeMode == GeodeImpactMode.STEAM, GeodeImpactProfile.DEFAULT_LIMIT), launch.seed, null, launch);
                    launch.target = null;
                }
            }
            if (!ClientConfig.stormGeodeLaunchEnabled || launch.expired()) {
                if (launch.sim != null) launch.sim.close();
                launches.remove(i);
            }
        }
        if (launches.isEmpty()) {
            lastFlightTick = Double.NaN;
            if (impacts.isEmpty()) {
                clearLayers();
                releaseCombined();
            }
        }
    }

    /** Main-camera matrices for this frame; called at AFTER_SKY. */
    public void captureCamera(RenderLevelStageEvent event) {
        var mc = Minecraft.getInstance();
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        if (event.getCamera() != mc.gameRenderer.getMainCamera() || token <= 0 || token == cameraToken) return;
        syncLevel(mc.level);
        if (level == null) return;
        if (!ClientConfig.stormGeodeImpactEnabled && (!impacts.isEmpty() || !pending.isEmpty())) clearImpacts();
        if (!launches.isEmpty()) trackFlights(event.getPartialTick().getGameTimeDeltaPartialTick(true),
                frozen(mc.isPaused(), level.tickRateManager().runsNormally()));
        if (pending.isEmpty() && impacts.isEmpty() && launches.isEmpty()) return;
        cameraToken = token;
        frustum = event.getFrustum();
        viewProjection.set(event.getProjectionMatrix()).mul(event.getModelViewMatrix());
        inverseViewProjection.set(viewProjection).invert();
        camera = event.getCamera().getPosition();
        for (var launch : launches) {
            if (launch.sim != null && !visible(launch)) launch.sim.historyValid = false;
        }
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
        if (pending.isEmpty() && impacts.isEmpty() && launches.isEmpty()) {
            lastNanos = 0;
            return;
        }
        // Only stationary impacts need off-screen GPU ticks. Flights expire on the game clock.
        long token = ClientGpuScene.INSTANCE.renderFrameToken();
        if (token > 0 && token == cameraToken && !impacts.isEmpty() && !anyVisible() && pending.isEmpty())
            prepareFrame(token, 0, 0, 0, 1, 1, 0, 0);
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
                for (int i = 0; i < layerCount; i++) {
                    var state = layers[i];
                    if (state.sparkCount() > 0)
                        gpu.sparksDraw(state, viewProjection, combinedWidth, combinedHeight,
                                camera.x, camera.y, camera.z, depth, sx, sy, jx, jy);
                }
            } finally {
                gpu.endSparkLayer();
            }
        }
    }

    private static boolean enabled(Minecraft mc) {
        return mc.level != null && (ClientConfig.stormGeodeImpactEnabled || ClientConfig.stormGeodeLaunchEnabled);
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
        CreateManaIndustry.LOGGER.warn("Geode volume unavailable", failure);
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
            clearLayers();
            boolean depth = width > 0 && height > 0 && anyVisible() && GL11.glIsTexture(depthTexture);
            for (var launch : launches) {
                launch.prepared = depth && visible(launch);
                if (!launch.prepared) {
                    if (launch.sim != null) launch.sim.historyValid = false;
                    continue;
                }
                if (launch.sim == null) {
                    if (paused || !launch.emitting()) {
                        launch.prepared = false;
                        continue;
                    }
                    launch.sim = new GeodeImpactSim(GeodeImpactPreset.of(ClientConfig.stormGeodeImpactQuality));
                }
                int steps = launch.simTime == 0 ? 1 : launch.clock.advance(flightDelta);
                simulate(launch, steps, Double.POSITIVE_INFINITY);
                addLayer(launch);
            }
            for (GeodeImpactState state : impacts) {
                int next = state.desiredStage();
                if (!paused && next != state.stage) gpu.coarsen(state, next);
                var sim = state.sim;
                int steps = paused ? 0 : state.clock.advance(Math.min(dt, .25), state.stepSeconds());
                if (!paused && state.simTime == 0 && steps == 0) steps = 1;
                if (steps > 0 && rasterNeeded(state)) gpu.rasterize(sim);
                if (steps > 0 && state.bodyId != null && state.stage == 0)
                    GeodeFragmentRenderer.collect(state, mc.getTimer().getGameTimeDeltaPartialTick(true));
                simulate(state, steps, state.endTime);
                state.prepared = depth && state.simTime > 0 && state.simTime < state.endTime && visible(state);
                if (state.prepared) addLayer(state);
                else sim.historyValid = false;
            }
            cleanupFinished();
            for (int i = 0; i < layerCount; i++) {
                var layer = layers[i];
                layer.sim.resize(width, height);
                gpu.march(layer, inverseViewProjection, camera.x, camera.y, camera.z, frame, depthTexture, sx, sy, jx, jy);
                gpu.temporal(layer.sim, cameraCut);
            }
            if (!paused) frame++;
            cameraCut = false;
            combineIfNeeded(token,depthTexture,sx,sy,jx,jy);
            ok = true;
        } finally {
            if (scope != null) scope.end(ok);
        }
    }

    private void simulate(GeodeVolume state, int steps, double endTime) {
        for (int i = 0; i < steps; i++) {
            state.simTime += state.stepSeconds();
            if (state.simTime >= endTime) return;
            gpu.step(state);
            if (state.sparkCount() > 0) gpu.sparksUpdate(state);
        }
        if (steps > 0) gpu.lights(state);
    }

    private static boolean rasterNeeded(GeodeImpactState state) {
        if (state.simTime < state.nextRaster) return false;
        long revision = StormCollisionRuntime.impactRevision();
        if (state.rasterRevision == revision) return false;
        state.rasterRevision = revision;
        // The crater is committed over several ticks after the body removal.
        state.nextRaster = state.simTime + (state.simTime < 1 ? .1 : state.stage == 0 ? .5 : 1.);
        return true;
    }

    /** Pause menu and /tick freeze both hold the simulation at its current frame. */
    static boolean frozen(boolean paused, boolean runsNormally) {
        return paused || !runsNormally;
    }

    private void drainPending(Minecraft mc) {
        if (pending.isEmpty()) return;
        var preset = GeodeImpactPreset.of(ClientConfig.stormGeodeImpactQuality);
        while (!pending.isEmpty()) {
            var request = pending.removeFirst();
            long id = nextId++;
            long retiring = slots.admit(id);
            if (retiring != -1) {
                if (impacts.size() > GeodeImpactSlots.CAPACITY) release(impacts.removeLast());
                var old = impacts.removeFirst();
                old.dissipate(DISSIPATE_TIME);
                if (old.stage < 3) gpu.coarsen(old, 3);
                impacts.add(old);
            }
            var look = GeodeImpactLook.of(request.profile());
            var mode = GeodeImpactMode.of(request.profile().wet());
            var sim = new GeodeImpactSim(preset, request.point(), mode, look);
            var lease = leaseSections(sim.bounds, mc.level);
            var state = new GeodeImpactState(id, request.point(), request.body(), look, request.seed(),
                    mode, sim, lease);
            state.bodyId = request.uuid();
            impacts.add(slots.size() - 1, state);
            StormCollisionRuntime.retainImpact(lease);
            var source = request.source();
            if (source != null && launches.contains(source) && source.sim != null && source.simTime > 0)
                gpu.transfer(source, state);
        }
    }

    private void release(GeodeImpactState state) {
        state.sim.close();
        StormCollisionRuntime.releaseImpact(state.lease);
        slots.remove(state.id);
    }

    private static List<Section> leaseSections(AABB bounds, ClientLevel level) {
        int x0 = (int) Math.floor(bounds.minX / 16), x1 = (int) Math.floor(bounds.maxX / 16);
        int z0 = (int) Math.floor(bounds.minZ / 16), z1 = (int) Math.floor(bounds.maxZ / 16);
        int y0 = Math.max(StormCollisionRuntime.minStaticSection(level), (int) Math.floor(bounds.minY / 16));
        int y1 = Math.min(StormCollisionRuntime.maxStaticSection(level) - 1, (int) Math.floor(bounds.maxY / 16));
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

    private boolean visible(GeodeLaunch launch) {
        return launch.bounds != null && camera.distanceToSqr(launch.center()) <= (double) MAX_DISTANCE * MAX_DISTANCE
                && (frustum == null || frustum.isVisible(launch.bounds));
    }

    private boolean anyVisible() {
        for (var launch : launches) if (visible(launch)) return true;
        for (GeodeImpactState state : impacts) if (visible(state)) return true;
        return false;
    }

    private void clearLayers() {
        java.util.Arrays.fill(layers, 0, layerCount, null);
        layerCount = 0;
    }

    private void addLayer(GeodeVolume state) {
        double distance = camera.distanceToSqr(state.center());
        int at = layerCount++;
        while (at > 0 && camera.distanceToSqr(layers[at - 1].center()) > distance) {
            layers[at] = layers[at - 1];
            at--;
        }
        layers[at] = state;
    }

    private void combineIfNeeded(long token, int depth, float sx, float sy, float jx, float jy) {
        if (layerCount == 0 || (layerCount == 1 && layers[0].sparkCount() == 0)) return;
        int width = 0, height = 0;
        boolean sparks = false;
        for (int i = 0; i < layerCount; i++) {
            sparks |= layers[i].sparkCount() > 0;
            width = Math.max(width, layers[i].sim.marchW);
            height = Math.max(height, layers[i].sim.marchH);
        }
        ensureCombined(width, height);
        gpu.combine(layers, layerCount, combined, width, height);
        if (sparks) drawSparks(depth, sx, sy, jx, jy);
        combinedToken = token;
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
        return layerCount == 0 ? 0 : layers[0].sim.out;
    }

    private void cleanupFinished() {
        for (var iterator = impacts.iterator(); iterator.hasNext(); ) {
            GeodeImpactState state = iterator.next();
            if (state.simTime < state.endTime) continue;
            release(state);
            iterator.remove();
        }
        if (impacts.isEmpty() && launches.isEmpty()) releaseCombined();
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

    private void clearImpacts() {
        clearLayers();
        for (var state : impacts) release(state);
        impacts.clear();
        pending.clear();
        slots.clear();
        releaseCombined();
    }

    private void shutdown() {
        clearImpacts();
        for (var launch : launches) if (launch.sim != null) launch.sim.close();
        launches.clear();
        lastFlightTick = Double.NaN;
        if (gpu != null) gpu.close();
        gpu = null;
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
                      double blastX, double blastY, double blastZ, float gain, double side) {}

    LightFrame lightFrame(int index) {
        if (index >= impacts.size()) return null;
        var state = impacts.get(index);
        float gain = state.spillGain();
        if (!state.prepared || gain <= 0) return null;
        var sim = state.sim;
        return new LightFrame(sim.farA, sim.originX - camera.x, sim.originY - camera.y, sim.originZ - camera.z,
                sim.blastX - camera.x, sim.blastY - camera.y, sim.blastZ - camera.z, gain, state.look.side());
    }

    public ScreenEffectBounds.Rect screenBounds(
            org.joml.Matrix4fc clip, int width, int height) {
        ScreenEffectBounds.Rect bounds = null;
        var corner = new org.joml.Vector4f();
        for (int i = 0; i < layerCount; i++) {
            var state = layers[i];
            var box = state instanceof GeodeLaunch launch ? launch.bounds : state.sim.bounds;
            // Only stationary impacts sample spill outside the volume.
            double padding = state instanceof GeodeImpactState impact && impact.spillGain() > 0
                    ? box.getXsize() * .75 : 0;
            var projected = ScreenEffectBounds.project(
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
