package com.iridium126.createmanaindustry.content.allaystorm.network;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager;
import com.iridium126.createmanaindustry.content.allaystorm.StormIdentity;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

public final class StormInteractionPackets {
    public static final int MAX_REGIONS = 16, MAX_RECORDS = 512;
    private static final ClientPayloadHandler<Request> REQUESTS = new ClientPayloadHandler<>();
    private static final ClientPayloadHandler<Motion> MOTION = new ClientPayloadHandler<>();
    private static final ClientPayloadHandler<Status> STATUS = new ClientPayloadHandler<>();
    private static final ClientPayloadHandler<Ritual> RITUAL = new ClientPayloadHandler<>();

    private StormInteractionPackets() {}

    public static void register(PayloadRegistrar registrar) {
        registrar.playToClient(Request.TYPE, StormTraffic.measure(Request.CODEC), (p, ctx) -> ctx.enqueueWork(() -> REQUESTS.dispatch(p)));
        registrar.playToServer(Active.TYPE, StormTraffic.measure(Active.CODEC), (p, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer player) AllayStormManager.interactionClientActive(player, p.storm);
        }));
        registrar.playToServer(Samples.TYPE, StormTraffic.measure(Samples.CODEC), (p, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer player) AllayStormManager.acceptInteractionSamples(player, p);
        }));
        registrar.playToClient(Motion.TYPE, StormTraffic.measure(Motion.CODEC), (p, ctx) -> ctx.enqueueWork(() -> MOTION.dispatch(p)));
        registrar.playToClient(Status.TYPE, StormTraffic.measure(Status.CODEC), (p, ctx) -> ctx.enqueueWork(() -> STATUS.dispatch(p)));
        registrar.playToClient(Ritual.TYPE, StormTraffic.measure(Ritual.CODEC), (p, ctx) -> ctx.enqueueWork(() -> RITUAL.dispatch(p)));
        registrar.playToServer(Capture.TYPE, StormTraffic.measure(Capture.CODEC), (p, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer player) AllayStormManager.captureWithBurner(player, p);
        }));
    }

    public static void installClient(Consumer<Request> requests, Consumer<Motion> motion, Consumer<Status> status) {
        REQUESTS.install(requests);
        MOTION.install(motion);
        STATUS.install(status);
    }

    public record Request(StormIdentity storm, long sequence, int perRegion, List<AABB> regions, List<Integer> members) implements CustomPacketPayload {
        public Request(StormIdentity storm, long sequence, int perRegion, List<AABB> regions) {
            this(storm, sequence, perRegion, regions, List.of());
        }
        public static final Type<Request> TYPE = typeOf("storm_interaction_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.sequence);
            b.writeVarInt(p.perRegion);
            b.writeVarInt(p.regions.size());
            for (var region : p.regions) {
                writeVec(b, new Vec3(region.minX, region.minY, region.minZ));
                writeVec(b, new Vec3(region.maxX, region.maxY, region.maxZ));
            }
            b.writeVarInt(p.members.size());
            for (int member : p.members) b.writeVarInt(member);
        }, b -> {
            var storm = readStorm(b);
            long sequence = b.readVarLong();
            int perRegion = bounded(b, 1, MAX_RECORDS);
            int size = bounded(b, 0, MAX_REGIONS);
            var regions = new ArrayList<AABB>(size);
            for (int i = 0; i < size; i++) regions.add(new AABB(readVec(b), readVec(b)));
            int memberCount = bounded(b, 0, MAX_REGIONS - size);
            if (size + memberCount == 0 || (size + memberCount) * perRegion > MAX_RECORDS)
                throw new DecoderException("Storm interaction request over budget");
            var members = new ArrayList<Integer>(memberCount);
            for (int i = 0; i < memberCount; i++) members.add(bounded(b, 0, 131071));
            return new Request(storm, sequence, perRegion, List.copyOf(regions), List.copyOf(members));
        });
        public int slots() { return regions.size() + members.size(); }
        public int limit() { return perRegion * regions.size() + members.size(); }
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Active(StormIdentity storm) implements CustomPacketPayload {
        private static final Type<Active> TYPE = typeOf("storm_interaction_active");
        private static final StreamCodec<RegistryFriendlyByteBuf, Active> CODEC =
                StreamCodec.of((b, p) -> writeStorm(b, p.storm), b -> new Active(readStorm(b)));
        @Override public Type<Active> type() { return TYPE; }
    }

    public record Sample(int member, Vec3 position, Vec3 velocity) {}

    public static void installRitualClient(Consumer<Ritual> launch) {
        RITUAL.install(launch);
    }

    /** Origins are in member-index order. The remaining initial members use the growth ring. */
    public record Ritual(StormIdentity storm, List<Vec3> origins) implements CustomPacketPayload {
        public Ritual { origins = List.copyOf(origins); }
        public static final Type<Ritual> TYPE = typeOf("storm_ritual_launch");
        public static final StreamCodec<RegistryFriendlyByteBuf, Ritual> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarInt(p.origins.size());
            for (var origin : p.origins) writeVec(b, origin);
        }, b -> {
            var storm = readStorm(b);
            int count = bounded(b, 0, 1024);
            var origins = new ArrayList<Vec3>(count);
            for (int i = 0; i < count; i++) origins.add(readVec(b));
            return new Ritual(storm, origins);
        });
        @Override public Type<Ritual> type() { return TYPE; }
    }

    public record Capture(StormIdentity storm, int member, InteractionHand hand) implements CustomPacketPayload {
        public static final Type<Capture> TYPE = typeOf("storm_capture");
        public static final StreamCodec<RegistryFriendlyByteBuf, Capture> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarInt(p.member);
            b.writeBoolean(p.hand == InteractionHand.OFF_HAND);
        }, b -> new Capture(readStorm(b), bounded(b, 0, 131071),
                b.readBoolean() ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND));
        @Override public Type<Capture> type() { return TYPE; }
    }

    public record Traits(float scale, float weight, float speed, float lift, int flags) {
        public static final Traits NORMAL = new Traits(1, 1, 1, 0, 0);
        public static final int INVISIBLE = 1, GLOWING = 2;
    }

    public record Status(StormIdentity storm, long revision, int member, Traits traits) implements CustomPacketPayload {
        public static final Type<Status> TYPE = typeOf("storm_member_status");
        public static final StreamCodec<RegistryFriendlyByteBuf, Status> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.revision);
            b.writeVarInt(p.member);
            b.writeFloat(p.traits.scale);
            b.writeFloat(p.traits.weight);
            b.writeFloat(p.traits.speed);
            b.writeFloat(p.traits.lift);
            b.writeByte(p.traits.flags);
        }, b -> {
            var storm = readStorm(b);
            long revision = b.readVarLong();
            int member = bounded(b, 0, 131071);
            var traits = new Traits(b.readFloat(), b.readFloat(), b.readFloat(), b.readFloat(), b.readUnsignedByte());
            if (!Float.isFinite(traits.scale) || !Float.isFinite(traits.weight)
                    || !Float.isFinite(traits.speed) || !Float.isFinite(traits.lift))
                throw new DecoderException("Non-finite storm member status");
            return new Status(storm, revision, member, traits);
        });
        @Override public Type<Status> type() { return TYPE; }
    }

    public record Samples(StormIdentity storm, long sequence, long tick, long motionRevision, int completeRegions, List<Sample> records)
            implements CustomPacketPayload {
        public static final Type<Samples> TYPE = typeOf("storm_interaction_samples");
        public static final StreamCodec<RegistryFriendlyByteBuf, Samples> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.sequence);
            b.writeLong(p.tick);
            b.writeVarLong(p.motionRevision);
            b.writeShort(p.completeRegions);
            if (p.records.size() > MAX_RECORDS)
                throw new io.netty.handler.codec.EncoderException("Storm interaction batch exceeds budget");
            // GPU readbacks are floats. Preserve exact doubles for any other producer.
            boolean compact = true;
            for (var record : p.records) {
                Vec3 v = record.position;
                if (v.x != (float) v.x || v.y != (float) v.y || v.z != (float) v.z) {
                    compact = false;
                    break;
                }
            }
            b.writeVarInt((p.records.size() << 1) | (compact ? 1 : 0));
            for (var record : p.records) writeSample(b, record, compact);
        }, b -> {
            var storm = readStorm(b);
            long sequence = b.readVarLong(), tick = b.readLong(), revision = b.readVarLong();
            int completeRegions = b.readUnsignedShort();
            int header = bounded(b, 0, MAX_RECORDS * 2 + 1);
            int size = header >>> 1;
            var records = new ArrayList<Sample>(size);
            for (int i = 0; i < size; i++) records.add(readSample(b, (header & 1) != 0));
            return new Samples(storm, sequence, tick, revision, completeRegions, List.copyOf(records));
        });
        @Override public Type<Samples> type() { return TYPE; }
    }

    public record Motion(StormIdentity storm, long revision, long tick, Sample sample, boolean teleport, int presence) implements CustomPacketPayload {
        public static final int KEEP = 0, REMOVE = 1, RESTORE = 2, IMPULSE = 3;

        public Motion(StormIdentity storm, long revision, long tick, Sample sample, boolean teleport) {
            this(storm, revision, tick, sample, teleport, KEEP);
        }
        public static final Type<Motion> TYPE = typeOf("storm_interaction_motion");
        public static final StreamCodec<RegistryFriendlyByteBuf, Motion> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.revision);
            b.writeLong(p.tick);
            writeSample(b, p.sample, false);
            b.writeBoolean(p.teleport);
            b.writeVarInt(p.presence);
        }, b -> new Motion(readStorm(b), b.readVarLong(), b.readLong(), readSample(b, false), b.readBoolean(), bounded(b, KEEP, IMPULSE)));
        @Override public Type<Motion> type() { return TYPE; }
    }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> typeOf(String path) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(CreateManaIndustry.MODID, path));
    }

    private static void writeStorm(RegistryFriendlyByteBuf b, StormIdentity storm) {
        b.writeResourceLocation(storm.dimension());
        b.writeLong(storm.epoch());
    }

    private static StormIdentity readStorm(RegistryFriendlyByteBuf b) {
        return new StormIdentity(b.readResourceLocation(), b.readLong());
    }

    private static void writeVec(RegistryFriendlyByteBuf b, Vec3 value) {
        b.writeDouble(value.x);
        b.writeDouble(value.y);
        b.writeDouble(value.z);
    }

    private static Vec3 readVec(RegistryFriendlyByteBuf b) {
        var value = new Vec3(b.readDouble(), b.readDouble(), b.readDouble());
        if (!(Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z)))
            throw new DecoderException("Non-finite storm interaction vector");
        return value;
    }

    private static void writeSample(RegistryFriendlyByteBuf b, Sample sample, boolean compact) {
        b.writeVarInt(sample.member);
        if (compact) {
            b.writeFloat((float) sample.position.x);
            b.writeFloat((float) sample.position.y);
            b.writeFloat((float) sample.position.z);
        } else writeVec(b, sample.position);
        b.writeFloat((float) sample.velocity.x);
        b.writeFloat((float) sample.velocity.y);
        b.writeFloat((float) sample.velocity.z);
    }

    private static Sample readSample(RegistryFriendlyByteBuf b, boolean compact) {
        int member = bounded(b, 0, 131071);
        var position = compact ? new Vec3(b.readFloat(), b.readFloat(), b.readFloat()) : readVec(b);
        if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z))
            throw new DecoderException("Non-finite storm interaction position");
        var velocity = new Vec3(b.readFloat(), b.readFloat(), b.readFloat());
        if (!(Double.isFinite(velocity.x) && Double.isFinite(velocity.y) && Double.isFinite(velocity.z)))
            throw new DecoderException("Non-finite storm interaction velocity");
        return new Sample(member, position, velocity);
    }

    private static int bounded(RegistryFriendlyByteBuf b, int min, int max) {
        int value = b.readVarInt();
        if (value < min || value > max) throw new DecoderException("Storm interaction value out of range");
        return value;
    }
}
