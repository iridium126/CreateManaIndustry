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

    private StormInteractionPackets() {}

    public static void register(PayloadRegistrar registrar) {
        registrar.playToClient(Request.TYPE, Request.CODEC, (p, ctx) -> ctx.enqueueWork(() -> REQUESTS.dispatch(p)));
        registrar.playToServer(Active.TYPE, Active.CODEC, (p, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer player) AllayStormManager.interactionClientActive(player, p.storm);
        }));
        registrar.playToServer(Samples.TYPE, Samples.CODEC, (p, ctx) -> ctx.enqueueWork(() -> {
            if (ctx.player() instanceof ServerPlayer player) AllayStormManager.acceptInteractionSamples(player, p);
        }));
        registrar.playToClient(Motion.TYPE, Motion.CODEC, (p, ctx) -> ctx.enqueueWork(() -> MOTION.dispatch(p)));
    }

    public static void installClient(Consumer<Request> requests, Consumer<Motion> motion) {
        REQUESTS.install(requests);
        MOTION.install(motion);
    }

    public record Request(StormIdentity storm, long sequence, int perRegion, List<AABB> regions) implements CustomPacketPayload {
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
        }, b -> {
            var storm = readStorm(b);
            long sequence = b.readVarLong();
            int perRegion = bounded(b, 1, MAX_RECORDS);
            int size = bounded(b, 1, MAX_REGIONS);
            if (size * perRegion > MAX_RECORDS) throw new DecoderException("Storm interaction request over budget");
            var regions = new ArrayList<AABB>(size);
            for (int i = 0; i < size; i++) regions.add(new AABB(readVec(b), readVec(b)));
            return new Request(storm, sequence, perRegion, List.copyOf(regions));
        });
        public int limit() { return perRegion * regions.size(); }
        @Override public Type<Request> type() { return TYPE; }
    }

    public record Active(StormIdentity storm) implements CustomPacketPayload {
        private static final Type<Active> TYPE = typeOf("storm_interaction_active");
        private static final StreamCodec<RegistryFriendlyByteBuf, Active> CODEC =
                StreamCodec.of((b, p) -> writeStorm(b, p.storm), b -> new Active(readStorm(b)));
        @Override public Type<Active> type() { return TYPE; }
    }

    public record Sample(int member, Vec3 position, Vec3 velocity) {}

    public record Samples(StormIdentity storm, long sequence, long tick, long motionRevision, int completeRegions, List<Sample> records)
            implements CustomPacketPayload {
        public static final Type<Samples> TYPE = typeOf("storm_interaction_samples");
        public static final StreamCodec<RegistryFriendlyByteBuf, Samples> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.sequence);
            b.writeLong(p.tick);
            b.writeVarLong(p.motionRevision);
            b.writeShort(p.completeRegions);
            b.writeVarInt(p.records.size());
            for (var record : p.records) writeSample(b, record);
        }, b -> {
            var storm = readStorm(b);
            long sequence = b.readVarLong(), tick = b.readLong(), revision = b.readVarLong();
            int completeRegions = b.readUnsignedShort();
            int size = bounded(b, 0, MAX_RECORDS);
            var records = new ArrayList<Sample>(size);
            for (int i = 0; i < size; i++) records.add(readSample(b));
            return new Samples(storm, sequence, tick, revision, completeRegions, List.copyOf(records));
        });
        @Override public Type<Samples> type() { return TYPE; }
    }

    public record Motion(StormIdentity storm, long revision, long tick, Sample sample, boolean teleport) implements CustomPacketPayload {
        public static final Type<Motion> TYPE = typeOf("storm_interaction_motion");
        public static final StreamCodec<RegistryFriendlyByteBuf, Motion> CODEC = StreamCodec.of((b, p) -> {
            writeStorm(b, p.storm);
            b.writeVarLong(p.revision);
            b.writeLong(p.tick);
            writeSample(b, p.sample);
            b.writeBoolean(p.teleport);
        }, b -> new Motion(readStorm(b), b.readVarLong(), b.readLong(), readSample(b), b.readBoolean()));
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

    private static void writeSample(RegistryFriendlyByteBuf b, Sample sample) {
        b.writeVarInt(sample.member);
        writeVec(b, sample.position);
        b.writeFloat((float) sample.velocity.x);
        b.writeFloat((float) sample.velocity.y);
        b.writeFloat((float) sample.velocity.z);
    }

    private static Sample readSample(RegistryFriendlyByteBuf b) {
        int member = bounded(b, 0, 131071);
        var position = readVec(b);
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
