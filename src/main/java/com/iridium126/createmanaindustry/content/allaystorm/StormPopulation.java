package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import static com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager.CENTER_INTERVAL_TICKS;

final class StormPopulation {
    private StormPopulation() {}

    /**
     * Growth clock: generates {@code ServerConfig.stormGrowthPerSecond} new
     * member indices per second (fractional accumulator over the level tick)
     * while the population is below {@code ServerConfig.stormMaxCount}. Runs
     * regardless of player activity — the storm is a persistent world boss
     * that keeps assembling while unobserved. The clock counts GENERATED
     * members (kills never slow it; dead indices never regenerate), so a
     * storm's total lifetime budget is exactly the config ceiling. New
     * indices reach clients through the 1 Hz center packet; clients spawn
     * them on the spawn ring and fly them to their storm positions. A rate
     * of 0 disables growth. The radius is not server state — every client
     * derives it from the synced population ({@link AllayStormData#vortexRadius}).
     */
    static void grow(ServerLevel level, StormRuntime rt, AllayStormData data) {
        double rate = data.growthPerSecond;
        int max = data.finalCount;
        if (rate <= 0.0 || data.count >= max)
            return;
        rt.growthAcc += rate / 20.0;
        int n = (int) rt.growthAcc;
        if (n <= 0)
            return;
        rt.growthAcc -= n;
        int from = data.count;
        data.count = Math.min(max, data.count + n);
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        if (from < com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules.OPEN_COUNT
                && data.count >= com.iridium126.createmanaindustry.content.allaystorm.rift.RiftRules.OPEN_COUNT) {
            CMIAdvancementTriggers.awardAll(level, CMIAdvancementTriggers.STORM_OTHER_SKY);
        }
        // New indices spawn on the growth ring client-side, not at their analytic
        // home; the return estimate has to start from where they actually are.
        long now = level.getGameTime();
        Vec3 center = new Vec3(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ);
        double radius = AllayStormData.vortexRadius(data.count);
        for (int member = from; member < data.count; member++)
            rt.returns.released(member, now, StormBirthRules.ring(member, radius, center), StormBirthRules.MARGIN);
    }

    /**
     * Integrates the fixed-altitude pursuit route. {@code data.anchor} follows as the containing
     * block so persistence, activation scanning and the hit reach check keep
     * working unchanged. Center snapshots fly every
     * {@link #CENTER_INTERVAL_TICKS}; clients lerp the last two one interval
     * behind, so a 1 Hz stream renders as continuous motion and every client
     * derives the same center from the same packets.
     */
    static void chase(ServerLevel level, StormRuntime rt, AllayStormData data) {
        if (Double.isNaN(rt.chaseX)) {
            rt.chaseX = data.anchor.getX() + 0.5;
            rt.chaseZ = data.anchor.getZ() + 0.5;
        }
        long now = level.getGameTime();
        rt.terrain.begin(now);
        Vec3 center = new Vec3(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ);
        Vec3 next = rt.navigation.step(level, rt.terrain, center, AllayStormData.vortexRadius(data.count), now);
        rt.chaseVX = (next.x - center.x) * 20;
        rt.chaseVZ = (next.z - center.z) * 20;
        rt.chaseX = next.x;
        rt.chaseZ = next.z;
        // the anchor follows as the CONTAINING BLOCK of the chased center, at
        // the CONFIGURED altitude — synced every tick, not only while moving,
        // so a mid-flight config change to stormChaseY self-heals the anchor
        // Y (the hit/contact reach checks reconstruct against this anchor; a
        // stale Y would reject every report until the storm happened to move)
        BlockPos containing = BlockPos.containing(rt.chaseX, ServerConfig.stormChaseY, rt.chaseZ);
        if (!containing.equals(data.anchor)) {
            data.anchor = containing;
            level.setData(CMIAttachments.STORM_DATA.get(), data);
        }
        if (++rt.centerTimer >= CENTER_INTERVAL_TICKS || rt.publishedCenter == null || !rt.publishedCenter.identity().equals(StormIdentity.of(level, data))) {
            rt.centerTimer = 0;
            StormReplication.sendCenter(level, rt, null);
        }
    }
    /** Vanilla Allay regen: heal(1.0) per 10 ticks = 2 HP/s, only damaged members. */
    static void regen(ServerLevel level, StormRuntime rt, AllayStormData data) {
        if (data.hp.isEmpty())
            return;
        boolean changed = false;
        var state = rt.spellMembers;
        var it = data.hp.int2FloatEntrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            float hp = e.getFloatValue() + 0.1f;
            if (data.dead.get(e.getIntKey())) {
                it.remove();
                changed = true;
                continue;
            }
            var carrier = state.get(e.getIntKey());
            float maxHealth = carrier == null ? AllayStormData.MAX_HP : carrier.getMaxHealth();
            if (hp >= maxHealth && maxHealth == AllayStormData.MAX_HP) {
                it.remove();
                changed = true;
            } else if (e.getFloatValue() != hp) {
                e.setValue(Math.min(hp, maxHealth));
                changed = true;
            }
        }
        if (changed)
            level.setData(CMIAttachments.STORM_DATA.get(), data);
    }
}
