package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.SAMPLER_STORM_GEODE;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_FORMATION_SLOTS;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuBufferNames;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReadbackBuffer;
import com.iridium126.createmanaindustry.client.gpu.buffer.GpuReplayCommands;
import com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms;
import com.iridium126.createmanaindustry.client.gpu.state.GpuBindings;
import com.iridium126.createmanaindustry.client.gpu.state.GpuObjectNames;
import com.iridium126.createmanaindustry.client.particles.engine.spatial.StormNativeInputs;
import com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets;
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
public final class StormFormationClient {
    public static final StormFormationClient INSTANCE = new StormFormationClient();
    private static final int MEMBERS = 131072, SITES = STORM_FORMATION_SLOTS, STRIDE = 112;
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
    private final TreeMap<Integer, Frame> shafts = new TreeMap<>();
    public final StormShaftAtlas atlas = new StormShaftAtlas();
    private int atlasCapacity;
    private boolean shaftsDirty;
    private int shaftCapacity;
    private static final int SHAFT_BYTES = 32;
    private final HashMap<Integer, FrameParts> fragments = new HashMap<>();
    private record MemberSeat(int slot, Seat seat, boolean initial) {}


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
        final java.util.Set<Seat> initialSeats;
        int sentRevision;
        final BitSet sentArrivals = new BitSet(), scratch = new BitSet();
        final ArrayList<Seat> pending = new ArrayList<>();

        Site(Frame frame) {
            initialSeats = frame.initialOccupants();
            update(frame);
        }

        void update(Frame next) {
            if (frame == null || frame.phase() != next.phase() || seats != next.seats()) {
                pending.clear();
                if (next.phase() == GATHER) pending.addAll(next.seats());
                else if (next.phase() == CARRY) for (var seat : next.seats()) {
                    if (seat.state() == CHASE || seat.state() == APPROACH) pending.add(seat);
                }
            }
            frame = next;
            seats = next.seats();
        }
    }

    private StormFormationClient() {}

    public void accept(Frame frame) {
        var level = Minecraft.getInstance().level;
        if (level == null || !CreateManaIndustry.SABLE_ACTIVE
                || !level.dimension().location().equals(frame.identity().dimension())) return;
        if (frame.phase() == IMPACT || frame.phase() == LAUNCH || frame.phase() == END) StormGeodeEffects.accept(frame);
        if (frame.phase() == IMPACT) return;
        if (!frame.identity().equals(AllayStormRuntime.INSTANCE.identity())) return;
        if (!frame.identity().equals(identity)) {
            reset();
            identity = frame.identity();
        }
        if (frame.phase() == SHAFT_OPEN || frame.phase() == SHAFT_CLOSE) {
            if (!atlas.accept(frame.id(), frame.grid())) return;
            if (frame.grid() != null && !frame.grid().snapshot()) return;
            if (frame.phase() == SHAFT_OPEN) shafts.put(frame.id(), frame);
            else shafts.remove(frame.id());
            shaftsDirty = true;
            StormCollisionRuntime.retainShaft(Shaft.of(frame), frame.center().y - 1);
            return;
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
                StormCollisionRuntime.crewReleased();
                sites[i] = null;
                slots--;
                dirty = true;
            } else {
                var seats = frame.delta() ? applyDelta(site.seats, frame.seats()) : frame.seats();
                if (!seats.equals(site.seats)) {
                    if (seats.size() < site.seats.size()) StormCollisionRuntime.crewReleased();
                    dirty = true;
                } else seats = site.seats;
                site.update(frame.withSeats(false, 0, 1, seats));
            }
            return;
        }
        if (empty >= 0 && !frame.delta() && frame.phase() <= CARRY) {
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
        for (var site : sites) {
            if (site == null || site.seats.stream().noneMatch(seat -> seat.member() == member)) continue;
            var retained = site.seats.stream().filter(seat -> seat.member() != member).toList();
            site.update(site.frame.withSeats(false, 0, 1, retained));
            dirty = true;
        }
    }

    public java.util.Collection<Frame> shafts() { return shafts.values(); }

    public boolean active() { return slots > 0; }

    private boolean hasData() { return active() || !shafts.isEmpty(); }

    static Vec3 bodyCenter(UUID body, float partial) {
        if (!CreateManaIndustry.SABLE_ACTIVE) return null;
        var pose = ClientSable.pose(Minecraft.getInstance(), body, partial);
        return pose == null ? null : pose.center;
    }

    /** The pivot is relative to the first voxel. Linear and angular velocities are in world axes per second. */
    public record FlightPose(Vec3 center, Vec3 velocity, StormGeodeVoxels voxels, Vec3 pivot,
                             Quaternionf rotation, Vec3 scale, Vec3 angularVelocity) {}

    public static FlightPose flightPose(UUID body, float partial, StormGeodeVoxels cached) {
        return CreateManaIndustry.SABLE_ACTIVE ? ClientSable.flightPose(Minecraft.getInstance(), body, partial, cached) : null;
    }

    List<Frame> frames() {
        if (slots == 0) return List.of();
        var frames = new ArrayList<Frame>(slots);
        for (Site site : sites) if (site != null) frames.add(site.frame);
        return frames;
    }

    void captureNative(StormNativeInputs inputs) {
        if (slots == 0 && !inputs.hasFormations()) return;
        var game = Minecraft.getInstance();
        for (int slot = 0; slot < SITES; slot++) {
            var site = sites[slot];
            if (site == null) {
                inputs.clearFormation(slot);
                continue;
            }
            Frame frame = site.frame;
            var pose = sampleBody(frame, game, 1);
            inputs.formation(slot, frame, site.seats, pose == null ? 0 : frame.phase(),
                    pose == null ? frame.center() : pose.center, pose == null ? frame.center() : pose.anchor,
                    site.initialSeats,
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
        boolean recreate = buffer == 0 || shaftCapacity < shafts.size() || atlasCapacity < atlas.words();
        if (recreate) {
            atlasCapacity = atlas.words();
            if (buffer != 0) {
                GpuBufferNames.delete(buffer);
                GpuObjectNames.deleteTexture(texture);
                uploadedMembers.clear();
                Arrays.fill(uploaded, null);
            }
            shaftCapacity = Math.max(64, shafts.size()*2);
            shaftsDirty = true;
            buffer = GL45.glCreateBuffers();
            GL45.glNamedBufferData(buffer, MEMBER_BYTES + SITE_BYTES + shaftCapacity * SHAFT_BYTES + atlasCapacity * 4, GL15.GL_DYNAMIC_COPY);
            GL45.glClearNamedBufferData(buffer, GL30.GL_R32UI, GL30.GL_RED_INTEGER, GL11.GL_UNSIGNED_INT, (java.nio.IntBuffer) null);
            texture = GL45.glCreateTextures(GL31.GL_TEXTURE_BUFFER);
            GL45.glTextureBuffer(texture, GL30.GL_R32UI, buffer);
            memberUpload = BufferUtils.createByteBuffer(MEMBER_BYTES);
            siteUpload = BufferUtils.createByteBuffer(SITE_BYTES);
            clear = BufferUtils.createByteBuffer(StormRingClient.GEODE_REPORT_BYTES);
            counts = BufferUtils.createByteBuffer(READ_BYTES);
            dirty = true;
        }
        int atlasBase = (MEMBER_BYTES + SITE_BYTES + shaftCapacity * SHAFT_BYTES) / 4;
        atlas.upload(buffer, atlasBase, recreate);
        if (shaftsDirty && !shafts.isEmpty()) {
            var rows = BufferUtils.createByteBuffer(shafts.size() * SHAFT_BYTES);
            for (Frame shaft : shafts.values()) {
                var grid = shaft.grid();
                if (grid != null) {
                    var space = ParticleSpace.storm();
                    rows.putFloat(space.localX(grid.x())).putFloat(space.localY(shaft.entrance().y))
                            .putFloat(space.localZ(grid.z())).putFloat(shaft.shaftRadius());
                    rows.putFloat(space.localY(0)).putFloat(grid.width()).putFloat(grid.depth())
                            .putFloat(atlasBase + atlas.address(shaft));
                    continue;
                }
                var p = ParticleSpace.storm().local(shaft.entrance());
                rows.putFloat((float)p.x).putFloat((float)p.y).putFloat((float)p.z).putFloat(shaft.shaftRadius());
                rows.putFloat(ParticleSpace.storm().localY(shaft.center().y)).putInt(0).putLong(0);
            }
            GpuReplayCommands.namedBufferSubData(buffer, MEMBER_BYTES + SITE_BYTES, rows.flip());
            shaftsDirty = false;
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
            gather |= pose != null && !site.pending.isEmpty();
            vector(ParticleSpace.storm().local(pose == null ? frame.center() : pose.center), frame.radius());
            vector(ParticleSpace.storm().local(frame.entrance()), pose == null ? 0 : frame.phase());
            Vec3 anchor = ParticleSpace.storm().local(pose == null ? frame.center() : pose.anchor);
            siteUpload.putFloat((float) anchor.x).putFloat((float) anchor.y).putFloat((float) anchor.z).putInt(frame.id());
            if (pose == null) siteUpload.putFloat(0).putFloat(0).putFloat(0).putFloat(1);
            else siteUpload.putFloat(pose.rotation.x).putFloat(pose.rotation.y).putFloat(pose.rotation.z).putFloat(pose.rotation.w);
            // The velocity row's spare component stores the excavated shaft mouth height.
            vector(pose == null ? Vec3.ZERO : pose.velocity, ParticleSpace.storm().localY(frame.entrance().y));
            // at+20.w carries the excavated shaft radius.
            vector(pose == null ? Vec3.ZERO : pose.angularVelocity, frame.shaftRadius());
            vector(Vec3.ZERO, frame.formation().ordinal());
        }
        GpuReplayCommands.namedBufferSubData(buffer, MEMBER_BYTES, siteUpload.flip());
        return gather;
    }

    private void uploadSeats() {
        var changed = (BitSet) uploadedMembers.clone();
        for (int slot = 0; slot < SITES; slot++) {
            var site = sites[slot];
            if (site == null) continue;
            for (var seat : site.seats) {
                int member = seat.member();
                boolean seed = site.initialSeats.contains(seat);
                wanted[member] = new MemberSeat(slot, seat, seed);
                changed.set(member);
            }
        }
        for (int member = changed.nextSetBit(0); member >= 0; member = changed.nextSetBit(member + 1)) {
            var next = wanted[member];
            wanted[member] = null;
            if (java.util.Objects.equals(next, uploaded[member])) {
                changed.clear(member);
                continue;
            }
            uploaded[member] = next;
            uploadedMembers.set(member, next != null);
            int at = member * MEMBER_STRIDE;
            if (next == null) {
                memberUpload.putInt(at + 12, 0);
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
        dirty = false;
    }

    private void vector(Vec3 vector, float w) {
        siteUpload.putFloat((float) vector.x).putFloat((float) vector.y).putFloat((float) vector.z).putFloat(w);
    }

    public void bind(int program, boolean report) {
        boolean enabled = buffer != 0 && hasData();
        GpuUniforms.setIntUniform(program, "uStormGeodeEnabled", enabled && active() ? 1 : 0);
        GpuUniforms.setIntUniform(program, "uStormShaftCount", enabled ? shafts.size() : 0);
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
                    || site.pending.isEmpty()) continue;
            var seated = site.scratch;
            seated.clear();
            for (var seat : site.pending) {
                if ((members.get(seat.member() / 32) & (1 << (seat.member() & 31))) != 0)
                    seated.set(seat.lane());
            }
            if (site.sentRevision != revisions[i] || !seated.equals(site.sentArrivals)) {
                site.sentRevision = revisions[i];
                site.sentArrivals.clear();
                site.sentArrivals.or(seated);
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
        shafts.clear();
        atlas.clear();
        shaftsDirty = true;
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
        static FlightPose flightPose(Minecraft game, UUID id, float partial, StormGeodeVoxels cached) {
            if (game.level == null) return null;
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(game.level);
            if (container == null || !(container.getSubLevel(id) instanceof dev.ryanhcode.sable.sublevel.ClientSubLevel sub)
                    || sub.isRemoved() || !sub.isFinalized() || sub.getPlot() == null) return null;
            var voxels = snapshot(sub, cached);
            if (voxels == null) return null;
            var pose = sub.renderPose(partial);
            var center = pose.position();
            var pivot = pose.rotationPoint();
            var scale = pose.scale();
            if (!pivot.isFinite() || !pose.orientation().isFinite() || !scale.isFinite()
                    || scale.x() <= 0 || scale.y() <= 0 || scale.z() <= 0) return null;
            var old = sub.lastPose().position();
            var now = sub.logicalPose().position();
            return new FlightPose(new Vec3(center.x(), center.y(), center.z()),
                    new Vec3(now.x() - old.x(), now.y() - old.y(), now.z() - old.z()).scale(20),
                    voxels, voxels.pivot(pivot.x(), pivot.y(), pivot.z()), new Quaternionf(pose.orientation()).normalize(),
                    new Vec3(scale.x(), scale.y(), scale.z()), angularVelocity(sub));
        }

        /** Read only already-loaded plot sections. A rigid transform never invalidates block data. */
        private static StormGeodeVoxels snapshot(dev.ryanhcode.sable.sublevel.ClientSubLevel sub, StormGeodeVoxels cached) {
            var plot = sub.getPlot();
            var b = plot.getBoundingBox();
            int x = b.minX(), y = b.minY(), z = b.minZ();
            int w = b.maxX() - x + 1, h = b.maxY() - y + 1, d = b.maxZ() - z + 1;
            var chunks = plot.getLoadedChunks();
            if (chunks.isEmpty() || !StormGeodeVoxels.supported(w, h, d)) return null;
            if (cached != null && cached.matches(x, y, z, w, h, d, chunks.size())) return cached;
            var grid = new StormGeodeVoxels(x, y, z, w, h, d, chunks.size());
            boolean found = false;
            for (var holder : chunks) {
                var chunk = holder.getChunk();
                if (chunk == null) return null;
                int cx = chunk.getPos().getMinBlockX(), cz = chunk.getPos().getMinBlockZ();
                int x0 = Math.max(cx, x), x1 = Math.min(cx + 16, x + w);
                int z0 = Math.max(cz, z), z1 = Math.min(cz + 16, z + d);
                if (x0 >= x1 || z0 >= z1) continue;
                var sections = chunk.getSections();
                for (int i = 0; i < sections.length; i++) {
                    var section = sections[i];
                    if (section == null || section.hasOnlyAir()) continue;
                    int cy = chunk.getSectionYFromSectionIndex(i) << 4;
                    for (int py = Math.max(cy, y); py < Math.min(cy + 16, y + h); py++)
                        for (int pz = z0; pz < z1; pz++) for (int px = x0; px < x1; px++) {
                            var state = section.getBlockState(px & 15, py & 15, pz & 15);
                            // Same whole-block occupancy as StormSableBodies.Body.blocks().
                            if (state.isAir() || state.liquid()) continue;
                            var block = state.getBlock();
                            byte mineral = block == net.minecraft.world.level.block.Blocks.CALCITE ? StormGeodeVoxels.CALCITE
                                    : block instanceof net.minecraft.world.level.block.AmethystClusterBlock ? StormGeodeVoxels.BUD
                                    : block instanceof net.minecraft.world.level.block.AmethystBlock ? StormGeodeVoxels.AMETHYST
                                    : StormGeodeVoxels.BASALT;
                            grid.occupy(px, py, pz, mineral);
                            found = true;
                        }
                }
            }
            return found ? grid : null;
        }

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
            return new Pose(new Vec3(center.x(), center.y(), center.z()), new Vec3(p.x, p.y, p.z),
                    new Quaternionf(pose.orientation()),
                    new Vec3(newAnchor.x - oldAnchor.x, newAnchor.y - oldAnchor.y, newAnchor.z - oldAnchor.z).scale(20),
                    angularVelocity(sub));
        }

        private static Vec3 angularVelocity(dev.ryanhcode.sable.sublevel.ClientSubLevel sub) {
            var delta = new org.joml.Quaterniond(sub.logicalPose().orientation())
                    .mul(new org.joml.Quaterniond(sub.lastPose().orientation()).conjugate());
            double sign = Math.copySign(1, delta.w);
            Vec3 vector = new Vec3(delta.x * sign, delta.y * sign, delta.z * sign);
            double sinHalfAngle = vector.length();
            return sinHalfAngle < 1e-9 ? Vec3.ZERO
                    : vector.scale(40 * Math.atan2(sinHalfAngle, Math.abs(delta.w)) / sinHalfAngle);
        }
    }
}

