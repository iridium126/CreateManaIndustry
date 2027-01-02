package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormRanks;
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

public final class StormFormationPackets {
    public static final int GATHER = 1, LIFT = 2, CARRY = 3, END = 4, LAUNCH = 5, IMPACT = 6, SHAFT_OPEN = 7, SHAFT_CLOSE = 8;
    public static final int MAX_SEATS = 32768;
    public static final int MAX_WAYPOINTS = 12;
    public static final int APPROACH = 0, OCCUPIED = 1, CHASE = 2, RELEASED = 3;
    static final int SEATS_PER_PACKET = 480;
    private static final ClientPayloadHandler<Frame> CLIENT = new ClientPayloadHandler<>();
    private StormFormationPackets() {}

    // Before fragmentation: a timeout can reassign the member just returned by
    // another lane. A RELEASED + CHASE pair is represented by a full snapshot.
    static boolean uniqueCrew(List<Seat> seats) {
        if (seats.size() < 2) return true;
        var seen = new it.unimi.dsi.fastutil.ints.IntOpenHashSet(seats.size());
        for (var seat : seats) if (!seen.add(seat.member())) return false;
        return true;
    }

    public enum Formation { CIRCULAR, FREE_ASSEMBLY, PROJECTED }

    public record Shaft(Vec3 mouth, float radius, double halfX, double halfZ) {
        public Shaft(Vec3 mouth, float radius) { this(mouth, radius, radius, radius); }
        public static Shaft of(Frame frame) {
            var grid = frame.grid();
            return grid == null ? new Shaft(frame.entrance(), frame.shaftRadius())
                    : new Shaft(frame.entrance(), frame.shaftRadius(), grid.width()*.5, grid.depth()*.5);
        }
    }

    public record Seat(int member, Vec3 local, int sector, int lane, int generation, int state, List<Integer> route) {
        public Seat(int member, Vec3 local, int sector, int lane) {
            this(member, local, sector, lane, 1, APPROACH, List.of());
        }
    }

    /** Seat and route offsets use the natural anchor or, for a body, the Sable plot anchor. */
    public record Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center,
                        Vec3 entrance, Vec3 naturalAnchor, float radius, float shaftRadius,
                        float power, int revision, boolean initial, boolean delta, int part, int parts, List<Seat> seats,
                        float craterRadius, boolean wet, Formation formation, StormShaftPackets.Grid grid)
            implements CustomPacketPayload {
        public Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center,
                        Vec3 entrance, Vec3 naturalAnchor, float radius, float shaftRadius,
                        float power, int revision, boolean initial, boolean delta, int part, int parts, List<Seat> seats,
                        float craterRadius, boolean wet) {
            this(identity, id, phase, body, center, entrance, naturalAnchor, radius, shaftRadius, power, revision,
                    initial, delta, part, parts, seats, craterRadius, wet, Formation.CIRCULAR, null);
        }

        public Frame(StormIdentity identity, int id, int phase, UUID body, Vec3 center, Vec3 entrance,
                     Vec3 naturalAnchor, float radius, float shaftRadius, float power, int revision, boolean initial,
                     boolean delta, int part, int parts, List<Seat> seats) {
            this(identity, id, phase, body, center, entrance, naturalAnchor, radius, shaftRadius, power,
                    revision, initial, delta, part, parts, seats, 0, false);
        }

        Frame impact(GeodeImpactProfile profile) {
            return new Frame(identity, id, IMPACT, body, center, entrance, naturalAnchor, profile.radius(),
                    0, profile.power(), revision, false, false, 0, 1, List.of(), profile.crater(), profile.wet(), formation, null);
        }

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
                    power, revision, initial, delta, part, parts, seats, craterRadius, wet, formation, grid);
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
                StreamCodec.of(StormFormationPackets::encodeFrame, StormFormationPackets::decodeFrame);
        @Override public Type<Frame> type() { return TYPE; }
        public static void handle(Frame packet, IPayloadContext context) {
            context.enqueueWork(() -> CLIENT.dispatch(packet));
        }
    }

    public record Arrival(int id, int revision, long[] seats) {}

    public record Ready(StormIdentity identity, List<Arrival> arrivals) implements CustomPacketPayload {
        public static final Type<Ready> TYPE = new Type<>(key("storm_geode_ready"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Ready> CODEC =
                StreamCodec.of(StormFormationPackets::encodeReady, StormFormationPackets::decodeReady);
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
        out.writeByte(packet.formation.ordinal());
        if (packet.grid != null) packet.grid.write(out);
        out.writeBoolean(packet.body != null);
        if (packet.body != null) out.writeUUID(packet.body);
        vec(out, packet.center);
        vec(out, packet.entrance);
        vec(out, packet.naturalAnchor);
        out.writeFloat(packet.radius);
        out.writeFloat(packet.shaftRadius);
        out.writeFloat(packet.power);
        if (packet.phase == IMPACT) {
            out.writeFloat(packet.craterRadius);
            out.writeBoolean(packet.wet);
        }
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
            boolean compact = compactRoute(seat.route);
            out.writeByte(seat.sector | seat.state << 3 | (compact ? 32 : 0));
            out.writeShort(seat.lane);
            out.writeVarInt(seat.generation);
            out.writeByte(seat.route.size());
            int last = 0;
            for (int point : seat.route) {
                if (compact) {
                    for (int shift = 0; shift < 30; shift += 10)
                        out.writeByte((point >>> shift) - (last >>> shift));
                } else out.writeInt(point);
                last = point;
            }
        }
    }

    // Each coordinate occupies ten bits. Modular differences also cross the signed zero seam.
    private static boolean compactRoute(List<Integer> route) {
        if (route.isEmpty()) return false;
        int last = 0;
        for (int point : route) {
            if ((point >>> 30) != 0) return false;
            for (int shift = 0; shift < 30; shift += 10) {
                int diff = ((point >>> shift) - (last >>> shift)) & 1023;
                if (diff >= 128 && diff < 896) return false;
            }
            last = point;
        }
        return true;
    }

    private static Frame decodeFrame(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int id = in.readVarInt(), phase = in.readUnsignedByte();
        int mode = in.readUnsignedByte();
        if (mode >= Formation.values().length) throw new DecoderException("Invalid formation");
        var formation = Formation.values()[mode];
        var grid = formation == Formation.PROJECTED && phase == SHAFT_OPEN ? StormShaftPackets.Grid.read(in) : null;
        UUID body = in.readBoolean() ? in.readUUID() : null;
        Vec3 center = vec(in), entrance = vec(in), naturalAnchor = vec(in);
        float radius = in.readFloat(), shaftRadius = in.readFloat();
        float power = in.readFloat();
        float crater = phase == IMPACT ? in.readFloat() : 0;
        boolean wet = phase == IMPACT && in.readBoolean();
        int revision = in.readVarInt();
        boolean initial = in.readBoolean();
        boolean delta = in.readBoolean();
        int part = in.readUnsignedByte(), parts = in.readUnsignedByte();
        int size = in.readVarInt();
        if (!validId(id) || phase < GATHER || phase > SHAFT_CLOSE || size < 0 || size > SEATS_PER_PACKET
                || !Float.isFinite(radius) || radius < 0 || radius > 96 || !Float.isFinite(power) || power < 0 || power > 20
                || !Float.isFinite(crater) || crater < 0 || crater > 48
                || !Float.isFinite(shaftRadius) || shaftRadius < 0 || shaftRadius > (formation == Formation.PROJECTED ? 512 : 128)
                || revision <= 0 || parts < 1 || parts > Math.ceilDiv(MAX_SEATS, SEATS_PER_PACKET) || part >= parts
                || part * SEATS_PER_PACKET + size > MAX_SEATS
                || part + 1 < parts && size != SEATS_PER_PACKET
                || phase >= END && (size != 0 || parts != 1)
                || phase >= SHAFT_OPEN && (size != 0 || parts != 1 || shaftRadius <= 0 || body != null)
                || delta && (initial || phase != CARRY))
            throw new DecoderException("Invalid geode frame");
        var members = new BitSet();
        var lanes = new BitSet();
        var seats = new ArrayList<Seat>(size);
        for (int i = 0; i < size; i++) {
            int member = in.readVarInt();
            Vec3 local = new Vec3(in.readShort() / 64d, in.readShort() / 64d, in.readShort() / 64d);
            int flags = in.readUnsignedByte();
            int sector = flags & 7, state = (flags >>> 3) & 3;
            boolean compact = (flags & 32) != 0;
            int lane = in.readUnsignedShort();
            int generation = in.readVarInt(), points = in.readUnsignedByte();
            if (member < 0 || member >= StormAttackMembers.MAX_MEMBERS || flags >= 64 || members.get(member)
                    || lane >= MAX_SEATS || lanes.get(lane) || generation <= 0 || state > RELEASED
                    || state == RELEASED && !delta
                    || points > MAX_WAYPOINTS || points != 0 && phase != GATHER)
                throw new DecoderException("Invalid geode crew id=" + id + " rev=" + revision + " phase=" + phase
                        + " delta=" + delta + " member=" + member + " duplicateMember=" + (member>=0 && members.get(member))
                        + " lane=" + lane + " duplicateLane=" + lanes.get(lane) + " generation=" + generation
                        + " flags=" + flags + " points=" + points);
            members.set(member);
            lanes.set(lane);
            var route = new ArrayList<Integer>(points);
            int last = 0;
            for (int j = 0; j < points; j++) {
                int point = 0;
                if (compact) {
                    for (int shift = 0; shift < 30; shift += 10)
                        point |= (((last >>> shift) + in.readByte()) & 1023) << shift;
                } else point = in.readInt();
                route.add(point);
                last = point;
            }
            seats.add(new Seat(member, local, sector, lane, generation, state, List.copyOf(route)));
        }
        return new Frame(identity, id, phase, body, center, entrance, naturalAnchor,
                radius, shaftRadius, power, revision, initial, delta, part, parts, List.copyOf(seats), crater, wet, formation, grid);
    }

    private static void encodeReady(RegistryFriendlyByteBuf out, Ready packet) {
        identity(out, packet.identity);
        out.writeVarInt(packet.arrivals.size());
        for (var arrival : packet.arrivals) {
            out.writeVarInt(arrival.id);
            out.writeVarInt(arrival.revision);
            StormRanks.writeSeats(out, arrival.seats);
        }
    }

    private static Ready decodeReady(RegistryFriendlyByteBuf in) {
        var identity = identity(in);
        int size = in.readVarInt();
        if (size < 1 || size > 64) throw new DecoderException("Invalid geode readiness batch");
        var arrivals = new ArrayList<Arrival>(size);
        for (int i = 0; i < size; i++) {
            int id = in.readVarInt(), revision = in.readVarInt();
            if (!validId(id) || revision <= 0) throw new DecoderException("Invalid geode readiness");
            arrivals.add(new Arrival(id, revision, StormRanks.readSeats(in)));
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
