package com.iridium126.createmanaindustry.compat.hexcasting;

import java.util.List;

import com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket;
import com.iridium126.createmanaindustry.content.allaystorm.AllayStormManager;
import com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.mixin.hexcasting.AllayAiInvoker;

import at.petrak.hexcasting.api.HexAPI;
import at.petrak.hexcasting.api.casting.ParticleSpray;
import at.petrak.hexcasting.api.casting.RenderedSpell;
import at.petrak.hexcasting.api.casting.castables.SpellAction;
import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.eval.OperationResult;
import at.petrak.hexcasting.api.casting.eval.vm.CastingImage;
import at.petrak.hexcasting.api.casting.eval.vm.SpellContinuation;
import at.petrak.hexcasting.api.casting.iota.EntityIota;
import at.petrak.hexcasting.api.casting.iota.Iota;
import at.petrak.hexcasting.api.casting.iota.Vec3Iota;
import at.petrak.hexcasting.api.casting.mishaps.MishapBadBrainsweep;
import at.petrak.hexcasting.api.casting.mishaps.MishapBadLocation;
import at.petrak.hexcasting.api.casting.mishaps.MishapEntityNotFound;
import at.petrak.hexcasting.api.casting.mishaps.MishapInvalidIota;
import at.petrak.hexcasting.api.casting.mishaps.MishapNotEnoughArgs;
import at.petrak.hexcasting.api.casting.mishaps.MishapNotEnoughMedia;
import at.petrak.hexcasting.api.utils.TreeList;
import at.petrak.hexcasting.common.recipe.BrainsweepRecipe;
import at.petrak.hexcasting.common.recipe.HexRecipeStuffRegistry;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Hexcasting great spell "Returning the Mind" -- the exact inverse of
 * {@code OpBrainsweep}, restricted to allays.
 * <p>
 * Brainsweep turns an allay plus a recipe input block (amethyst for the vanilla
 * recipe) into the recipe result block while flaying the allay's mind. This
 * spell reverses that: the vector must point at a brainsweep product block whose
 * recipe accepts an allay, the allay must currently be brainswept, and on success
 * the block returns to the recipe input state while the allay's
 * {@code hexcasting:brainswept} tag is cleared and its brain activities are
 * rebuilt. The media cost is the recipe's own cost, so it always matches what
 * brainsweep would have charged for that allay.
 * <p>
 * Every successful run is counted in a transient casting-image component, i.e.
 * within one evaluation batch (one staff pattern, one trinket program, one
 * slate). Once the count reaches {@code stormSpellThreshold} the spell attempts
 * the Allay Storm summoning ritual before settling; if the ritual commits, the
 * cast pays, restores, throws {@link MishapMediaOverflow} and stops there. An
 * already-active storm leaves that attempt as a plain restore.
 */
public final class OpReturnMind implements SpellAction {

    public static final OpReturnMind INSTANCE = new OpReturnMind();

    private static final int ARGC = 2;

    private OpReturnMind() {}

    @Override
    public int getArgc() {
        return ARGC;
    }

    /** Mirrors brainsweep: the spell plays its own restoration sounds instead. */
    @Override
    public boolean hasCastingSound(CastingEnvironment env) {
        return false;
    }

    /**
     * Counts this run into the casting image, and at the configured threshold
     * tries the storm ritual. The ritual path has to settle inline: the mishap
     * has to be thrown after the world changed, and a throw from the deferred
     * {@link RenderedSpell#cast} would only become a {@code MishapInternalException}.
     */
    @Override
    public OperationResult operate(CastingEnvironment env, CastingImage image, SpellContinuation continuation) {
        int count = count(image) + 1;
        ReturnMindCastTracker.recordAttempt(env, count);
        if (ServerConfig.stormSpellSummon && count >= ServerConfig.stormSpellThreshold) {
            summonStorm(env, image, count);
        }
        OperationResult result = SpellAction.super.operate(env, image, continuation);
        return new OperationResult(
                result.getNewImage().withComponent(CMIHexImageComponents.RETURN_MIND_COUNT.get(), count),
                result.getSideEffects(), result.getNewContinuation(), result.getSound());
    }

    @Override
    public Result execute(List<? extends Iota> args, CastingEnvironment env) {
        return createResult(args, env, 1);
    }

    @Override
    public Result executeWithImage(List<? extends Iota> args, CastingEnvironment env, CastingImage image) {
        // Route through execute() so StormHexSpellScopeMixin's scope wrapper still
        // surrounds argument resolution and validation for normal VM casts.
        Result result = execute(args, env);
        if (result.getEffect() instanceof RestoreSpell spell) {
            return new Result(new RestoreSpell(spell.target(), count(image) + 1),
                    result.getCost(), result.getParticles(), result.getOpCount());
        }
        return result;
    }

    private Result createResult(List<? extends Iota> args, CastingEnvironment env, int batchCount) {
        Target target = resolve(args, env);
        return new Result(new RestoreSpell(target, batchCount), target.cost(),
                List.of(ParticleSpray.cloud(target.allay().position(), 1.0, 20),
                        ParticleSpray.burst(Vec3.atCenterOf(target.pos()), 0.3, 100)),
                1L);
    }

    /**
     * Inline settle used from the threshold onward: validate, prove the media is
     * there, commit the ritual, then pay, restore and throw. Falling through
     * (no ritual) leaves the normal deferred path to run, which keeps this run
     * identical to the ones below the threshold.
     */
    private static void summonStorm(CastingEnvironment env, CastingImage image, int count) {
        Target target = resolve(args(image), env);
        if (env.extractMedia(target.cost(), true) > 0) {
            throw new MishapNotEnoughMedia(target.cost());
        }
        Vec3 origin = target.vec();
        if (!AllayStormManager.summonRitual(env.getWorld(), BlockPos.containing(origin), origin)) {
            return;
        }
        if (env.getCastingEntity() instanceof ServerPlayer player) {
            CMIAdvancementTriggers.markReturnMindSummoned(player);
        }
        env.extractMedia(target.cost(), false);
        boolean restored = restore(env, target);
        if (restored && env.getCastingEntity() instanceof ServerPlayer player) {
            recordSuccess(env, player, count);
        }
        throw new MishapMediaOverflow();
    }

    private static void recordSuccess(CastingEnvironment env, ServerPlayer player, int batchCount) {
        ReturnMindCastTracker.recordSuccess(env, player, batchCount);
        CMIAdvancementTriggers.recordReturnMindSuccess(player, batchCount);
    }

    private static List<Iota> args(CastingImage image) {
        TreeList<Iota> stack = image.getStack();
        if (ARGC > stack.size()) {
            throw new MishapNotEnoughArgs(ARGC, stack.size());
        }
        return stack.takeRight(ARGC);
    }

    private static int count(CastingImage image) {
        Integer counted = image.getComponent(CMIHexImageComponents.RETURN_MIND_COUNT.get());
        return counted == null ? 0 : counted;
    }

    private static Target resolve(List<? extends Iota> args, CastingEnvironment env) {
        ServerLevel level = env.getWorld();
        Allay allay = allay(args.get(0), level);

        Iota vectorArg = args.get(1);
        if (!(vectorArg instanceof Vec3Iota vecIota)) {
            throw MishapInvalidIota.ofType(vectorArg, 0, "vector");
        }
        Vec3 vec = vecIota.getVec3();
        BlockPos pos = BlockPos.containing(vec);

        env.assertVecInRange(vec);
        env.assertEntityInRange(allay);
        if (!env.canEditBlockAt(pos)) {
            throw new MishapBadLocation(vec, "forbidden");
        }
        if (!HexAPI.instance().isBrainswept(allay)) {
            throw new MishapBadBrainsweep(allay, pos);
        }

        BrainsweepRecipe recipe = recipeFor(level, pos, allay);
        if (recipe == null) {
            throw new MishapBadBrainsweep(allay, pos);
        }
        return new Target(allay, pos, vec, recipe, recipe.mediaCost());
    }

    private static Allay allay(Iota arg, ServerLevel level) {
        if (arg instanceof EntityIota entityIota) {
            Entity entity = entityIota.getEntity(level);
            if (entity == null) {
                throw MishapEntityNotFound.of(entityIota);
            }
            if (entity instanceof Allay allay) {
                return allay;
            }
        }
        throw MishapInvalidIota.ofType(arg, 1, "entity.allay");
    }

    /** The brainsweep recipe that produced the block at {@code pos} from this very allay. */
    private static BrainsweepRecipe recipeFor(ServerLevel level, BlockPos pos, Allay allay) {
        BlockState state = level.getBlockState(pos);
        for (RecipeHolder<BrainsweepRecipe> holder : level.getRecipeManager()
                .getAllRecipesFor(HexRecipeStuffRegistry.BRAINSWEEP_TYPE.get())) {
            BrainsweepRecipe recipe = holder.value();
            if (recipe.result().getBlock() == state.getBlock() && recipe.entityIn().test(allay, level)) {
                return recipe;
            }
        }
        return null;
    }

    private static boolean restore(CastingEnvironment env, Target target) {
        ServerLevel level = env.getWorld();
        BlockState current = level.getBlockState(target.pos());
        if (current.getBlock() != target.recipe().result().getBlock()) {
            return false;
        }
        List<BlockState> inputs = target.recipe().blockIn().getDisplayed();
        if (inputs.isEmpty()) {
            return false;
        }
        level.setBlockAndUpdate(target.pos(), BrainsweepRecipe.copyProperties(current, inputs.get(0)));

        Allay allay = target.allay();
        if (!allay.isAlive()) {
            return false;
        }
        allay.getPersistentData().remove(ClientboundMindReturnedPacket.BRAINSWEPT_TAG);
        // Hexcasting only ships a setter for the client copy of that flag; without
        // this, players who were tracking the allay could no longer interact with it.
        PacketDistributor.sendToPlayersTrackingEntity(allay, new ClientboundMindReturnedPacket(allay.getId()));
        AllayAiInvoker.cmi$makeBrain(allay.getBrain());
        level.playSound(null, allay.getX(), allay.getY(), allay.getZ(),
                SoundEvents.ALLAY_AMBIENT_WITHOUT_ITEM, SoundSource.AMBIENT, 0.8f, 1.0f);
        level.playSound(null, allay.getX(), allay.getY(), allay.getZ(),
                SoundEvents.PLAYER_LEVELUP, SoundSource.AMBIENT, 0.5f, 0.8f);
        return true;
    }

    private record Target(Allay allay, BlockPos pos, Vec3 vec, BrainsweepRecipe recipe, long cost) {}

    /** Deferred effect: the world is only touched once the media cost has been confirmed. */
    private record RestoreSpell(Target target, int batchCount) implements RenderedSpell {
        @Override
        public void cast(CastingEnvironment env) {
            if (restore(env, target) && env.getCastingEntity() instanceof ServerPlayer player) {
                recordSuccess(env, player, batchCount);
            }
        }
    }
}
