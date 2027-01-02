package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;

/** Durable controller state. Sable owns the rigid pose and velocities. */
record StormBodyFlight(int phase, long started, Vec3 shaft, Vec3 mouth, double shaftRadius, double radius,
                         StormGeodeMotion.Orbit orbit, List<StormCarryCrew.CarrySeat> seats, int[] crew) {
    // Appended only. These ordinals are persistent.
    enum Round { NATURAL, PLAYER, MOUNTAIN, QUARRY, CHAMBER;
        static Round read(CompoundTag tag) {
            int id = tag.getInt("Round");
            return id > 0 && id < values().length ? values()[id] : NATURAL;
        }
    }
    static final String KEY = "Airborne";

    CompoundTag save(long epoch) {
        var tag = new CompoundTag();
        tag.putLong("Epoch", epoch);
        tag.putInt("Phase", phase);
        tag.putLong("Started", started);
        tag.putDouble("X", shaft.x);
        tag.putDouble("Y", shaft.y);
        tag.putDouble("Z", shaft.z);
        tag.putDouble("Mouth", mouth.y);
        tag.putDouble("ShaftRadius", shaftRadius);
        tag.putDouble("Radius", radius);
        if (orbit != null) {
            tag.putDouble("OrbitRadius", orbit.radius());
            tag.putDouble("Inclination", orbit.inclination());
            tag.putDouble("Node", orbit.node());
            tag.putDouble("Angle", orbit.phase());
            tag.putDouble("Sign", orbit.sign());
        }
        // Surface seats are centres of exterior air blocks, in stable lane order.
        long[] cells = new long[seats.size()];
        for (int i = 0; i < cells.length; i++) cells[i] = BlockPos.containing(seats.get(i).local()).asLong();
        tag.putLongArray("Cells", cells);
        byte[] approaches = new byte[cells.length];
        for (int i = 0; i < cells.length; i++) approaches[i] = (byte) seats.get(i).sector();
        tag.putByteArray("Approaches", approaches);
        tag.putIntArray("Crew", crew);
        return tag;
    }

    static StormBodyFlight load(CompoundTag tag, long epoch) {
        int phase = tag.getInt("Phase");
        if (!tag.contains("Epoch") || epoch != tag.getLong("Epoch") || phase != LIFT && phase != CARRY) return null;
        long[] cells = tag.getLongArray("Cells");
        int[] crew = tag.getIntArray("Crew");
        if (cells.length == 0 || cells.length > MAX_SEATS || cells.length != crew.length) return null;
        var shaft = new Vec3(tag.getDouble("X"), tag.getDouble("Y"), tag.getDouble("Z"));
        var mouth = new Vec3(shaft.x, tag.getDouble("Mouth"), shaft.z);
        double radius = tag.getDouble("Radius"), shaftRadius = tag.getDouble("ShaftRadius");
        if (!Double.isFinite(shaft.lengthSqr() + mouth.lengthSqr() + radius + shaftRadius)
                || radius <= 0 || shaftRadius <= 0 || shaftRadius > (tag.getBoolean("Chamber") ? 512 : 128)) return null;
        StormGeodeMotion.Orbit orbit = null;
        if (phase == CARRY && !tag.getBoolean("Chamber")) {
            orbit = new StormGeodeMotion.Orbit(tag.getDouble("OrbitRadius"), tag.getDouble("Inclination"),
                    tag.getDouble("Node"), tag.getDouble("Angle"), tag.getDouble("Sign"));
            if (!(orbit.radius() > 0) || Math.abs(orbit.sign()) != 1
                    || !Double.isFinite(orbit.offset(0).lengthSqr())) return null;
        }
        var seats = new ArrayList<StormCarryCrew.CarrySeat>(cells.length);
        byte[] approaches = tag.getByteArray("Approaches");
        if (approaches.length != cells.length) return null;
        for (int i = 0; i < cells.length; i++)
            seats.add(new StormCarryCrew.CarrySeat(Vec3.atCenterOf(BlockPos.of(cells[i])), approaches[i] & 7));
        return new StormBodyFlight(phase, tag.getLong("Started"), shaft, mouth, shaftRadius, radius, orbit, seats, crew);
    }

    // Only settled seats survive a restart. Live pursuits need fresh observer reports.
    BitSet reserve(int population, BitSet dead, StormMemberRegistry reserved, int owner) {
        var occupied = new BitSet();
        for (int i = 0; i < crew.length; i++) {
            int member = crew[i];
            if (member < 0 || member >= population || dead.get(member) || reserved.get(member)) crew[i] = -1;
            else {
                reserved.claim(owner, member);
                occupied.set(i);
            }
        }
        return occupied;
    }
}
