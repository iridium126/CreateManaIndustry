package com.iridium126.createmanaindustry.content.allaystorm;

import static com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.*;

import java.util.*;
import java.util.function.Consumer;
import net.minecraft.world.phys.Vec3;

/** Visible shafts survive crew changes and support late observer snapshots. */
final class StormShaftRegistry {
    // Keep completed sites for re-entry while this storm is alive. Only changes
    // to the visible set cross the network, including the pre-crew drilling phase.
    record Well(int id, Vec3 bottom, Vec3 mouth, float radius, StormProjectedShaft grid) {
        Well(int id, Vec3 bottom, Vec3 mouth, float radius) { this(id,bottom,mouth,radius,null); }
        boolean visible(Vec3 center, double range, boolean drilling) {
            double dx = mouth.x - center.x, dz = mouth.z - center.z, reach = range + radius;
            return drilling || dx*dx + dz*dz <= reach*reach;
        }

        Frame message(StormIdentity identity, boolean open) {
            return message(identity, open, true);
        }

        Frame message(StormIdentity identity, boolean open, boolean snapshot) {
            if (grid != null) return new Frame(identity, id, open ? SHAFT_OPEN : SHAFT_CLOSE, null,
                    bottom, grid.center(grid.mouth), bottom, 0, radius, 0, 1, false, false, 0, 1, List.of(),
                    0, false, Formation.PROJECTED, open ? grid.patch(snapshot) : null);
            return new Frame(identity, id, open ? SHAFT_OPEN : SHAFT_CLOSE, null, bottom, mouth,
                    bottom, 0, radius, 0, 1, false, List.of());
        }
    }
    private StormIdentity wellIdentity;
    private final Map<Integer, Well> wells = new LinkedHashMap<>();
    private final Set<Integer> visibleWells = new LinkedHashSet<>();
    private final Set<Integer> drilling = new HashSet<>();
    private final Set<Integer> retiring = new HashSet<>();

    void cancel(int id) {
        if (wells.containsKey(id)) retiring.add(id);
    }

    void begin(StormIdentity identity, boolean active) {
        if (!identity.equals(wellIdentity) || !active) clear();
        wellIdentity = identity;
        drilling.clear();
    }

    void track(int id, Vec3 bottom, Vec3 mouth, float radius, boolean drillingNow) {
        if (!wells.containsKey(id)) wells.put(id, new Well(id, bottom, mouth, radius));
        if (drillingNow) drilling.add(id);
    }

    private long tick;
    void track(int id, StormProjectedShaft grid, int mouth) {
        if (grid == null) return;
        if (mouth > grid.mouth) { grid.mouth = mouth; visibleWells.remove(id); }
        wells.computeIfAbsent(id, key -> new Well(id, grid.center(grid.bottom), grid.center(grid.mouth), grid.radius(), grid));
        drilling.add(id);
    }

    void clear() {
        retiring.clear();
        wells.clear();
        visibleWells.clear();
        drilling.clear();
        wellIdentity = null;
    }

    void snapshot(StormIdentity identity, Consumer<Frame> send) {
        for (int id : visibleWells) send.accept(wells.get(id).message(identity, true));
    }

    void publish(StormIdentity identity, Vec3 center, int population, Consumer<Frame> send) {
        for (int id : retiring) {
            var old = wells.remove(id);
            if (visibleWells.remove(id)) send.accept(old.message(identity, false));
        }
        retiring.clear();
        tick++;
        double range = AllayStormData.vortexRadius(population);
        for (Well well : wells.values()) {
            boolean visible = well.visible(center, range, drilling.contains(well.id));
            if (visible ? visibleWells.add(well.id) : visibleWells.remove(well.id)) {
                send.accept(well.message(identity, visible));
                if (well.grid != null) well.grid.published();
            } else if (visible && well.grid != null && well.grid.pending(tick)) {
                send.accept(well.message(identity, true, false));
                well.grid.published();
            }
        }
    }
}
