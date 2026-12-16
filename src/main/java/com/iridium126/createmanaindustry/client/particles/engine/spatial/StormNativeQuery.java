package com.iridium126.createmanaindustry.client.particles.engine.spatial;

import com.iridium126.createmanaindustry.client.particles.engine.ParticleSpace;

import com.iridium126.createmanaindustry.client.allaystorm.AllayStormRuntime;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.*;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.nio.ByteBuffer;
import java.util.ArrayList;

import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.*;

/** A single request frozen alongside the simulation input that will answer it. */
record StormNativeQuery(Request request, long revision, ParticleSpace space) {
    StormNativeQuery(Request request, long revision) { this(request, revision, ParticleSpace.storm()); }
    StormNativeQuery {
        if (request.slots() < 1 || request.slots() > STORM_INTERACTION_SLOTS || request.perRegion() < 1
                || request.perRegion() > STORM_INTERACTION_LIMIT / request.slots())
            throw new IllegalArgumentException("Invalid native interaction budget");
    }

    int bytes() {
        return (2 * request.regions().size() + request.members().size()) * STORM_PLAYER_BYTES;
    }

    void write(ByteBuffer out) {
        for (var region : request.regions()) {
            var box = region.move(-space.x(),-space.y(),-space.z());
            vector(out, box.minX, box.minY, box.minZ);
            vector(out, box.maxX, box.maxY, box.maxZ);
        }
        for (int member : request.members()) vector(out, member, 0, 0);
    }

    private static void vector(ByteBuffer out, double x, double y, double z) {
        out.putFloat((float)x).putFloat((float)y).putFloat((float)z).putInt(0);
    }

    private static Vec3 vector(ByteBuffer data, int start) {
        return new Vec3(data.getFloat(start), data.getFloat(start+4), data.getFloat(start+8));
    }

    Samples decode(ByteBuffer data, long tick) {
        var rows = new ArrayList<Sample>();
        var seen = new IntOpenHashSet();
        int complete = 0, cap = request.perRegion();
        int base = STORM_INTERACTION_OFFSET + STORM_INTERACTION_SLOTS * Integer.BYTES;
        for (int i=0; i<request.slots(); i++) {
            int reported = data.getInt(STORM_INTERACTION_OFFSET + i*4);
            boolean region = i < request.regions().size();
            if (region && reported >= 0 && reported <= cap) complete |= 1 << i;
            for (int j=0; j<Math.min(reported, region ? cap : 1); j++) {
                int at = base + (i*cap+j)*STORM_INTERACTION_STRIDE;
                int member = data.getInt(at);
                if (seen.add(member)) rows.add(new Sample(member, space.world(vector(data, at+4)), vector(data, at+16)));
            }
        }
        return new Samples(request.storm(), request.sequence(), tick, revision, complete, rows);
    }

    void publish(ByteBuffer data, long tick) {
        var level = Minecraft.getInstance().level;
        if (level == null || level.getGameTime()-tick > 6 || !request.storm().dimension().equals(level.dimension().location())
                || !request.storm().equals(AllayStormRuntime.INSTANCE.identity())) return;
        PacketDistributor.sendToServer(decode(data, tick));
    }
}
