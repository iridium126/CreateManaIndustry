package com.iridium126.createmanaindustry.compat.hexcasting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormData;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.mixin.hexcasting.AllayAiInvoker;
import com.mojang.authlib.GameProfile;

import at.petrak.hexcasting.api.HexAPI;
import at.petrak.hexcasting.api.casting.castables.SpellAction;
import at.petrak.hexcasting.api.casting.eval.ExecutionClientView;
import at.petrak.hexcasting.api.casting.eval.ResolvedPatternType;
import at.petrak.hexcasting.api.casting.eval.env.StaffCastEnv;
import at.petrak.hexcasting.api.casting.eval.vm.CastingImage;
import at.petrak.hexcasting.api.casting.eval.vm.CastingVM;
import at.petrak.hexcasting.api.casting.eval.vm.ImageComponentType;
import at.petrak.hexcasting.api.casting.iota.EntityIota;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.api.casting.iota.PatternIota;
import at.petrak.hexcasting.api.casting.iota.Vec3Iota;
import at.petrak.hexcasting.api.casting.math.HexPattern;
import at.petrak.hexcasting.api.casting.mishaps.Mishap;
import at.petrak.hexcasting.api.utils.TreeList;
import at.petrak.hexcasting.common.casting.PatternRegistryManifest;
import at.petrak.hexcasting.common.lib.hex.HexActions;
import at.petrak.hexcasting.server.ScrungledPatternsSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/**
 * Behaviour contract of {@link OpReturnMind}: brainsweep, then return the mind.
 * <p>
 * The count lives in a transient casting-image component, so one cast means one
 * evaluation batch. The threshold half therefore pushes two argument pairs and
 * executes the pattern twice in one VM call -- the second run is what reaches
 * the ritual, throws {@link MishapMediaOverflow} and ends the cast with
 * {@link ResolvedPatternType#ERRORED}.
 * <p>
 * The whole body runs behind a {@code Throwable} guard: the gametest runner only
 * catches {@link Exception}, so an {@link Error} (an unapplied invoker mixin, for
 * instance) would otherwise surface as an opaque 100-tick timeout.
 */
@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class ReturnMindGameTests {

    private static final String TEMPLATE = "storm_combat_test";

    @GameTest(template = TEMPLATE, batch = "hex_return_mind")
    public static void restoresMindThenStormsAtThreshold(GameTestHelper h) {
        ServerLevel level = h.getLevel();
        AllayStormData savedStorm = level.getData(CMIAttachments.STORM_DATA.get());
        boolean savedSummon = ServerConfig.stormSpellSummon;
        int savedThreshold = ServerConfig.stormSpellThreshold;

        FakePlayer caster = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "ReturnMindCaster"));
        caster.setPos(Vec3.atCenterOf(h.absolutePos(new BlockPos(3, 3, 3))));
        var env = new StaffCastEnv(caster, InteractionHand.MAIN_HAND) {
            @Override
            public boolean hasEditPermissionsAt(BlockPos pos) {
                return true;
            }

            @Override
            public long extractMediaEnvironment(long cost, boolean simulate) {
                return 0;
            }

            // The three great-spell tags gate the cast on enlightenment.
            @Override
            public boolean isEnlightened() {
                return true;
            }
        };

        Allay first = null;
        Allay second = null;
        try {
            try {
                level.setData(CMIAttachments.STORM_DATA.get(), new AllayStormData());
                BlockPos posFirst = h.absolutePos(new BlockPos(2, 3, 2));
                BlockPos posSecond = h.absolutePos(new BlockPos(5, 3, 5));
                first = spawn(level, posFirst);
                second = spawn(level, posSecond);

                brainsweep(h, env, first, posFirst);

                // Validation on its own: nothing here may mishap before a pattern is involved.
                try {
                    OpReturnMind.INSTANCE.execute(
                            List.of(new EntityIota(first), new Vec3Iota(Vec3.atCenterOf(posFirst))), env);
                } catch (Mishap mishap) {
                    h.fail("Return-the-mind validation mishapped: " + mishap.getClass().getSimpleName());
                }

                HexPattern pattern = worldPattern(level, h);
                Run plain = run(level, env, pattern, first, posFirst, null, null);
                h.assertTrue(plain.view().getResolutionType().getSuccess(),
                        "The plain cast mishapped: " + plain.view().getResolutionType());
                h.assertTrue(level.getBlockState(posFirst).is(Blocks.AMETHYST_BLOCK),
                        "The brainsweep product block did not return to amethyst");
                h.assertTrue(!HexAPI.instance().isBrainswept(first), "The brainswept tag survived the cast");
                h.assertTrue(!level.getData(CMIAttachments.STORM_DATA.get()).active,
                        "A single successful run summoned a storm");

                // Vanilla's AnimalPanic sits in the CORE activity and needs no memory
                // besides this one -- it only starts when the brain has behaviours again.
                first.getBrain().setMemory(MemoryModuleType.IS_PANICKING, true);
                first.getBrain().tick(level, first);
                h.assertTrue(!first.getBrain().getRunningBehaviors().isEmpty(),
                        "The allay brain activities were not rebuilt");

                ServerConfig.stormSpellThreshold = 2;
                brainsweep(h, env, first, posFirst);
                brainsweep(h, env, second, posSecond);
                Run threshold = run(level, env, pattern, first, posFirst, second, posSecond);
                h.assertTrue(threshold.view().getResolutionType() == ResolvedPatternType.ERRORED,
                        "Reaching the threshold did not throw the media overflow mishap");
                h.assertTrue(level.getData(CMIAttachments.STORM_DATA.get()).active,
                        "Reaching the threshold did not summon the storm");
                h.assertTrue(level.getBlockState(posFirst).is(Blocks.AMETHYST_BLOCK)
                                && level.getBlockState(posSecond).is(Blocks.AMETHYST_BLOCK),
                        "The threshold run skipped one of the restores");
            } catch (GameTestAssertException assertion) {
                throw assertion;
            } catch (Throwable throwable) {
                h.fail("Return-the-mind test threw " + throwable.getClass().getName()
                        + ": " + throwable.getMessage());
            }
            h.succeed();
        } finally {
            if (first != null) first.discard();
            if (second != null) second.discard();
            AllayStormManager.stopStorm(level);
            level.setData(CMIAttachments.STORM_DATA.get(), savedStorm);
            ServerConfig.stormSpellSummon = savedSummon;
            ServerConfig.stormSpellThreshold = savedThreshold;
            caster.discard();
        }
    }

    private static Allay spawn(ServerLevel level, BlockPos pos) {
        Allay allay = EntityType.ALLAY.create(level);
        allay.moveTo(Vec3.atCenterOf(pos).add(1.0, 0.0, 0.0));
        level.addFreshEntity(allay);
        return allay;
    }

    /** Runs the registered brainsweep so the fixture state is the real one. */
    private static void brainsweep(GameTestHelper h, StaffCastEnv env, Allay allay, BlockPos pos) {
        ServerLevel level = env.getWorld();
        level.setBlockAndUpdate(pos, Blocks.AMETHYST_BLOCK.defaultBlockState());
        SpellAction sweep = (SpellAction) HexActions.BRAINSWEEP.value().action();
        sweep.execute(List.of(new EntityIota(allay), new Vec3Iota(Vec3.atCenterOf(pos))), env)
                .getEffect().cast(env);
        h.assertTrue(level.getBlockState(pos).is(quenched()), "Brainsweep did not produce the quenched block");
        h.assertTrue(HexAPI.instance().isBrainswept(allay), "Brainsweep did not mark the allay");
    }

    private static Block quenched() {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.parse("hexcasting:quenched_allay"));
    }

    /**
     * Great spells are tagged per-world, so the prototype signature is not what
     * the world matches. The invoker probe guards the static mixin accessor: a
     * missing mixin would otherwise blow up inside the deferred cast.
     */
    private static HexPattern worldPattern(ServerLevel level, GameTestHelper h) {
        HexPattern pattern = PatternRegistryManifest.getCanonicalStrokesPerWorld(
                CMIHexActions.RETURN_MIND.getKey(), level.getServer().overworld());
        h.assertTrue(pattern != null, "The per-world pattern for return_mind is missing");
        h.assertTrue(ScrungledPatternsSave.open(level.getServer().overworld())
                .lookup(pattern == null ? CMIHexActions.RETURN_MIND.value().prototype().getSignature()
                        : pattern.getSignature()) != null, "The per-world map lost the return_mind entry");
        Allay probe = EntityType.ALLAY.create(level);
        h.assertTrue(probe != null, "Could not create an allay probe");
        try {
            AllayAiInvoker.cmi$makeBrain(probe.getBrain());
        } catch (Throwable throwable) {
            h.fail("AllayAi.makeBrain invoker is unavailable: " + throwable.getClass().getName());
        } finally {
            probe.discard();
        }
        return pattern == null ? CMIHexActions.RETURN_MIND.value().prototype() : pattern;
    }

    private record Run(ExecutionClientView view, CastingImage image) {}

    private static Run run(ServerLevel level, StaffCastEnv env, HexPattern pattern,
                           Allay first, BlockPos posFirst, Allay second, BlockPos posSecond) {
        List<Iota> stack = new ArrayList<>(4);
        stack.add(new EntityIota(first));
        stack.add(new Vec3Iota(Vec3.atCenterOf(posFirst)));
        List<Iota> iotas = new ArrayList<>(2);
        iotas.add(new PatternIota(pattern));
        if (second != null) {
            stack.add(new EntityIota(second));
            stack.add(new Vec3Iota(Vec3.atCenterOf(posSecond)));
            iotas.add(new PatternIota(pattern));
        }
        CastingImage image = new CastingImage(TreeList.from(stack), 0, TreeList.empty(), false, false, 0,
                Map.<ImageComponentType<?>, Object>of());
        CastingVM vm = new CastingVM(image, env);
        ExecutionClientView view = vm.queueExecuteAndWrapIotas(iotas, level);
        return new Run(view, vm.getImage());
    }
}
