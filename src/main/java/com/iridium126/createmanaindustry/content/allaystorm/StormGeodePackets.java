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
    public static final int GATHER = 1, LIFT = 2, CARRY = 3, END = 4, LAUNCH = 5, IMPACT = 6, SHAFT_OPEN = 7, SHAFT_CLOSE = 8;
    public static final int MAX_SEATS = 32768;
    public static final int MAX_WAYPOINTS = 12;
    public static final int APPROACH = 0, OCCUPIED = 1, CHASE = 2, RELEASED = 3;
    private static final int SEATS_PER_PACKET = 8192;
    private static final ClientPayloadHandler<Frame> CLIENT = new ClientPayloadHandler<>();
    private StormGeodePackets() {}

    public record Shaft(Vec3 mouth, float radius) {}

    public record Seat(int member, Vec3 local, int sector, int lane, int generation, int state, List<Integer> route) {
        public Seat(int member, Vec3 local, int sector, int lane) {
            this(member, local, sector, lane, 1, APPROACH, List.of());
        }
    }

    /** Seat and route offsets use the natural anchor or, for a body, the Sable plot anchor. */
    public record Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center,
                        Vec3 entrance, Vec3 naturalAnchor, float radius, float shaftRadius,
                        float power, int revision, boolean initial, boolean delta, int part, int parts, List<Seat> seats)
            implements CustomPacketPayload {
        public Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center, Vec3 entrance,
                     Vec3 naturalAnchor, float radius, float shaftRadius, float power, int revision,
                     boolean initial, List<Seat> seats) {
            this(identity, id, phase, body, center, entrance, naturalAnchor, radius, shaftRadius, power,
                    revision, initial, false, 0, 1, seats);
        }

        // Slot order and generations can change across world loads. Only the
        // occupied assignments from this snapshot may seed a fresh simulation.
        public java.util.Set<Seat> initialOccupants() {
            if (!initial || seats.isEmpty()) return java.util.Set.of();
            var occupied = new java.util.HashSet<Seat>();
            for (var seat : seats) if (seat.state() == OCCUPIED) occupied.add(seat);
            return occupied;
        }

        public Frame withSeats(boolean delta, int part, int parts, List<Seat> seats) {
            return new Frame(identity, id, phase, body, center, entrance, naturalAnchor, radius, shaftRadius,
                    power, revision, initial, delta, part, parts, seats);
        }

        public void send(java.util.function.Consumer<Frame> receiver) {
            int count = Math.ceilDiv(seats.size(), SEATS_PER_PACKET);
            if (count <= 1) { receiver.accept(this); return; }
            for (int i = 0; i < count; i++)
                receiver.accept(withSeats(delta, i, count,
                        seats.subList(i * SEATS_PER_PACKET, Math.min(seats.size(), (i + 1) * SEATS_PER_PACKET))));
        }

        public static final Type<Frame> TYPE = new Type<>(key("storm_geode"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Frame> CODEC =
                StreamCodec.of(StormGeodePackets::encodeFrame, StormGeodePackets::decodeFrame);
        @Override public Type<Frame> type() { return TYPE; }
        public static void handle(Frame packet, IPayloadContext context) {
            context.enqueueWork(() -> CLIENT.dispatch(packet));
        }
    }

    public record Arrival(int id, int revision, long[] seats) {}

    public record Ready(StormIdentity identity, List<Arrival> arrivals) implements CustomPacketPayload {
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
        out.writeFloat(packet.radius);
        out.writeFloat(packet.shaftRadius);
        out.writeFloat(packet.power);
        out.writeVarInt(packet.revision);
        out.writeBoolean(packet.initial);
        out.writeBoolean(packet.delta);
        out.writeByte(packet.part);
        out.writeByte(packet.parts);
        out.writeVarInt(packet.seats.size());
        for (Seat seat : packet.seats) {
            out.writeVarInt(seat.member);
            out.writeShort((int) Math.round(seat.local.x * 64));
            out.writeShort((int) Math.round(seat.local.y * 64));
            out.writeShort((int) Math.round(seat.local.z * 64));
            out.writeByte(seat.sector);
            out.writeShort(seat.lane);
            out.writeVarInt(seat.generation);
            out.writeByte(seat.state);
            out.writeByte(seat.route.size());
            for (int point : seat.route) out.writeInt(point);
        }
    }

    private static Frame decodeFrame(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int id = in.readVarInt(), phase = in.readUnsignedByte();
        UUID body = in.readBoolean() ? in.readUUID() : null;
        Vec3 center = vec(in), entrance = vec(in), naturalAnchor = vec(in);
        float radius = in.readFloat(), shaftRadius = in.readFloat();
        float power = in.readFloat();
        int revision = in.readVarInt();
        boolean initial = in.readBoolean();
        boolean delta = in.readBoolean();
        int part = in.readUnsignedByte(), parts = in.readUnsignedByte();
        int size = in.readVarInt();
        if (!validId(id) || phase < GATHER || phase > SHAFT_CLOSE || size < 0 || size > SEATS_PER_PACKET
                || !Float.isFinite(radius) || radius < 0 || radius > 96 || !Float.isFinite(power) || power < 0 || power > 20
                || !Float.isFinite(shaftRadius) || shaftRadius < 0 || shaftRadius > 128
                || revision <= 0 || parts < 1 || parts > MAX_SEATS / SEATS_PER_PACKET || part >= parts
                || phase >= SHAFT_OPEN && (size != 0 || parts != 1 || shaftRadius <= 0 || body != null)
                || delta && (initial || phase != CARRY))
            throw new DecoderException("Invalid geode frame");
        var members = new BitSet();
        var lanes = new BitSet();
        var seats = new ArrayList<Seat>(size);
        for (int i = 0; i < size; i++) {
            int member = in.readVarInt();
            Vec3 local = new Vec3(in.readShort() / 64d, in.readShort() / 64d, in.readShort() / 64d);
            int sector = in.readUnsignedByte();
            int lane = in.readUnsignedShort();
            int generation = in.readVarInt(), state = in.readUnsignedByte(), points = in.readUnsignedByte();
            if (member < 0 || member >= StormAttackMembers.MAX_MEMBERS || sector >= 8 || members.get(member)
                    || lane >= MAX_SEATS || lanes.get(lane) || generation <= 0 || state > RELEASED
                    || state == RELEASED && !delta
                    || points > MAX_WAYPOINTS || points != 0 && phase != GATHER)
                throw new DecoderException("Invalid geode crew");
            members.set(member);
            lanes.set(lane);
            var route = new ArrayList<Integer>(points);
            for (int j = 0; j < points; j++) route.add(in.readInt());
            seats.add(new Seat(member, local, sector, lane, generation, state, List.copyOf(route)));
        }
        return new Frame(identity, id, phase, body, center, entrance, naturalAnchor,
                radius, shaftRadius, power, revision, initial, delta, part, parts, List.copyOf(seats));
    }

    private static void encodeReady(RegistryFriendlyByteBuf out, Ready packet) {
        identity(out, packet.identity);
        out.writeVarInt(packet.arrivals.size());
        for (var arrival : packet.arrivals) {
            out.writeVarInt(arrival.id);
            out.writeVarInt(arrival.revision);
            out.writeVarInt(arrival.seats.length);
            for (long word : arrival.seats) out.writeLong(word);
        }
    }

    private static Ready decodeReady(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int size = in.readVarInt();
        if (size < 1 || size > 64) throw new DecoderException("Invalid geode readiness batch");
        var arrivals = new ArrayList<Arrival>(size);
        for (int i = 0; i < size; i++) {
            int id = in.readVarInt(), revision = in.readVarInt(), words = in.readVarInt();
            if (!validId(id) || revision <= 0 || words < 0 || words > MAX_SEATS / Long.SIZE)
                throw new DecoderException("Invalid geode readiness");
            long[] seats = new long[words];
            for (int j = 0; j < words; j++) seats[j] = in.readLong();
            arrivals.add(new Arrival(id, revision, seats));
        }
        return new Ready(identity, List.copyOf(arrivals));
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

