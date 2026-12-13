package com.iridium126.createmanaindustry.compat.hexcasting;

import at.petrak.hexcasting.api.casting.ParticleSpray;
import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.api.casting.mishaps.Mishap;
import at.petrak.hexcasting.api.pigment.FrozenPigment;
import at.petrak.hexcasting.api.utils.TreeList;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.phys.Vec3;

/**
 * Raised by {@link OpReturnMind} the moment its cast count reaches
 * {@code ServerConfig.stormSpellThreshold}: the returned minds gather into an
 * Allay Storm.
 * <p>
 * The spell has already paid its media and restored the allay by the time this
 * mishap is thrown, so {@link #execute} leaves the stack untouched -- same
 * convention as {@code MishapBadBrainsweep} and {@code MishapNotEnoughMedia}.
 * <p>
 * Hexcasting always sprays every mishap twice (the accent color, then a fixed
 * red). Both of those sprays are neutralised here by returning a zero-count
 * {@link ParticleSpray}, and the real cyan burst is produced from
 * {@link #execute} instead.
 */
@SuppressWarnings("serial") // Preserve the existing implicit serialization ID.
public class MishapMediaOverflow extends Mishap {

    /** Particles per burst; the mist has to read as an oncoming storm. */
    private static final int PARTICLE_COUNT = 80;

    @Override
    public FrozenPigment accentColor(CastingEnvironment env, Context errorCtx) {
        return dyeColor(DyeColor.CYAN);
    }

    /** Count 0 so the framework's accent + red pair emits nothing. */
    @Override
    public ParticleSpray particleSpray(CastingEnvironment env) {
        return new ParticleSpray(env.mishapSprayPos(), Vec3.ZERO, 0.0, 0.0, 0);
    }

    @Override
    public TreeList<Iota> execute(CastingEnvironment env, Context errorCtx, TreeList<Iota> stack) {
        env.produceParticles(
                new ParticleSpray(env.mishapSprayPos().add(0.0, 0.2, 0.0), new Vec3(0.0, 2.0, 0.0),
                        0.2, Math.PI / 4, PARTICLE_COUNT),
                dyeColor(DyeColor.CYAN));
        return stack;
    }

    @Override
    protected Component errorMessage(CastingEnvironment env, Context errorCtx) {
        return Component.translatable("createmanaindustry.hex.mishap.media_overflow");
    }
}
