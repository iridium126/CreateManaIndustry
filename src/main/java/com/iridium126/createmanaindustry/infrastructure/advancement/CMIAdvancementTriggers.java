package com.iridium126.createmanaindustry.infrastructure.advancement;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.CriterionTrigger;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Criterion triggers for the Mana Industry advancement chapter. Registered
 * unconditionally so advancement data always parses even when optional
 * dependencies (such as Hexcasting) are absent.
 */
public final class CMIAdvancementTriggers {

    private static final DeferredRegister<CriterionTrigger<?>> TRIGGERS =
            DeferredRegister.create(Registries.TRIGGER_TYPE, CreateManaIndustry.MODID);

    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> RETURN_MIND_CAST =
            TRIGGERS.register("return_mind_cast", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> SMALL_BACKFLOW =
            TRIGGERS.register("small_backflow", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> LAST_SAFE_MARGIN =
            TRIGGERS.register("last_safe_margin", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> OVERLY_TRUSTING =
            TRIGGERS.register("overly_trusting", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_SUMMONED =
            TRIGGERS.register("storm_summoned", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_MEMBER_KILLED =
            TRIGGERS.register("storm_member_killed", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_SPYGLASS =
            TRIGGERS.register("storm_spyglass", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_OTHER_SKY =
            TRIGGERS.register("storm_other_sky", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_GEODE_KILL =
            TRIGGERS.register("storm_geode_kill", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_NEARLY_DISPERSED =
            TRIGGERS.register("storm_nearly_dispersed", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> STORM_DISPERSED =
            TRIGGERS.register("storm_dispersed", SimpleCmiTrigger::new);
    public static final DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> ENLIGHTENED =
            TRIGGERS.register("enlightened", SimpleCmiTrigger::new);

    private static final String RETURN_MIND_TOTAL = "cmi_return_mind_total";
    private static final String RETURN_MIND_SUMMONED = "cmi_return_mind_summoned";
    private static final ResourceLocation ENLIGHTENMENT =
            ResourceLocation.fromNamespaceAndPath("hexcasting", "enlightenment");

    private CMIAdvancementTriggers() {
    }

    public static void register(IEventBus modEventBus) {
        TRIGGERS.register(modEventBus);
        NeoForge.EVENT_BUS.addListener(CMIAdvancementTriggers::onAdvancementProgressed);
        NeoForge.EVENT_BUS.addListener(CMIAdvancementTriggers::onPlayerLoggedIn);
    }

    private static void onAdvancementProgressed(AdvancementEvent.AdvancementProgressEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (event.getProgressType() != AdvancementEvent.AdvancementProgressEvent.ProgressType.GRANT
                || !event.getAdvancementProgress().isDone()
                || !ENLIGHTENMENT.equals(event.getAdvancement().id())) {
            return;
        }
        triggerEnlightened(player);
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || player.getServer() == null) {
            return;
        }
        AdvancementHolder enlightenment = player.getServer().getAdvancements().get(ENLIGHTENMENT);
        if (enlightenment != null && player.getAdvancements().getOrStartProgress(enlightenment).isDone()) {
            triggerEnlightened(player);
        }
    }

    private static void triggerEnlightened(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) {
            return;
        }
        ENLIGHTENED.get().trigger(player);
    }

    /** Fires a trigger for every player currently present in the level. */
    public static void awardAll(ServerLevel level,
            DeferredHolder<CriterionTrigger<?>, SimpleCmiTrigger> trigger) {
        SimpleCmiTrigger instance = trigger.get();
        for (ServerPlayer player : level.players()) {
            instance.trigger(player);
        }
    }

    /**
     * Records a completed Returning the Mind cast. Every successful restore
     * increments the caster's lifetime counter; single-cast milestones use the
     * current evaluation-batch count.
     */
    public static void recordReturnMindSuccess(ServerPlayer player, int batchCount) {
        if (player == null || player instanceof FakePlayer) {
            return;
        }
        var data = player.getPersistentData();
        int total = data.getInt(RETURN_MIND_TOTAL) + 1;
        data.putInt(RETURN_MIND_TOTAL, total);
        RETURN_MIND_CAST.get().trigger(player);
        if (batchCount >= 8) {
            SMALL_BACKFLOW.get().trigger(player);
        }
        int threshold = ServerConfig.stormSpellThreshold;
        if (!data.getBoolean(RETURN_MIND_SUMMONED) && total >= threshold * 2) {
            OVERLY_TRUSTING.get().trigger(player);
        }
    }

    public static void triggerLastSafeMargin(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) {
            return;
        }
        LAST_SAFE_MARGIN.get().trigger(player);
    }

    public static void markReturnMindSummoned(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer) {
            return;
        }
        player.getPersistentData().putBoolean(RETURN_MIND_SUMMONED, true);
    }
}
