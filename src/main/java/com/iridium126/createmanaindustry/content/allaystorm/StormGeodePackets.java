package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.minecraft.world.phys.Vec3;

public final class StormGeodePackets {
    public static final int GATHER = 1, LIFT = 2, CARRY = 3, END = 4, LAUNCH = 5, IMPACT = 6;
    public static final int MAX_SEATS = 32768;
    private static final ClientPayloadHandler<Frame> CLIENT = new ClientPayloadHandler<>();
    private StormGeodePackets() {}

    public record Seat(int member, Vec3 local, int sector, int lane) {}

    /** Seat and ring offsets use the natural anchor or, for a body, the Sable plot anchor. */
    public record Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center,
                        Vec3 entrance, Vec3 naturalAnchor, Vec3 ringOffset, float radius, float shaftRadius,
                        float lowerSeatOpenY, float power, List<Seat> seats)
            implements CustomPacketPayload {
        public static final Type<Frame> TYPE = new Type<>(key("storm_geode"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Frame> CODEC =
                StreamCodec.of(StormGeodePackets::encodeFrame, StormGeodePackets::decodeFrame);
        @Override public Type<Frame> type() { return TYPE; }
        public static void handle(Frame packet, IPayloadContext context) {
            context.enqueueWork(() -> CLIENT.dispatch(packet));
        }
    }

    public record Ready(StormIdentity identity, int[] ids, int[] counts) implements CustomPacketPayload {
        public static final Type<Ready> TYPE = new Type<>(key("storm_geode_ready"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Ready> CODEC =
                StreamCodec.of(StormGeodePackets::encodeReady, StormGeodePackets::decodeReady);
        @Override public Type<Ready> type() { return TYPE; }
        public static void handle(Ready packet, IPayloadContext context) {
            context.enqueueWork(() -> AllayStormManager.geodeReady(packet, context));
        }
    }

    public static void install(Consumer<? super Frame> handler) { CLIENT.install(handler); }

    private static ResourceLocation key(String name) {
        return ResourceLocation.fromNamespaceAndPath("createmanaindustry", name);
    }

    private static void encodeFrame(RegistryFriendlyByteBuf out, Frame packet) {
        identity(out, packet.identity);
        out.writeVarInt(packet.id);
        out.writeByte(packet.phase);
        out.writeBoolean(packet.body != null);
        if (packet.body != null) out.writeUUID(packet.body);
        vec(out, packet.center);
        vec(out, packet.entrance);
        vec(out, packet.naturalAnchor);
        vec(out, packet.ringOffset);
        out.writeFloat(packet.radius);
        out.writeFloat(packet.shaftRadius);
        if (packet.phase == LIFT) out.writeFloat(packet.lowerSeatOpenY);
        out.writeFloat(packet.power);
        out.writeVarInt(packet.seats.size());
        for (Seat seat : packet.seats) {
            out.writeVarInt(seat.member);
            out.writeShort((int) Math.round(seat.local.x * 64));
            out.writeShort((int) Math.round(seat.local.y * 64));
            out.writeShort((int) Math.round(seat.local.z * 64));
            out.writeByte(seat.sector);
            out.writeShort(seat.lane);
        }
    }

    private static Frame decodeFrame(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int id = in.readVarInt(), phase = in.readUnsignedByte();
        UUID body = in.readBoolean() ? in.readUUID() : null;
        Vec3 center = vec(in), entrance = vec(in), naturalAnchor = vec(in), ringOffset = vec(in);
        float radius = in.readFloat(), shaftRadius = in.readFloat();
        float lowerSeatOpenY = phase == LIFT ? in.readFloat() : 0;
        float power = in.readFloat();
        int size = in.readVarInt();
        if (!validId(id) || phase < GATHER || phase > IMPACT || size < 0 || size > MAX_SEATS
                || !Float.isFinite(radius) || radius < 0 || radius > 96 || !Float.isFinite(power) || power < 0 || power > 20
                || !Float.isFinite(shaftRadius) || shaftRadius < 0 || shaftRadius > 128
                || !(Math.abs(lowerSeatOpenY) <= 4096))
            throw new DecoderException("Invalid geode frame");
        var members = new BitSet();
        var lanes = new BitSet();
        var seats = new ArrayList<Seat>(size);
        for (int i = 0; i < size; i++) {
            int member = in.readVarInt();
            Vec3 local = new Vec3(in.readShort() / 64d, in.readShort() / 64d, in.readShort() / 64d);
            int sector = in.readUnsignedByte();
            int lane = in.readUnsignedShort();
            if (member < 0 || member >= StormAttackMembers.MAX_MEMBERS || sector >= 8 || members.get(member)
                    || lane >= MAX_SEATS || lanes.get(lane))
                throw new DecoderException("Invalid geode crew");
            members.set(member);
            lanes.set(lane);
            seats.add(new Seat(member, local, sector, lane));
        }
        return new Frame(identity, id, phase, body, center, entrance, naturalAnchor, ringOffset,
                radius, shaftRadius, lowerSeatOpenY, power, List.copyOf(seats));
    }

    private static void encodeReady(RegistryFriendlyByteBuf out, Ready packet) {
        identity(out, packet.identity);
        out.writeVarInt(packet.ids.length);
        for (int i = 0; i < packet.ids.length; i++) {
            out.writeVarInt(packet.ids[i]);
            out.writeVarInt(packet.counts[i]);
        }
    }

    private static Ready decodeReady(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int size = in.readVarInt();
        if (size < 1 || size > 64) throw new DecoderException("Invalid geode readiness batch");
        int[] ids = new int[size], counts = new int[size];
        for (int i = 0; i < size; i++) {
            ids[i] = in.readVarInt();
            counts[i] = in.readVarInt();
            if (!validId(ids[i]) || counts[i] < 0 || counts[i] > MAX_SEATS)
                throw new DecoderException("Invalid geode readiness");
        }
        return new Ready(identity, ids, counts);
    }

    private static boolean validId(int id) { return id > 0 && id < (1 << 24); }

    private static void identity(RegistryFriendlyByteBuf out, StormIdentity identity) {
        out.writeResourceLocation(identity.dimension());
        out.writeLong(identity.epoch());
    }

    private static StormIdentity identity(RegistryFriendlyByteBuf in) {
        return new StormIdentity(in.readResourceLocation(), in.readLong());
    }

    private static void vec(RegistryFriendlyByteBuf out, Vec3 value) {
        out.writeDouble(value.x).writeDouble(value.y).writeDouble(value.z);
    }

    private static Vec3 vec(RegistryFriendlyByteBuf in) {
        Vec3 value = new Vec3(in.readDouble(), in.readDouble(), in.readDouble());
        if (!(Math.abs(value.x) <= 3.2e7 && Math.abs(value.y) <= 4096 && Math.abs(value.z) <= 3.2e7))
            throw new DecoderException("Invalid geode position");
        return value;
    }
}

