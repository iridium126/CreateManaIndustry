package com.iridium126.createmanaindustry.client.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_GEODE;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_GEODE_SLOTS;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReadbackBuffer;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;

/** Fixed member table and per-body transforms shared by the GPU steering and search kernels. */
public final class StormGeodeClient {
    public static final StormGeodeClient INSTANCE = new StormGeodeClient();
    private static final int MEMBERS = 131072, SITES = STORM_GEODE_SLOTS, STRIDE = 96;
    private static final int MEMBER_BYTES = MEMBERS * 16, SITE_BYTES = SITES * STRIDE;
    private static final int READ_BYTES = SITES * 4;

    private final Site[] sites = new Site[SITES];
    private ByteBuffer memberUpload, siteUpload, clear, counts;
    private GpuReadbackBuffer readback;
    private StormIdentity identity;
    private int slots, buffer, texture, reportBuffer;
    private final int[] captured = new int[SITES];
    private long fence, lastCapture = Long.MIN_VALUE;
    private boolean dirty, capturing;

    private static final class Site {
        Frame frame;
        List<Seat> seats;
        Site(Frame frame) {
            this.frame = frame;
            seats = frame.seats();
        }
    }

    private StormGeodeClient() {}

    public void accept(Frame frame) {
        var level = Minecraft.getInstance().level;
        if (level == null || !CreateManaIndustry.SABLE_ACTIVE
                || !level.dimension().location().equals(frame.identity().dimension())) return;
        if (frame.phase() == IMPACT || frame.phase() == LAUNCH) StormGeodeEffects.accept(frame);
        if (frame.phase() == IMPACT) return;
        if (!frame.identity().equals(AllayStormRuntime.INSTANCE.identity())) return;
        if (!frame.identity().equals(identity)) {
            reset();
            identity = frame.identity();
        }
        int empty = -1;
        for (int i = 0; i < SITES; i++) {
            Site site = sites[i];
            if (site == null) {
                if (empty < 0) empty = i;
                continue;
            }
            if (site.frame.id() != frame.id()) continue;
            if (frame.phase() == END || frame.phase() == LAUNCH) {
                sites[i] = null;
                slots--;
                dirty = true;
            } else {
                site.frame = frame;
                if (!frame.seats().isEmpty()) {
                    site.seats = frame.seats();
                    dirty = true;
                }
            }
            return;
        }
        if (empty >= 0 && !frame.seats().isEmpty() && frame.phase() <= CARRY) {
            sites[empty] = new Site(frame);
            slots++;
            dirty = true;
        }
    }

    public boolean active() { return slots > 0; }

    static Vec3 bodyCenter(UUID body, float partial) {
        if (!CreateManaIndustry.SABLE_ACTIVE) return null;
        var pose = ClientSable.pose(Minecraft.getInstance(), body, partial);
        return pose == null ? null : pose.center;
    }

    List<Frame> frames() {
        if (!active()) return List.of();
        var frames = new ArrayList<Frame>(slots);
        for (Site site : sites) if (site != null) frames.add(site.frame);
        return frames;
    }

    void captureNative(StormNativeInputs inputs) {
        if (!active() && !inputs.hasGeodes()) return;
        var game = Minecraft.getInstance();
        for (int slot = 0; slot < SITES; slot++) {
            var site = sites[slot];
            if (site == null) {
                inputs.clearGeode(slot);
                continue;
            }
            Frame frame = site.frame;
            var pose = sampleBody(frame, game, 1);
            inputs.geode(slot, frame, site.seats, pose == null ? 0 : frame.phase(),
                    pose == null ? frame.center() : pose.center, pose == null ? frame.center() : pose.anchor,
                    frame.ringOffset(), pose == null ? new Quaternionf() : pose.rotation,
                    pose == null ? Vec3.ZERO : pose.velocity,
                    pose == null ? Vec3.ZERO : pose.angularVelocity);
        }
    }

    private static Pose sampleBody(Frame frame, Minecraft game, float partial) {
        if (frame.body() == null)
            return new Pose(frame.center(), frame.naturalAnchor(), new Quaternionf(), Vec3.ZERO, Vec3.ZERO);
        return ClientSable.pose(game, frame.body(), partial);
    }

    public void prepare(long tick, boolean authority) {
        poll(authority);
        capturing = false;
        if (!active()) return;
        boolean gather = upload(1);
        if (authority && gather && fence == 0 && tick >= lastCapture + 2) {
            reportBuffer = StormRingClient.INSTANCE.ensureBuffer();
            GpuReplayCommands.namedBufferSubData(reportBuffer, StormRingClient.GEODE_REPORT_OFFSET, clear);
            capturing = true;
        }
    }

    public void bindDisplay(int program) {
        var game = Minecraft.getInstance();
        if (active()) upload(game.getTimer().getGameTimeDeltaPartialTick(true));
        bind(program, false);
    }

    private boolean upload(float partial) {
        if (buffer == 0) {
            buffer = GL45.glCreateBuffers();
            GL45.glNamedBufferData(buffer, MEMBER_BYTES + SITE_BYTES, GL15.GL_DYNAMIC_COPY);
            texture = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(texture, GL30.GL_R32UI, buffer);
            memberUpload = BufferUtils.createByteBuffer(MEMBER_BYTES);
            siteUpload = BufferUtils.createByteBuffer(SITE_BYTES);
            clear = BufferUtils.createByteBuffer(StormRingClient.GEODE_REPORT_BYTES);
            counts = BufferUtils.createByteBuffer(READ_BYTES);
            dirty = true;
        }
        if (dirty) {
            for (int i = 0; i < MEMBER_BYTES; i += 16) memberUpload.putInt(i + 12, 0);
            for (int i = 0; i < SITES; i++) if (sites[i] != null) {
                var seats = sites[i].seats;
                for (int index = 0; index < seats.size(); index++) {
                    Seat seat = seats.get(index);
                    int at = seat.member() * 16;
                    // bits 0..7 site slot, 8..15 sector, 16..31 stable seat lane (ring staging)
                    memberUpload.putFloat(at, (float) seat.local().x).putFloat(at + 4, (float) seat.local().y)
                            .putFloat(at + 8, (float) seat.local().z)
                            .putInt(at + 12, (i + 1) | (seat.sector() << 8) | (index << 16));
                }
            }
            GpuReplayCommands.namedBufferSubData(buffer, 0, memberUpload);
            dirty = false;
        }
        var game = Minecraft.getInstance();
        boolean gather = false;
        siteUpload.clear();
        for (Site site : sites) {
            if (site == null) {
                for (int i = 0; i < STRIDE / 4; i++) siteUpload.putInt(0);
                continue;
            }
            Frame frame = site.frame;
            var pose = sampleBody(frame, game, partial);
            gather |= frame.phase() == GATHER && pose != null;
            vector(pose == null ? frame.center() : pose.center, frame.radius());
            // at+4.xyz carries the body-relative ring origin; .w stays the phase.
            vector(frame.ringOffset(), pose == null ? 0 : frame.phase());
            Vec3 anchor = pose == null ? frame.center() : pose.anchor;
            siteUpload.putFloat((float) anchor.x).putFloat((float) anchor.y).putFloat((float) anchor.z).putInt(frame.id());
            if (pose == null) siteUpload.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            else siteUpload.putFloat(pose.rotation.x).putFloat(pose.rotation.y).putFloat(pose.rotation.z).putFloat(pose.rotation.w);
            // The velocity row's spare component stores the excavated shaft mouth height.
            vector(pose == null ? Vec3.ZERO : pose.velocity, (float) frame.entrance().y);
            // at+20.w carries the shaft radius: ring staging must stay inside the carved column.
            vector(pose == null ? Vec3.ZERO : pose.angularVelocity, frame.shaftRadius());
        }
        GpuReplayCommands.namedBufferSubData(buffer, MEMBER_BYTES, siteUpload.flip());
        return gather;
    }

    private void vector(Vec3 vector, float w) {
        siteUpload.putFloat((float) vector.x).putFloat((float) vector.y).putFloat((float) vector.z).putFloat(w);
    }

    public void bind(int program, boolean report) {
        boolean enabled = buffer != 0 && active();
        GpuUniforms.setIntUniform(program, "uStormGeodeEnabled", enabled ? 1 : 0);
        if (!enabled) return;
        GpuUniforms.setIntUniform(program, "uStormGeodeReport", report && capturing ? 1 : 0);
        GpuBindings.texture(SAMPLER_STORM_GEODE, GL31.GL_TEXTURE_BUFFER, texture);
        if (report && capturing) StormRingClient.INSTANCE.bindReports();
    }

    public void committed(long tick) {
        if (!capturing) return;
        capturing = false;
        lastCapture = tick;
        if (readback == null) readback = new GpuReadbackBuffer(READ_BYTES);
        for (int i = 0; i < SITES; i++) captured[i] = sites[i] == null ? 0 : sites[i].frame.id();
        GpuReplayCommands.memoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuReplayCommands.copyNamedBufferSubData(reportBuffer, readback.id(), StormRingClient.GEODE_REPORT_OFFSET, 0, READ_BYTES);
        GpuReplayCommands.memoryBarrier(GL44.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
        fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private void poll(boolean authority) {
        if (fence == 0) return;
        int result = GL32.glClientWaitSync(fence, 0, 0);
        if (result == GL32.GL_TIMEOUT_EXPIRED) return;
        GL32.glDeleteSync(fence);
        fence = 0;
        if (!authority || result == GL32.GL_WAIT_FAILED || identity == null) return;
        counts.clear();
        readback.readCompleted(0, READ_BYTES, counts);
        reportReady(captured, counts.flip().asIntBuffer());
    }

    public void reportReady(int[] captureIds, java.nio.IntBuffer readyCounts) {
        if (identity == null || !AllayStormRuntime.INSTANCE.ringAuthority()) return;
        int[] ids = new int[SITES], ready = new int[SITES];
        int length = 0;
        for (int i = 0; i < SITES; i++) {
            var site = sites[i];
            int value = readyCounts.get(i);
            if (site == null || site.frame.phase() != GATHER || site.frame.id() != captureIds[i] || value <= 0) continue;
            ids[length] = captureIds[i];
            ready[length++] = Math.min(value, site.seats.size());
        }
        if (length != 0) PacketDistributor.sendToServer(new StormGeodePackets.Ready(identity,
                Arrays.copyOf(ids, length), Arrays.copyOf(ready, length)));
    }

    public void reset() {
        identity = null;
        Arrays.fill(sites, null);
        slots = 0;
        dirty = true;
        capturing = false;
        lastCapture = Long.MIN_VALUE;
        if (fence != 0) GL32.glDeleteSync(fence);
        fence = 0;
    }

    public void close() {
        reset();
        if (readback != null) readback.close();
        if (texture != 0) GpuObjectNames.deleteTexture(texture);
        if (buffer != 0) GpuBufferNames.delete(buffer);
        readback = null;
        buffer = texture = 0;
    }

    private record Pose(Vec3 center, Vec3 anchor, Quaternionf rotation, Vec3 velocity, Vec3 angularVelocity) {}

    private static final class ClientSable {
        static Pose pose(Minecraft game, UUID id, float partial) {
            if (game.level == null || id == null) return null;
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(game.level);
            if (container == null || !(container.getSubLevel(id) instanceof dev.ryanhcode.sable.sublevel.ClientSubLevel sub)) return null;
            var pose = sub.renderPose(partial);
            var anchor = sub.getPlot().getCenterBlock();
            var p = pose.transformPosition(new org.joml.Vector3d(anchor.getX(), anchor.getY(), anchor.getZ()));
            var center = pose.position();
            var old = sub.lastPose();
            var now = sub.logicalPose();
            var oldAnchor = old.transformPosition(new org.joml.Vector3d(anchor.getX(), anchor.getY(), anchor.getZ()));
            var newAnchor = now.transformPosition(new org.joml.Vector3d(anchor.getX(), anchor.getY(), anchor.getZ()));
            var delta = new org.joml.Quaterniond(now.orientation())
                    .mul(new org.joml.Quaterniond(old.orientation()).conjugate());
            double sign = Math.copySign(1, delta.w);
            Vec3 vector = new Vec3(delta.x * sign, delta.y * sign, delta.z * sign);
            double sinHalfAngle = vector.length();
            Vec3 angular = sinHalfAngle < 1e-9 ? Vec3.ZERO
                    : vector.scale(40 * Math.atan2(sinHalfAngle, Math.abs(delta.w)) / sinHalfAngle);
            return new Pose(new Vec3(center.x(), center.y(), center.z()), new Vec3(p.x, p.y, p.z),
                    new Quaternionf(pose.orientation()),
                    new Vec3(newAnchor.x - oldAnchor.x, newAnchor.y - oldAnchor.y, newAnchor.z - oldAnchor.z).scale(20), angular);
        }
    }
}

