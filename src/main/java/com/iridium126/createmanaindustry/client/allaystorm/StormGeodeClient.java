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
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;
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
    private static final int MEMBERS = 131072, SITES = STORM_GEODE_SLOTS, STRIDE = 112;
    private static final int MEMBER_STRIDE = 80, MEMBER_BYTES = MEMBERS * MEMBER_STRIDE, SITE_BYTES = SITES * STRIDE;
    private static final int READ_BYTES = MEMBERS / 8;
    private static final int INITIAL_SEAT = 1 << 13;

    private final Site[] sites = new Site[SITES];
    private ByteBuffer memberUpload, siteUpload, clear, counts;
    private GpuReadbackBuffer readback;
    private StormIdentity identity;
    private int slots, buffer, texture, reportBuffer;
    private final int[] captured = new int[SITES], capturedRevisions = new int[SITES];
    private final MemberSeat[] uploaded = new MemberSeat[MEMBERS], wanted = new MemberSeat[MEMBERS];
    private final BitSet uploadedMembers = new BitSet(MEMBERS);
    private final BitSet returnUploads = new BitSet(MEMBERS), nativeReturns = new BitSet(MEMBERS);
    private final HashMap<Integer, ShaftReturn> shaftReturns = new HashMap<>();
    private int returnSequence;
    private final HashMap<Integer, FrameParts> fragments = new HashMap<>();
    private record MemberSeat(int slot, Seat seat, boolean initial) {}
    private record ShaftReturn(int sequence, Shaft shaft) {}

    private static final class FrameParts {
        final int revision;
        final List<Seat> seats = new ArrayList<>();
        int next;
        FrameParts(int revision) { this.revision = revision; }
    }
    private long fence, lastCapture = Long.MIN_VALUE;
    private boolean dirty, capturing;

    private static final class Site {
        Frame frame;
        List<Seat> seats;
        Frame initialFrame;
        int sentRevision;
        BitSet sentArrivals;
        Site(Frame frame) {
            this.frame = frame;
            seats = frame.seats();
            if (frame.initial()) initialFrame = frame;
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
        if (frame.parts() > 1) {
            if (frame.part() == 0) fragments.put(frame.id(), new FrameParts(frame.revision()));
            var parts = fragments.get(frame.id());
            if (parts == null || parts.revision != frame.revision() || parts.next != frame.part()) return;
            parts.seats.addAll(frame.seats());
            if (++parts.next < frame.parts()) return;
            fragments.remove(frame.id());
            frame = frame.withSeats(frame.delta(), 0, 1, List.copyOf(parts.seats));
        } else fragments.remove(frame.id());
        int empty = -1;
        for (int i = 0; i < SITES; i++) {
            Site site = sites[i];
            if (site == null) {
                if (empty < 0) empty = i;
                continue;
            }
            if (site.frame.id() != frame.id()) continue;
            if (frame.revision() < site.frame.revision()) return;
            if (frame.phase() == END || frame.phase() == LAUNCH) {
                var shaft = new Shaft(site.frame.entrance(), site.frame.shaftRadius());
                if (!site.seats.isEmpty()) StormCollisionRuntime.retainShaft(shaft, site.frame.center().y - site.frame.radius() - 1);
                for (var seat : site.seats) beginReturn(seat.member(), shaft);
                sites[i] = null;
                slots--;
                dirty = true;
            } else {
                var shaft = new Shaft(frame.entrance(), frame.shaftRadius());
                if (frame.seats().stream().anyMatch(seat -> seat.state() == RELEASED))
                    StormCollisionRuntime.retainShaft(shaft, frame.center().y - frame.radius() - 1);
                for (var seat : frame.seats()) {
                    if (seat.state() == RELEASED) beginReturn(seat.member(), shaft);
                    else cancelReturn(seat.member());
                }
                var seats = frame.delta() ? applyDelta(site.seats, frame.seats()) : frame.seats();
                if (!seats.equals(site.seats)) {
                    site.seats = seats;
                    dirty = true;
                }
                site.frame = frame.withSeats(false, 0, 1, site.seats);
            }
            return;
        }
        if (empty >= 0 && !frame.delta() && frame.phase() <= CARRY) {
            for (var seat : frame.seats()) cancelReturn(seat.member());
            sites[empty] = new Site(frame);
            slots++;
            dirty = true;
        }
    }

    private static List<Seat> applyDelta(List<Seat> previous, List<Seat> delta) {
        var lanes = new TreeMap<Integer, Seat>();
        for (var seat : previous) lanes.put(seat.lane(), seat);
        for (var seat : delta) {
            if (seat.state() == RELEASED) lanes.remove(seat.lane());
            else lanes.put(seat.lane(), seat);
        }
        return List.copyOf(lanes.values());
    }

    void detach(int member) {
        cancelReturn(member);
        for (var site : sites) {
            if (site == null || site.seats.stream().noneMatch(seat -> seat.member() == member)) continue;
            site.seats = site.seats.stream().filter(seat -> seat.member() != member).toList();
            site.frame = site.frame.withSeats(false, 0, 1, site.seats);
            dirty = true;
        }
    }

    void beginReturn(int member, Shaft shaft) {
        if (shaft.radius() <= 0 || !AllayStormRuntime.INSTANCE.livingMember(member)) return;
        if (identity == null) identity = AllayStormRuntime.INSTANCE.identity();
        if (++returnSequence == 0) ++returnSequence;
        shaftReturns.put(member, new ShaftReturn(returnSequence, shaft));
        returnUploads.set(member);
        nativeReturns.set(member);
        dirty = true;
    }

    void cancelReturn(int member) {
        if (shaftReturns.remove(member) == null) return;
        returnUploads.set(member);
        nativeReturns.set(member);
        dirty = true;
    }

    public boolean active() { return slots > 0; }

    private boolean hasData() { return active() || !shaftReturns.isEmpty(); }

    static Vec3 bodyCenter(UUID body, float partial) {
        if (!CreateManaIndustry.SABLE_ACTIVE) return null;
        var pose = ClientSable.pose(Minecraft.getInstance(), body, partial);
        return pose == null ? null : pose.center;
    }

    List<Frame> frames() {
        if (slots == 0) return List.of();
        var frames = new ArrayList<Frame>(slots);
        for (Site site : sites) if (site != null) frames.add(site.frame);
        return frames;
    }

    void captureNative(StormNativeInputs inputs) {
        for (int member = nativeReturns.nextSetBit(0); member >= 0; member = nativeReturns.nextSetBit(member + 1)) {
            var returning = shaftReturns.get(member);
            inputs.shaftReturn(member, returning == null ? null : returning.shaft());
        }
        nativeReturns.clear();
        if (slots == 0 && !inputs.hasGeodes()) return;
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
                    site.initialFrame == null ? List.of() : site.initialFrame.seats(),
                    pose == null ? new Quaternionf() : pose.rotation,
                    pose == null ? Vec3.ZERO : pose.velocity,
                    pose == null ? Vec3.ZERO : pose.angularVelocity);
        }
    }

    private static Pose sampleBody(Frame frame, Minecraft game, float partial) {
        if (frame.body() == null)
            return new Pose(frame.center(), frame.naturalAnchor(), new Quaternionf(), Vec3.ZERO, Vec3.ZERO);
        return ClientSable.pose(game, frame.body(), partial);
    }

    public void prepare(long tick) {
        poll();
        capturing = false;
        if (!hasData()) return;
        boolean gather = upload(1);
        if (gather && fence == 0 && tick >= lastCapture + 2) {
            reportBuffer = StormRingClient.INSTANCE.ensureBuffer();
            GpuReplayCommands.namedBufferSubData(reportBuffer, StormRingClient.GEODE_REPORT_OFFSET, clear);
            capturing = true;
        }
    }

    public void bindDisplay(int program) {
        var game = Minecraft.getInstance();
        if (hasData()) upload(game.getTimer().getGameTimeDeltaPartialTick(true));
        bind(program, false);
    }

    private boolean upload(float partial) {
        if (buffer == 0) {
            buffer = GL45.glCreateBuffers();
            GL45.glNamedBufferData(buffer, MEMBER_BYTES + SITE_BYTES, GL15.GL_DYNAMIC_COPY);
            GL45.glClearNamedBufferData(buffer, GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (java.nio.IntBuffer) null);
            texture = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(texture, GL30.GL_R32UI, buffer);
            memberUpload = BufferUtils.createByteBuffer(MEMBER_BYTES);
            siteUpload = BufferUtils.createByteBuffer(SITE_BYTES);
            clear = BufferUtils.createByteBuffer(StormRingClient.GEODE_REPORT_BYTES);
            counts = BufferUtils.createByteBuffer(READ_BYTES);
            dirty = true;
        }
        if (dirty) uploadSeats();
        if (slots == 0) return false;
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
            gather |= (frame.phase() == GATHER || frame.phase() == CARRY) && pose != null && !site.seats.isEmpty();
            vector(pose == null ? frame.center() : pose.center, frame.radius());
            vector(frame.entrance(), pose == null ? 0 : frame.phase());
            Vec3 anchor = pose == null ? frame.center() : pose.anchor;
            siteUpload.putFloat((float) anchor.x).putFloat((float) anchor.y).putFloat((float) anchor.z).putInt(frame.id());
            if (pose == null) siteUpload.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            else siteUpload.putFloat(pose.rotation.x).putFloat(pose.rotation.y).putFloat(pose.rotation.z).putFloat(pose.rotation.w);
            // The velocity row's spare component stores the excavated shaft mouth height.
            vector(pose == null ? Vec3.ZERO : pose.velocity, (float) frame.entrance().y);
            // at+20.w carries the excavated shaft radius.
            vector(pose == null ? Vec3.ZERO : pose.angularVelocity, frame.shaftRadius());
            vector(Vec3.ZERO, 0);
        }
        GpuReplayCommands.namedBufferSubData(buffer, MEMBER_BYTES, siteUpload.flip());
        return gather;
    }

    private void uploadSeats() {
        var changed = (BitSet) uploadedMembers.clone();
        changed.or(returnUploads);
        for (int slot = 0; slot < SITES; slot++) {
            var site = sites[slot];
            if (site == null) continue;
            var initial = new BitSet(MEMBERS);
            if (site.initialFrame != null)
                for (var seat : site.initialFrame.seats()) if (seat.state() == OCCUPIED) initial.set(seat.member());
            for (var seat : site.seats) {
                int member = seat.member();
                var prior = uploaded[member];
                boolean seed = seat.state() == OCCUPIED && initial.get(member)
                        && (prior == null || prior.slot() == slot && prior.seat().generation() == seat.generation());
                wanted[member] = new MemberSeat(slot, seat, seed);
                changed.set(member);
            }
        }
        for (int member = changed.nextSetBit(0); member >= 0; member = changed.nextSetBit(member + 1)) {
            var next = wanted[member];
            wanted[member] = null;
            if (java.util.Objects.equals(next, uploaded[member]) && !returnUploads.get(member)) {
                changed.clear(member);
                continue;
            }
            uploaded[member] = next;
            uploadedMembers.set(member, next != null);
            int at = member * MEMBER_STRIDE;
            if (next == null) {
                memberUpload.putInt(at + 12, 0);
                var returning = shaftReturns.get(member);
                memberUpload.putInt(at + 24, returning == null ? 0 : returning.sequence());
                if (returning != null) {
                    var shaft = returning.shaft();
                    var mouth = shaft.mouth();
                    memberUpload.putFloat(at + 32, (float) mouth.x).putFloat(at + 36, (float) mouth.y)
                            .putFloat(at + 40, (float) mouth.z).putFloat(at + 44, shaft.radius());
                }
                continue;
            }
            var seat = next.seat();
            int header = (next.slot() + 1) | (seat.sector() << 8) | (seat.state() << 11) | (seat.lane() << 16);
            memberUpload.putFloat(at, (float) seat.local().x).putFloat(at + 4, (float) seat.local().y)
                    .putFloat(at + 8, (float) seat.local().z).putInt(at + 12, header | (next.initial() ? INITIAL_SEAT : 0))
                    .putInt(at + 16, seat.generation()).putInt(at + 20, seat.route().size()).putInt(at + 24, 0);
            for (int i = 0; i < seat.route().size(); i++) memberUpload.putInt(at + 32 + i * 4, seat.route().get(i));
        }
        if (changed.cardinality() > 1024) {
            GpuReplayCommands.namedBufferSubData(buffer, 0, memberUpload);
        } else {
            for (int first = changed.nextSetBit(0); first >= 0;) {
                int end = first + 1, next;
                while ((next = changed.nextSetBit(end)) >= 0 && next - end <= 8) end = next + 1;
                var data = memberUpload.slice(first * MEMBER_STRIDE, (end - first) * MEMBER_STRIDE);
                GpuReplayCommands.namedBufferSubData(buffer, (long) first * MEMBER_STRIDE, data);
                first = next;
            }
        }
        returnUploads.clear();
        dirty = false;
    }

    private void vector(Vec3 vector, float w) {
        siteUpload.putFloat((float) vector.x).putFloat((float) vector.y).putFloat((float) vector.z).putFloat(w);
    }

    public void bind(int program, boolean report) {
        boolean enabled = buffer != 0 && hasData();
        GpuUniforms.setIntUniform(program, "uStormGeodeEnabled", enabled && active() ? 1 : 0);
        GpuUniforms.setIntUniform(program, "uStormShaftReturns", enabled && !shaftReturns.isEmpty() ? 1 : 0);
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
        for (int i = 0; i < SITES; i++) {
            var site = sites[i];
            captured[i] = site == null ? 0 : site.frame.id();
            capturedRevisions[i] = site == null ? 0 : site.frame.revision();
        }
        GpuReplayCommands.memoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        GpuReplayCommands.copyNamedBufferSubData(reportBuffer, readback.id(), StormRingClient.GEODE_REPORT_OFFSET + SITES * 4, 0, READ_BYTES);
        GpuReplayCommands.memoryBarrier(GL44.GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT);
        fence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }

    private void poll() {
        if (fence == 0) return;
        int result = GL32.glClientWaitSync(fence, 0, 0);
        if (result == GL32.GL_TIMEOUT_EXPIRED) return;
        GL32.glDeleteSync(fence);
        fence = 0;
        if (result == GL32.GL_WAIT_FAILED || identity == null) return;
        counts.clear();
        readback.readCompleted(0, READ_BYTES, counts);
        reportReady(captured, capturedRevisions, counts.flip().asIntBuffer());
    }

    public void reportReady(int[] captureIds, int[] revisions, java.nio.IntBuffer members) {
        if (identity == null) return;
        var arrivals = new ArrayList<Arrival>();
        for (int i = 0; i < SITES; i++) {
            var site = sites[i];
            if (site == null || site.frame.id() != captureIds[i] || site.frame.revision() != revisions[i]
                    || site.frame.phase() != GATHER && site.frame.phase() != CARRY) continue;
            var seated = new BitSet();
            for (var seat : site.seats) {
                if ((site.frame.phase() == GATHER || seat.state() == CHASE)
                        && (members.get(seat.member() / 32) & (1 << (seat.member() & 31))) != 0)
                    seated.set(seat.lane());
            }
            if (site.sentRevision != revisions[i] || !seated.equals(site.sentArrivals)) {
                site.sentRevision = revisions[i];
                site.sentArrivals = seated;
                arrivals.add(new Arrival(captureIds[i], revisions[i], seated.toLongArray()));
            }
        }
        for (int i = 0; i < arrivals.size(); i += 4)
            PacketDistributor.sendToServer(new Ready(identity, List.copyOf(arrivals.subList(i, Math.min(i + 4, arrivals.size())))));
    }

    public void reset() {
        identity = null;
        Arrays.fill(sites, null);
        fragments.clear();
        for (int member : shaftReturns.keySet()) returnUploads.set(member);
        shaftReturns.clear();
        nativeReturns.clear();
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

