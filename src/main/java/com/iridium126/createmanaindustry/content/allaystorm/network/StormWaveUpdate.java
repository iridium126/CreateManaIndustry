package com.iridium126.createmanaindustry.content.allaystorm.network;

import com.iridium126.createmanaindustry.content.allaystorm.AllayHelix;
import com.iridium126.createmanaindustry.content.allaystorm.DomeGatherState;
import com.iridium126.createmanaindustry.content.allaystorm.HelixGatherFrame;
import com.iridium126.createmanaindustry.content.allaystorm.StormAttack;
import com.iridium126.createmanaindustry.infrastructure.network.ClientPayloadHandler;
import io.netty.handler.codec.DecoderException;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/** Dynamic part of an already installed Dome or linear Helix plan. */
public record StormWaveUpdate(int id, long epoch, int seed, int target, boolean locked,
                              float assemble, DomeGatherState flows, Aim aim) implements CustomPacketPayload {
    public record Aim(Vec3 center, Vec3 axis, double exit, float seconds, HelixGatherFrame reference) {
        public Aim {
            if (!(Math.abs(center.x) <= 32e6 && Math.abs(center.y) <= 32e6 && Math.abs(center.z) <= 32e6
                    && Math.abs(axis.lengthSqr() - 1) <= .002 && exit >= -32 && exit <= 928
                    && Float.isFinite(seconds))) throw new DecoderException("Invalid Helix aim");
        }
    }

    public static final Type<StormWaveUpdate> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath("createmanaindustry", "storm_wave_update"));
    public static final StreamCodec<RegistryFriendlyByteBuf, StormWaveUpdate> CODEC =
            StreamCodec.of(StormWaveUpdate::encode, StormWaveUpdate::decode);
    private static final ClientPayloadHandler<StormWaveUpdate> CLIENT = new ClientPayloadHandler<>();

    private static void encode(RegistryFriendlyByteBuf b, StormWaveUpdate p) {
        b.writeVarInt(p.id);
        b.writeLong(p.epoch);
        b.writeVarInt(p.seed);
        b.writeVarInt(p.target);
        b.writeBoolean(p.locked);
        b.writeFloat(p.assemble);
        b.writeBoolean(p.aim != null);
        if (p.aim == null) {
            p.flows.write(b);
        } else {
            // Preserve the doubles used by linearFlight before it rounds its control points to float.
            b.writeVec3(p.aim.center);
            b.writeVec3(p.aim.axis);
            b.writeDouble(p.aim.exit);
            b.writeFloat(p.aim.seconds);
            p.aim.reference.write(b);
        }
    }

    private static StormWaveUpdate decode(RegistryFriendlyByteBuf b) {
        int id = b.readVarInt();
        long epoch = b.readLong();
        int seed = b.readVarInt(), target = b.readVarInt();
        boolean locked = b.readBoolean();
        float assemble = b.readFloat();
        if (id <= 0 || id >= 1 << 24 || !Float.isFinite(assemble))
            throw new DecoderException("Invalid attack update");
        Aim aim = b.readBoolean() ? new Aim(b.readVec3(), b.readVec3(), b.readDouble(), b.readFloat(),
                HelixGatherFrame.read(b)) : null;
        return new StormWaveUpdate(id, epoch, seed, target, locked, assemble,
                aim == null ? DomeGatherState.read(b) : DomeGatherState.EMPTY, aim);
    }

    public ClientboundStormWavePacket merge(ClientboundStormWavePacket old) {
        if (old == null || old.abort() || old.locked() || old.waveId() != id || old.epoch() != epoch
                || old.waveSeed() != seed || (aim == null ? !old.dome() : !old.helixAttack())
                || assemble < old.startSec() || !locked && assemble != old.assembleSec()
                || !flows.extendsState(old.gatherFlows())) return null;
        double x = old.centerX(), y = old.centerY(), z = old.centerZ();
        float seconds = old.centerSec();
        var history = old.gatherFrames();
        AllayHelix.Flight flight = null;
        if (aim != null) {
            var previous = old.helix();
            var roster = new AllayHelix.Selection(previous.armA(), previous.armB(), old.members(), old.groupEnds());
            flight = AllayHelix.linearFlight(roster, aim.center, aim.axis, aim.exit, assemble, previous.template());
            x = aim.center.x;
            y = aim.center.y;
            z = aim.center.z;
            seconds = aim.seconds;
            int keep = locked ? 0 : Math.min(8, history.length);
            if (keep > 0) {
                var last = history[history.length-1];
                if (aim.reference.version() <= last.version()) return null;
                if (aim.reference.version() != last.version()+1
                        || Math.abs(aim.reference.seconds()-last.seconds()-HelixGatherFrame.STEP) > .001f) keep = 0;
            }
            var frames = new HelixGatherFrame[keep+1];
            System.arraycopy(history, history.length-keep, frames, 0, keep);
            frames[keep] = aim.reference;
            history = frames;
        }
        float end = flight == null ? assemble + 60.25f : AllayHelix.deadline(flight);
        if (end < assemble || end - old.startSec() > 600) return null;
        return new ClientboundStormWavePacket(id, epoch, locked ? StormAttack.EVENT_LOCK : StormAttack.EVENT_UPDATE,
                seed, target, old.swordTier(), old.columns(), old.perColumn(), old.startSec(), assemble, assemble, end,
                old.crownX(), old.crownY(), old.crownZ(), old.crownRadius(), new int[0], old.path(), old.landings(),
                old.attackType(), locked ? 4 : 1, old.groupEnds(), x, y, z, old.orientation(), old.direction(),
                seconds, old.fallbackReason(), flight, new long[0], flows, history);
    }

    public static void install(Consumer<StormWaveUpdate> handler) { CLIENT.install(handler); }
    public static void handle(StormWaveUpdate p, IPayloadContext ctx) { ctx.enqueueWork(() -> CLIENT.dispatch(p)); }
    @Override public Type<StormWaveUpdate> type() { return TYPE; }
}
