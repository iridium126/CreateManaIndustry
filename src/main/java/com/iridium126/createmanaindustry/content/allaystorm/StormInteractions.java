package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.LargeFireball;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class StormInteractions {
    private static final ThreadLocal<Impact> IMPACT = new ThreadLocal<>();
    private static final String SPELL = "CMIStormSpell";
    private static final String SPELL_PLAYER = "CMIStormSpellPlayer";

    private StormInteractions() {}

    /** Launch ownership survives projectile deflection. */
    public interface ProjectileAccess {
        UUID cmi$launchPlayer();
        void cmi$spellPlayer(UUID player);
        void cmi$restorePiercingId(StormMemberProxy proxy);
        void cmi$rememberPiercingId(StormMemberProxy proxy);
    }

    public interface FireballPower {
        int cmi$explosionPower();
    }

    private record Impact(Projectile projectile, StormMemberProxy direct, UUID player) {}

    public static UUID player(Entity entity) {
        return entity instanceof ServerPlayer ? entity.getUUID() : null;
    }

    public static void markSpellEntity(Entity entity, UUID player) {
        var tag = entity.getPersistentData();
        tag.putBoolean(SPELL, true);
        if (player != null) {
            if (entity instanceof ProjectileAccess projectile) projectile.cmi$spellPlayer(player);
            else tag.putUUID(SPELL_PLAYER, player);
        }
        if (entity.level() instanceof ServerLevel level && !(entity instanceof Projectile))
            AllayStormManager.interactionDemand(level, player, entity.getBoundingBox().inflate(8), StormInteractionSamples.PROJECTILE);
    }

    public static boolean isSpellEntity(Entity entity) {
        return entity != null && entity.getPersistentData().getBoolean(SPELL);
    }

    public static UUID spellSource(Entity entity) {
        if (entity instanceof Projectile projectile) return playerFor(projectile);
        if (entity.getPersistentData().hasUUID(SPELL_PLAYER)) return entity.getPersistentData().getUUID(SPELL_PLAYER);
        return null;
    }

    public static <T> T duringImpact(Projectile projectile, StormMemberProxy direct, Supplier<T> hit) {
        if (direct != null && projectile instanceof AbstractArrow arrow && arrow.getPierceLevel() > 0)
            ((ProjectileAccess) projectile).cmi$rememberPiercingId(direct);
        var previous = IMPACT.get();
        IMPACT.set(new Impact(projectile, direct, playerFor(projectile)));
        try {
            return hit.get();
        } finally {
            if (previous == null) IMPACT.remove();
            else IMPACT.set(previous);
        }
    }

    private static UUID playerFor(Projectile projectile) {
        return ((ProjectileAccess) projectile).cmi$launchPlayer();
    }

    public static List<Entity> sweep(List<Entity> vanilla, Entity projectile, AABB broadPhase,
            Vec3 start, Vec3 end, Predicate<? super Entity> filter) {
        if (projectile == null || !(projectile.level() instanceof ServerLevel level)) return vanilla;
        if (!(projectile instanceof Projectile shot))
            return isSpellEntity(projectile) ? append(vanilla, level, spellSource(projectile), broadPhase, filter, true, null) : vanilla;
        UUID source = playerFor(shot);
        var delta = shot.getDeltaMovement();
        double radius = switch (shot) {
            case FireworkRocketEntity ignored -> 5.5;
            case LargeFireball fireball -> Math.max(2.5, ((FireballPower) fireball).cmi$explosionPower() * 2.0 + 1.5);
            case ThrownPotion ignored -> 4.5;
            default -> 1.0;
        };
        var future = new AABB(start, start.add(delta.scale(3))).inflate(radius);
        AllayStormManager.interactionDemand(level, source, future, StormInteractionSamples.PROJECTILE);
        Predicate<? super Entity> candidates = filter;
        if (shot instanceof AbstractArrow arrow && arrow.getPierceLevel() > 0) {
            var access = (ProjectileAccess) shot;
            candidates = candidate -> {
                access.cmi$restorePiercingId((StormMemberProxy) candidate);
                return filter.test(candidate);
            };
        }
        return append(vanilla, level, source, broadPhase, candidates, true, null);
    }

    public static EntityHitResult withExactContact(EntityHitResult hit, Vec3 start, Vec3 end, float inflation) {
        if (hit == null || !(hit.getEntity() instanceof StormMemberProxy proxy)) return hit;
        return proxy.getBoundingBox().inflate(inflation).clip(start, end)
                .map(point -> new EntityHitResult(proxy, point)).orElse(hit);
    }

    public static <T extends LivingEntity> List<T> livingArea(List<T> vanilla, Entity entity, Class<T> type, AABB area) {
        if (!(entity instanceof Projectile projectile) || !(projectile.level() instanceof ServerLevel level)) return vanilla;
        var impact = IMPACT.get();
        UUID source = impact != null && impact.projectile == projectile ? impact.player : playerFor(projectile);
        var direct = impact != null && impact.projectile == projectile ? impact.direct : null;
        return append(vanilla, level, source, area, ignored -> true, true, direct, type);
    }

    public static List<Entity> explosion(List<Entity> vanilla, Entity entity, Entity cause, AABB area, ServerLevel level) {
        var impact = IMPACT.get();
        Projectile projectile = entity instanceof Projectile p ? p : cause instanceof Projectile p ? p : null;
        if (projectile == null && impact != null) projectile = impact.projectile;
        if (projectile == null) {
            var spell = isSpellEntity(entity) ? entity : isSpellEntity(cause) ? cause : null;
            return spell == null ? vanilla : append(vanilla, level, spellSource(spell), area, ignored -> true, true, null);
        }
        if (projectile.level() != level) return vanilla;
        UUID source = impact != null && impact.projectile == projectile ? impact.player : playerFor(projectile);
        var direct = impact != null && impact.projectile == projectile ? impact.direct : null;
        return append(vanilla, level, source, area, ignored -> true, true, direct);
    }

    public static List<Entity> select(List<Entity> vanilla, ServerLevel level, Entity caster, AABB area,
            Predicate<? super Entity> filter) {
        return append(vanilla, level, player(caster), area, filter, false, null);
    }

    public static <T extends Entity> List<T> spellArea(List<T> vanilla, ServerLevel level, Entity spell, AABB bounds,
            Predicate<? super T> filter, Class<T> type) {
        return isSpellEntity(spell) ? append(vanilla, level, spellSource(spell), bounds, filter, true, null, type) : vanilla;
    }

    private static List<Entity> append(List<Entity> vanilla, ServerLevel level, UUID source, AABB area,
            Predicate<? super Entity> filter, boolean combat, StormMemberProxy direct) {
        return append(vanilla, level, source, area, filter, combat, direct, Entity.class);
    }

    private static <T extends Entity> List<T> append(List<T> vanilla, ServerLevel level, UUID source, AABB area,
            Predicate<? super T> filter, boolean combat, StormMemberProxy direct, Class<T> type) {
        var bounds = area.inflate(AllayStormManager.hasModifiedMembers(level) ? 4.8 : .6);
        var samples = AllayStormManager.interactionQuery(level, source, bounds, StormInteractionSamples.EXACT);
        List<T> combined = null;
        for (Sample sample : samples) {
            if (direct != null && sample.member() == direct.member().index()) continue;
            if (!area.intersects(EntityType.ALLAY.getDimensions().scale(AllayStormManager.interactionScale(level, sample.member()))
                    .makeBoundingBox(sample.position()))) continue;
            var proxy = AllayStormManager.interactionProxy(level, sample, combat);
            if (proxy == null || !type.isInstance(proxy)) continue;
            T candidate = type.cast(proxy);
            proxy.rememberSource(source);
            if (filter.test(candidate)) {
                if (combined == null) combined = new ArrayList<>(vanilla);
                combined.add(candidate);
            }
        }
        if (direct != null && direct.memberAlive() && type.isInstance(direct)
                && area.intersects(direct.getBoundingBox()) && filter.test(type.cast(direct))) {
            if (combined == null) combined = new ArrayList<>(vanilla);
            combined.add(type.cast(direct));
        }
        return combined == null ? vanilla : combined;
    }
}
