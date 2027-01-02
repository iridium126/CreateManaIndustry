package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import com.iridium126.createmanaindustry.content.allaystorm.StormFormationPackets.Frame;

/** Independent sphere timing. Physical sites and flight recovery share the geode registry. */
final class StormSphereAttack {
    static final int MOUNTAIN_COOLDOWN = 80;
    private static final int[][] SPHERE_SITES = {{0, 0}, {12, 0}, {-12, 0}, {0, 12}, {0, -12}};
    final StormAttackStats stats = new StormAttackStats();
    private int retry;
    BlastCommit carving;

    void tick(ServerLevel level, StormStructureController sites, AllayStormData storm, Vec3 center, List<ServerPlayer> due,
              StormMemberRegistry reserved, StormMemberReturns.Release release, IntSupplier ids, Consumer<Frame> send) {
        if (carving != null && carving.done()) {
            carving = null;
            if (sites.terrain != null) sites.terrain.clear();
            if (sites.navigation != null) sites.navigation.replan();
        }
        if (!sites.canBuild(storm)) {
            if (sites.unattendedQuarry()) {
                var identity = StormIdentity.of(level, storm);
                sites.advanceSpheres(storm, center, false, reserved, release, identity, send);
                sites.requestQuarry(storm, center, reserved, ids, identity, send);
            }
            return;
        }
        var identity = StormIdentity.of(level,storm);
        boolean fallback = sites.allowFallback();
        boolean busy = sites.advanceSpheres(storm,center,fallback,reserved,release,identity,send);
        if (fallback) for (var player : due)
            request(level,sites,storm,center,player,null,reserved,ids,identity,send);
        BlockPos obstacle = mountain(storm,sites.navigation,busy || carving != null);
        if (obstacle != null) request(level,sites,storm,center,null,obstacle,reserved,ids,identity,send);
        sites.requestQuarry(storm, center, reserved, ids, identity, send);
    }

    private void request(ServerLevel level, StormStructureController sites, AllayStormData storm, Vec3 center,
                         ServerPlayer player, BlockPos mountain, StormMemberRegistry reserved,
                         IntSupplier ids, StormIdentity identity, Consumer<Frame> send) {
        if (sites.freeSlots() <= 0) {
            stats.count(StormAttackStats.Reason.CAPACITY);
            return;
        }
        if (sites.inventory.available() < StormSphere.CELLS.size()) {
            stats.count(StormAttackStats.Reason.RESOURCE);
            return;
        }
        Vec3 feet = player != null ? player.position() : Vec3.atBottomCenterOf(mountain.above());
        int height = Mth.floor(center.y) + 32;
        if (height + 5 >= level.getMaxBuildHeight()) return;
        BlockPos base = BlockPos.containing(center.x, height, center.z);
        for (int[] offset : SPHERE_SITES) {
            BlockPos origin = base.offset(offset[0], 0, offset[1]);
            if (sites.occupiedAt(origin) || !StormSableBodies.space(level,origin)) continue;
            if (StormSableBodies.trajectory(level,Vec3.atCenterOf(origin),feet) == null) continue;
            sites.registerSphere(origin,storm,center,player,mountain,reserved,ids,identity,send);
            return;
        }
    }

    // Direct flight uses cmiSeatPursuit (20 blocks/s, 36 blocks/s²).
    static int duration(double distance, double radius) {
        double flight = (distance + 1.15 * radius + 5) / 20;
        double turnAndBrake = (Math.PI + 2) * 20 / 36;
        return (int) Math.ceil(20 * Math.max(6, flight + turnAndBrake + 1.75));
    }

    BlockPos mountain(AllayStormData storm, StormChase chase, boolean busy) {
        if (storm.hands.mountainCooldown > 0) storm.hands.mountainCooldown--;
        if (retry > 0) retry--;
        if (busy || retry > 0 || storm.hands.mountainCooldown > 0 || chase == null || chase.mountain() == null)
            return null;
        retry = 10;
        return chase.mountain();
    }

    void reset() { retry = 0; }
}
