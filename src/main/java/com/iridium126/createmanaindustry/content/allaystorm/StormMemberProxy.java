package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Sample;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets.Traits;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** An untracked Allay with the identity, hit box and attributes of a GPU member. */
public final class StormMemberProxy extends Allay {
    private final StormInteractionSamples.Member member;
    private boolean combat;
    private Vec3 sampledVelocity;
    private UUID sampleSource;
    private UUID stateSource;
    private DamageSource spellDamage;
    private Vec3 spellImpulse = Vec3.ZERO;
    private boolean mutating;
    private float lastScale = 1;

    StormMemberProxy(ServerLevel level, StormInteractionSamples.Member member, Sample sample, float health, boolean combat) {
        super(EntityType.ALLAY, level);
        this.member = member;
        setUUID(member.uuid());
        updateSample(sample, health, combat);
    }

    void updateSample(Sample sample, float health, boolean combat) {
        this.combat = combat;
        sampledVelocity = sample.velocity().scale(1.0 / 20);
        setPos(sample.position());
        refreshMemberDimensions();
        setDeltaMovement(sampledVelocity);
        if (sampledVelocity.lengthSqr() > 1E-8) {
            setYRot((float) Math.toDegrees(Math.atan2(-sampledVelocity.x, sampledVelocity.z)));
            setYHeadRot(getYRot());
            setXRot((float) Math.toDegrees(-Math.atan2(sampledVelocity.y, sampledVelocity.horizontalDistance())));
        }
        setHealth(health);
    }

    public void refreshMemberDimensions() {
        float scale = getScale();
        if (scale == lastScale) return;
        lastScale = scale;
        refreshDimensions();
    }

    StormInteractionSamples.Member member() { return member; }

    public static StormMemberProxy resolve(ServerLevel level, UUID caster, UUID memberId) {
        return AllayStormManager.resolveInteractionMember(level, caster, memberId);
    }

    public static StormMemberProxy resolveSpell(ServerLevel level, UUID caster, UUID memberId) {
        return AllayStormManager.resolveSpellMember(level, caster, memberId);
    }

    public static StormMemberProxy follow(ServerLevel level, UUID caster, UUID memberId) {
        return AllayStormManager.resolveInteractionMember(level, caster, memberId, StormInteractionSamples.TRACKED);
    }

    public static boolean memberAlive(ServerLevel level, UUID memberId) {
        return AllayStormManager.interactionMember(level, memberId) != null;
    }

    public boolean memberAlive() { return AllayStormManager.live((ServerLevel) level(), member); }

    UUID stateSource() { return stateSource; }

    public void rememberSource(UUID source) { sampleSource = source; }

    public void retainState() {
        stateSource = sampleSource;
        AllayStormManager.commitSpellState(this, null);
    }

    public <T> T changeMember(UUID source, Supplier<T> action) {
        if (mutating) return action.get();
        mutating = true;
        spellDamage = null;
        spellImpulse = Vec3.ZERO;
        rememberSource(source);
        stateSource = source;
        try {
            return action.get();
        } finally {
            mutating = false;
            AllayStormManager.commitSpellState(this, spellDamage);
            if (memberAlive() && spellImpulse.lengthSqr() > 1E-8) addMemberMotion(source, spellImpulse);
        }
    }

    void tickMemberEffects(boolean freshPose) {
        changeMember(stateSource, () -> {
            tickCount++;
            if (com.iridium126.createmanaindustry.CreateManaIndustry.TRICKSTER_ACTIVE)
                com.iridium126.createmanaindustry.compat.trickster.StormTrickster.tick(this, freshPose);
            if (memberAlive()) {
                if (freshPose) super.baseTick();
                else {
                    if (invulnerableTime > 0) invulnerableTime--;
                    tickEffects();
                }
            }
            return null;
        });
    }

    boolean hasSpellState() {
        if (!getActiveEffects().isEmpty() || invulnerableTime > 0 || getAbsorptionAmount() > 0
                || getRemainingFireTicks() > 0 || getAirSupply() < getMaxAirSupply() || !getInventory().isEmpty())
            return true;
        for (var equipment : getAllSlots()) if (!equipment.isEmpty()) return true;
        return com.iridium126.createmanaindustry.CreateManaIndustry.TRICKSTER_ACTIVE
                && com.iridium126.createmanaindustry.compat.trickster.StormTrickster.hasState(this);
    }

    CompoundTag spellState() { return saveWithoutId(new CompoundTag()); }

    Traits traits() {
        float weight = com.iridium126.createmanaindustry.CreateManaIndustry.TRICKSTER_ACTIVE
                ? com.iridium126.createmanaindustry.compat.trickster.StormTrickster.weight(this) : 1;
        double base = getAttributeBaseValue(Attributes.MOVEMENT_SPEED);
        float speed = base > 0 ? (float) Math.clamp(getAttributeValue(Attributes.MOVEMENT_SPEED) / base, 0, 4) : 1;
        var levitation = getEffect(MobEffects.LEVITATION);
        float lift = levitation == null ? 0 : Math.min(32, levitation.getAmplifier() + 1);
        if (hasEffect(MobEffects.SLOW_FALLING)) lift = Math.max(lift, .125f);
        int flags = (hasEffect(MobEffects.INVISIBILITY) ? Traits.INVISIBLE : 0)
                | (hasEffect(MobEffects.GLOWING) ? Traits.GLOWING : 0);
        return new Traits(Math.clamp(getScale(), .0625f, 8), Math.clamp(weight, 0, 1), speed, lift, flags);
    }

    public CompoundTag capturedState() { return spellState(); }

    public boolean removeMember(boolean paused) {
        return AllayStormManager.removeInteractionMember(this, paused);
    }

    public static boolean restore(ServerLevel level, UUID id, Vec3 position, CompoundTag state) {
        return AllayStormManager.restoreInteractionMember(level, id, position, state);
    }

    public static boolean isPaused(ServerLevel level, UUID id) {
        return AllayStormManager.pausedInteractionMember(level, id);
    }

    public static void finishStorageTransfer(ServerLevel level, UUID id) {
        AllayStormManager.finishStorageTransfer(level, id);
    }

    public boolean materialize(ServerLevel destination, Vec3 position) {
        return AllayStormManager.transferInteractionMember(this, destination, position);
    }

    @Override
    public void teleportTo(double x, double y, double z) {
        teleportMember(sampleSource, new Vec3(x, y, z));
    }

    @Override
    public boolean teleportTo(ServerLevel destination, double x, double y, double z,
            Set<RelativeMovement> relative, float yaw, float pitch) {
        var position = new Vec3(x, y, z);
        return destination == level() ? teleportMember(sampleSource, position) : materialize(destination, position);
    }

    public static Allay actualAllay(ServerLevel level, UUID identity, Vec3 position, CompoundTag state) {
        var allay = new Allay(EntityType.ALLAY, level);
        allay.load(state.copy());
        allay.setUUID(identity);
        allay.setPos(position);
        return allay;
    }

    public boolean teleportMember(UUID caster, Vec3 destination) {
        return AllayStormManager.moveInteractionMember(this, caster, destination, sampledVelocity.scale(20), true);
    }

    public boolean addMemberMotion(UUID caster, Vec3 delta) {
        var current = resolve((ServerLevel) level(), caster, getUUID());
        if (current == null) return false;
        return AllayStormManager.moveInteractionMember(current, caster, current.position(),
                current.sampledVelocity.add(delta).scale(20), false);
    }

    public boolean addSpellMotion(UUID caster, Vec3 delta) {
        return AllayStormManager.pushSpellMember(this, caster, delta);
    }

    public void acceptSpellImpulse(Vec3 velocity) {
        addMemberMotion(sampleSource, velocity.subtract(getDeltaMovement()));
    }

    @Override public void thunderHit(ServerLevel level, LightningBolt bolt) {
        changeMember(StormInteractions.spellSource(bolt), () -> {
            super.thunderHit(level, bolt);
            return null;
        });
    }

    public boolean consume(BooleanSupplier replace) {
        return AllayStormManager.consumeInteractionMember(this, replace);
    }

    @Override public boolean hurt(DamageSource source, float amount) {
        if ((!combat && !mutating) || !memberAlive()) return false;
        float before = getHealth();
        Vec3 beforeVelocity = getDeltaMovement();
        boolean hurt = super.hurt(source, amount);
        Vec3 impulse = getDeltaMovement().subtract(beforeVelocity);
        if (mutating) {
            spellDamage = source;
            if (hurt) spellImpulse = spellImpulse.add(impulse);
        } else {
            AllayStormManager.interactionDamage(this, before - getHealth(), source);
            if (hurt && memberAlive() && impulse.lengthSqr() > 1E-8) addMemberMotion(sampleSource, impulse);
        }
        return hurt;
    }

    float hurtFromMelee(DamageSource source, float amount) {
        float before = getHealth();
        return super.hurt(source, amount) ? Math.max(0, before - getHealth()) : 0;
    }

    void finishDeathReactions() {
        if (!getActiveEffects().isEmpty()) remove(RemovalReason.KILLED);
    }

    @Override protected void dropAllDeathLoot(ServerLevel level, DamageSource source) {
        if (!getInventory().isEmpty() || !getMainHandItem().isEmpty() || !getOffhandItem().isEmpty())
            super.dropAllDeathLoot(level, source);
    }
}
