package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
import java.util.function.BooleanSupplier;

/** An untracked Allay with the identity, hit box and attributes of a GPU member. */
public final class StormMemberProxy extends Allay {
    private final StormInteractionSamples.Member member;
    private final boolean combat;
    private final Vec3 sampledVelocity;

    StormMemberProxy(ServerLevel level, StormInteractionSamples.Member member, Sample sample, float health, boolean combat) {
        super(EntityType.ALLAY, level);
        this.member = member;
        this.combat = combat;
        sampledVelocity = sample.velocity().scale(1.0 / 20);
        setUUID(member.uuid());
        setPos(sample.position());
        setDeltaMovement(sampledVelocity);
        setHealth(health);
    }

    StormInteractionSamples.Member member() { return member; }

    public static StormMemberProxy resolve(ServerLevel level, UUID caster, UUID memberId) {
        return AllayStormManager.resolveInteractionMember(level, caster, memberId);
    }

    public boolean memberAlive() { return AllayStormManager.live((ServerLevel) level(), member); }

    public boolean teleportMember(UUID caster, Vec3 destination) {
        return AllayStormManager.moveInteractionMember(this, caster, destination, sampledVelocity.scale(20), true);
    }

    public boolean addMemberMotion(UUID caster, Vec3 delta) {
        var current = resolve((ServerLevel) level(), caster, getUUID());
        if (current == null) return false;
        return AllayStormManager.moveInteractionMember(current, caster, current.position(),
                current.sampledVelocity.add(delta).scale(20), false);
    }

    public boolean consume(BooleanSupplier replace) {
        return AllayStormManager.consumeInteractionMember(this, replace);
    }

    @Override public boolean hurt(DamageSource source, float amount) {
        if (!combat || !memberAlive()) return false;
        float before = getHealth();
        boolean hurt = super.hurt(source, amount);
        AllayStormManager.interactionDamage(this, before - getHealth(), source);
        return hurt;
    }

    @Override protected void dropAllDeathLoot(ServerLevel level, DamageSource source) {}
}
