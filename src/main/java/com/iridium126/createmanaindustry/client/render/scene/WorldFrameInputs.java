package com.iridium126.createmanaindustry.client.render.scene;

import com.iridium126.createmanaindustry.client.xessfg.XessFgCoordinates;
import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime;
import com.iridium126.createmanaindustry.client.allaystorm.lod.StormLodClient;
import com.iridium126.createmanaindustry.client.allaystorm.rift.RiftVisibility;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

/** Render-thread references to completed primary-view inputs. The producer retains texture ownership. */
public final class WorldFrameInputs {
    public static final WorldFrameInputs INSTANCE = new WorldFrameInputs();

    public record Depth(long frame, int texture, int width, int height) {}
    public record Geometry(long frame, int depth, int motion, int width, int height, boolean reset) {}
    public record FarView(int opaque, int translucent, int width, int height, Matrix4fc projection,
                          Matrix4fc modelView, Vec3 camera, boolean reverseZ, boolean zeroToOne,
                          long slab, long epoch, boolean temporal, boolean inSceneDepth, int jitterBuffer,
                          float extraX, float extraY, Object producer) {
        public boolean continuous(FarView prior) {
            return prior != null && width == prior.width && height == prior.height && opaque == prior.opaque
                    && translucent == prior.translucent && reverseZ == prior.reverseZ
                    && zeroToOne == prior.zeroToOne && slab == prior.slab && epoch == prior.epoch
                    && temporal == prior.temporal && inSceneDepth == prior.inSceneDepth && producer == prior.producer;
        }

        public Matrix4f toPrevious(FarView prior) {
            var delta = camera.subtract(prior.camera);
            return new Matrix4f(prior.projection).mul(prior.modelView)
                    .translate((float) delta.x, (float) delta.y, (float) delta.z)
                    .mul(new Matrix4f(projection).mul(modelView).invert());
        }
    }
    public record WorldDepth(Depth world, Depth hand, Matrix4fc projection, Matrix4fc modelView,
                             Vec3 camera, XessFgCoordinates coordinates) {}

    private long frame;
    private boolean active;
    private Depth opaque, solid, complete;
    private WorldDepth world;
    private FarView far;
    private Geometry geometry;
    private float[] opaqueWorkBounds;
    private boolean opaqueWorkBounded;
    private int opaqueReductions, nearMotionRasters, fgStandaloneExports, fgSharedExports;

    private WorldFrameInputs() {}

    void begin(long token) {
        frame = token;
        opaque = solid = complete = null;
        world = null;
        far = null;
        geometry = null;
        opaqueWorkBounds = null;
        opaqueWorkBounded = false;
        opaqueReductions = nearMotionRasters = fgStandaloneExports = fgSharedExports = 0;
        active = true;
    }

    void end() {
        var capture = com.iridium126.createmanaindustry.client.particles.engine.ClientFrameCapture.INSTANCE;
        if (capture.collecting()) capture.sharedInputs(frame, opaque != null, solid != null, complete != null,
                world != null, world != null && world.hand() != null, far != null,
                far != null && far.jitterBuffer() != 0, opaqueReductions, nearMotionRasters, fgStandaloneExports,
                fgSharedExports);
        active = false;
        opaque = solid = complete = null;
        world = null;
        far = null;
        geometry = null;
    }

    public Depth opaque(int texture, int width, int height) {
        if (!active || texture <= 0 || width <= 0 || height <= 0) return null;
        if (opaque == null) opaque = new Depth(frame, texture, width, height);
        return opaque;
    }

    public Depth opaque() { return active ? opaque : null; }

    public void irisDepths(int solidTexture, int completeTexture, int width, int height) {
        if (!active || solid != null) return;
        solid = new Depth(frame, solidTexture, width, height);
        complete = new Depth(frame, completeTexture, width, height);
    }

    public Depth irisSolid() { return active ? solid : null; }
    public Depth irisComplete() { return active ? complete : null; }

    public WorldDepth world(int depth, int hand, int width, int height, Matrix4fc projection,
                            Matrix4fc modelView, Vec3 camera, XessFgCoordinates coordinates) {
        if (!active || depth <= 0 || width <= 0 || height <= 0) return null;
        if (world == null) world = new WorldDepth(new Depth(frame, depth, width, height),
                hand <= 0 ? null : new Depth(frame, hand, width, height),
                new Matrix4f(projection), new Matrix4f(modelView), camera, coordinates);
        return world;
    }

    public void far(int opaque, int translucent, int width, int height,
                    Matrix4fc projection, Matrix4fc modelView, Vec3 position,
                    boolean reverseZ, boolean zeroToOne, long slab, long epoch,
                    boolean temporal, boolean inSceneDepth, int jitterBuffer, float extraX, float extraY, Object producer) {
        if (!active || far != null || opaque <= 0 || translucent <= 0 || width <= 0 || height <= 0) return;
        far = new FarView(opaque, translucent, width, height, new Matrix4f(projection),
                new Matrix4f(modelView), position, reverseZ, zeroToOne, slab, epoch, temporal, inSceneDepth, jitterBuffer,
                extraX, extraY, producer);
    }

    public boolean needsFar(boolean temporal) {
        if (!active || far != null || com.iridium126.createmanaindustry.client.allaystorm.rift.RiftRenderFrame.auxiliary()) return false;
        if (temporal && (com.iridium126.createmanaindustry.client.dlss.DlssRuntime.irisActive()
                || com.iridium126.createmanaindustry.client.xessfg.XessFgRuntime.acceptsVoxyDepth())) return true;
        var rift = com.iridium126.createmanaindustry.client.allaystorm.rift.AllaySkyProvider.rift();
        return wantsOpaqueHierarchy() || rift != null
                && rift.state() == com.iridium126.createmanaindustry.content.allaystorm.rift.StormRiftSnapshot.OPEN
                && com.iridium126.createmanaindustry.infrastructure.config.ClientConfig.riftCulling
                == com.iridium126.createmanaindustry.infrastructure.config.RiftCulling.FRUSTUM_DEPTH;
    }

    public boolean wantsOpaqueHierarchy() {
        return com.iridium126.createmanaindustry.infrastructure.config.ClientConfig.particleEnabled
                && (com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime.INSTANCE.active()
                    || com.iridium126.createmanaindustry.client.allaystorm.lod.StormLodClient.active());
    }

    public void boundOpaqueWork(Matrix4fc view, Matrix4fc projection, Vec3 eye, long tick, float partial) {
        if (!active || opaqueWorkBounded || !wantsOpaqueHierarchy()) return;
        opaqueWorkBounded = true;
        var viewProjection = new Matrix4f(projection).mul(view);
        var storm = AllayStormRuntime.INSTANCE;
        float[] bounds = null;
        if (storm.active()) {
            var relative = storm.center().subtract(eye);
            bounds = RiftVisibility.bounds(viewProjection, (float) relative.x, (float) relative.y,
                    (float) relative.z, (float) (storm.radius() * 1.2 + 16));
            if (bounds == null) return;
        }
        if (StormLodClient.active()) {
            var lod = StormLodClient.CENTERS.sample(tick, partial);
            if (lod == null) return;
            float[] distant = RiftVisibility.bounds(viewProjection, (float) (lod.x() - eye.x), (float) (lod.y() - eye.y),
                    (float) (lod.z() - eye.z), (float) (lod.radius() * 1.2 + 16));
            if (distant == null) return;
            if (bounds == null || bounds[0] > bounds[2]) bounds = distant;
            else if (distant[0] <= distant[2]) {
                bounds[0] = Math.min(bounds[0], distant[0]);
                bounds[1] = Math.min(bounds[1], distant[1]);
                bounds[2] = Math.max(bounds[2], distant[2]);
                bounds[3] = Math.max(bounds[3], distant[3]);
            }
        }
        opaqueWorkBounds = bounds;
    }

    float[] opaqueWorkBounds() { return opaqueWorkBounds; }
    public FarView far() { return active ? far : null; }

    public void geometry(int depth, int motion, int width, int height, boolean reset) {
        if (active && geometry == null) geometry = new Geometry(frame, depth, motion, width, height, reset);
    }

    public Geometry geometry() { return active ? geometry : null; }

    void reducedOpaque() { if (active) opaqueReductions++; }
    public void rasterizedMotion() { if (active) nearMotionRasters++; }
    public void exportedFg(boolean shared) {
        if (!active) return;
        if (shared) fgSharedExports++;
        else fgStandaloneExports++;
    }
}
