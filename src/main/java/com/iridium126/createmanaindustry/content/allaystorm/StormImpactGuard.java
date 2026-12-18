package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.ArrayList;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/** Keep a deferred plot snapshot stable, including cells vetoed by Detonate. */
public final class StormImpactGuard {
    private static final ArrayList<StormImpactGuard> active = new ArrayList<>();
    private final ServerLevel level;
    private final Predicate<BlockPos> owns;
    BlockPos removing;

    StormImpactGuard(ServerLevel level, Predicate<BlockPos> owns) {
        this.level = level;
        this.owns = owns;
        if (owns != null) active.add(this);
    }

    void close() { active.remove(this); }

    public static boolean blocked(Level world, BlockPos pos) {
        if (active.isEmpty() || !(world instanceof ServerLevel server) || !server.getServer().isSameThread()) return false;
        for (var guard : active)
            if (guard.level == world && !pos.equals(guard.removing) && guard.owns.test(pos)) return true;
        return false;
    }
}
