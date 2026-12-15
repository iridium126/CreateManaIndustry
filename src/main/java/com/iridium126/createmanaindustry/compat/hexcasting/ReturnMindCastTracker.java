package com.iridium126.createmanaindustry.compat.hexcasting;

import at.petrak.hexcasting.api.casting.eval.CastingEnvironment;
import at.petrak.hexcasting.api.casting.eval.CastingEnvironmentComponent;
import at.petrak.hexcasting.api.casting.eval.vm.CastingImage;
import com.iridium126.createmanaindustry.infrastructure.advancement.CMIAdvancementTriggers;
import com.iridium126.createmanaindustry.infrastructure.advancement.ReturnMindMilestones;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import net.minecraft.server.level.ServerPlayer;

/**
 * Tracks Returning the Mind successes for one Hexcasting evaluation batch.
 * The transient casting-image counter already defines the batch boundary, but
 * the "last safe margin" milestone must only be awarded once the batch has
 * actually ended below the summoning threshold; awarding it on the
 * {@code threshold - 1}th success would also award it when a later success in
 * the same cast reaches the threshold.
 */
public final class ReturnMindCastTracker implements CastingEnvironmentComponent.PostCast {

    private static final Key<ReturnMindCastTracker> KEY = new Key<>() {};

    private ServerPlayer caster;
    private int successes;
    private boolean reachedThreshold;

    private ReturnMindCastTracker() {}

    public static void recordAttempt(CastingEnvironment env, int batchCount) {
        if (batchCount >= ServerConfig.stormSpellThreshold) {
            tracker(env).reachedThreshold = true;
        }
    }

    public static void recordSuccess(CastingEnvironment env, ServerPlayer player, int batchCount) {
        ReturnMindCastTracker tracker = tracker(env);
        tracker.caster = player;
        if (batchCount > tracker.successes) {
            tracker.successes = batchCount;
        }
    }

    private static ReturnMindCastTracker tracker(CastingEnvironment env) {
        ReturnMindCastTracker tracker = env.getExtension(KEY);
        if (tracker == null) {
            tracker = new ReturnMindCastTracker();
            env.addExtension(tracker);
        }
        return tracker;
    }

    @Override
    public Key<?> getKey() {
        return KEY;
    }

    @Override
    public void onPostCast(CastingImage image) {
        ServerPlayer player = caster;
        int count = successes;
        boolean reached = reachedThreshold;
        caster = null;
        successes = 0;
        reachedThreshold = false;
        if (player != null && ReturnMindMilestones.isLastSafeMargin(
                count, reached, ServerConfig.stormSpellThreshold)) {
            CMIAdvancementTriggers.triggerLastSafeMargin(player);
        }
    }
}
