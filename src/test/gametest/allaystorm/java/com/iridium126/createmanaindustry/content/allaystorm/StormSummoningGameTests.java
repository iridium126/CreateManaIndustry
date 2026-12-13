package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.CMIFluids;
import com.iridium126.createmanaindustry.compat.hexcasting.network.ClientboundMindReturnedPacket;
import com.iridium126.createmanaindustry.content.allaystorm.network.StormInteractionPackets;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockEntity;
import com.iridium126.createmanaindustry.content.burner.BurnerCaptures;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.infrastructure.loading.OptionalModVersions;
import com.mojang.authlib.GameProfile;
import com.nobodiiiii.createbiotech.content.allay.block.allayport.AllayPortBlockEntity;
import com.nobodiiiii.createbiotech.content.allay.entity.courier.AllayCourierEntity;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTask;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTaskManager;
import com.nobodiiiii.createbiotech.content.allay.logistics.courier.AllayCourierTaskSavedData;
import com.nobodiiiii.createbiotech.registry.CBBlocks;
import net.minecraft.nbt.Tag;
import com.simibubi.create.content.contraptions.OrientedContraptionEntity;
import com.simibubi.create.content.contraptions.bearing.BearingContraption;
import com.simibubi.create.content.contraptions.behaviour.MovementContext;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.box.PackageEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.apache.commons.lang3.tuple.MutablePair;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;

import java.util.List;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormSummoningGameTests {
    private static final String TEMPLATE = "storm_combat_test";
    private static final String BATCH = "storm_ritual";

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void burnerCapturesBeforeAllayCanTakeEitherHand(GameTestHelper h) {
        var level = h.getLevel();
        var player = fake(level);
        for (var hand : InteractionHand.values()) {
            var allay = h.spawn(EntityType.ALLAY, 2, 3, 2);
            allay.setHealth(11);
            UUID original = allay.getUUID();
            player.setItemInHand(hand, CMIBlocks.EMPTY_ALLAY_BURNER.asStack());
            h.assertTrue(player.interactOn(allay, hand).consumesAction(), "Allay click was not handled");
            var result = player.getItemInHand(hand);
            h.assertTrue(result.is(CMIBlocks.ALLAY_BURNER.asItem()) && allay.isRemoved(), "Empty burner was given to the allay");
            var token = BurnerCaptures.token(result);
            var captures = BurnerCaptures.get(level);
            var captured = captures.find(token);
            var persisted = BurnerCaptures.load(captures.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess()), level.registryAccess());
            h.assertTrue(captured.original().equals(original) && persisted.find(token).state().getFloat("Health") == 11,
                    "Capture ledger lost identity or health on save and load");
            captures.consume(token);
            player.setItemInHand(hand, ItemStack.EMPTY);
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void burnerGpuCaptureUsesPlayerSampleAndChecksObstructions(GameTestHelper h) {
        try (var f = new StormInteractionGameTests.Fixture(h)) {
            var hand = InteractionHand.OFF_HAND;
            var player = f.caster;
            player.setItemInHand(hand, CMIBlocks.EMPTY_ALLAY_BURNER.asStack());
            player.setPos(f.start);
            player.setYRot(-90);
            var target = player.getEyePosition().add(2.4, -.25, 0);
            f.sample(List.of(StormInteractionGameTests.at(0, target)),
                    List.of(StormInteractionGameTests.at(0, target.add(0, 0, 5)),
                            StormInteractionGameTests.at(1, target)));
            var request = new StormInteractionPackets.Capture(f.identity, 1, hand);
            h.assertFalse(AllayStormManager.captureWithBurner(player,
                    new StormInteractionPackets.Capture(f.identity, 0, hand)), "Player inherited the authority's location");
            var obstruction = BlockPos.containing(player.getEyePosition().add(1, 0, 0));
            f.level.setBlockAndUpdate(obstruction, Blocks.STONE.defaultBlockState());
            h.assertFalse(AllayStormManager.captureWithBurner(player, request), "A wall did not block capture");
            f.level.setBlockAndUpdate(obstruction, Blocks.AIR.defaultBlockState());
            var real = EntityType.ALLAY.create(f.level);
            real.setPos(target.add(-1.4, 0, 0));
            f.level.addFreshEntity(real);
            h.assertFalse(AllayStormManager.captureWithBurner(player, request), "A closer real entity lost the click");
            real.discard();
            h.assertTrue(player.getItemInHand(hand).is(CMIBlocks.EMPTY_ALLAY_BURNER.asItem()), "A miss consumed the burner");
            f.data.hp.put(1, 9);
            h.assertTrue(AllayStormManager.captureWithBurner(player, request), "Valid GPU capture failed");
            var token = BurnerCaptures.token(player.getItemInHand(hand));
            h.assertTrue(f.data.dead.get(1) && BurnerCaptures.get(f.level).find(token).state().getFloat("Health") == 9,
                    "GPU capture did not move the member state into the burner");
            h.assertFalse(AllayStormManager.captureWithBurner(player, request), "The GPU member could be captured twice");
            BurnerCaptures.get(f.level).consume(token);
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void defaultAndExplicitRitualAndNormalCommand(GameTestHelper h) {
        var level = h.getLevel();
        var saved = level.getData(CMIAttachments.STORM_DATA.get());
        boolean vanilla = ServerConfig.stormSummonConvertVanillaAllays;
        boolean burners = ServerConfig.stormSummonConvertBurnerAllays;
        boolean biotech = ServerConfig.stormSummonConvertBiotechAllays;
        var origin = h.absolutePos(new BlockPos(3, 3, 3));
        var center = Vec3.atCenterOf(origin);
        var source = level.getServer().createCommandSourceStack().withLevel(level).withPosition(center).withSuppressedOutput();
        var commands = level.getServer().getCommands();
        var other = level.getServer().getLevel(Level.NETHER);
        var burnerPos = origin.east();
        var otherPos = new BlockPos(0, 85, 0);
        other.getChunkAt(otherPos);
        var remote = EntityType.ALLAY.create(other);
        remote.setPos(Vec3.atBottomCenterOf(otherPos));
        h.assertTrue(other.addFreshEntity(remote), "Could not add the other-dimension allay fixture");
        try {
            level.setData(CMIAttachments.STORM_DATA.get(), new AllayStormData());
            ServerConfig.stormSummonConvertVanillaAllays = false;
            ServerConfig.stormSummonConvertBurnerAllays = true;
            ServerConfig.stormSummonConvertBiotechAllays = false;
            var state = CMIBlocks.ALLAY_BURNER.get().defaultBlockState().setValue(AllayBurnerBlock.HEAT_LEVEL, AllayBurnerBlock.HeatLevel.IDLE);
            level.setBlockAndUpdate(burnerPos, state);
            var burner = (AllayBurnerBlockEntity) level.getBlockEntity(burnerPos);
            burner.setTheItem(new ItemStack(Items.MUSIC_DISC_CAT));
            burner.getFluidCapability().fill(new FluidStack(CMIFluids.LIQUID_MEDIA.get().getSource(), 100),
                    IFluidHandler.FluidAction.EXECUTE);
            var living = h.spawn(EntityType.ALLAY, 3, 3, 2);
            var original = UUID.randomUUID();
            var nbt = new net.minecraft.nbt.CompoundTag();
            nbt.putFloat("Health", 13);
            var captures = BurnerCaptures.get(level);
            var token = captures.add(original, nbt);
            burner.setCapturedAllay(token);
            commands.performPrefixedCommand(source, "cmi particle allaystorm");
            var ritual = level.getData(CMIAttachments.STORM_DATA.get());
            h.assertTrue(ritual.active && ritual.count == 1024 && ritual.originalAllays.containsValue(original)
                    && ritual.hp.values().contains(13.0f) && captures.find(token) == null,
                    "The default ritual did not consume the capture ledger and import the burner allay");
            h.assertTrue(burner.getHeatLevelFromBlock() == AllayBurnerBlock.HeatLevel.NONE && living.isAlive(),
                    "The independent vanilla source switch or burner extraction failed");
            h.assertTrue(burner.getTheItem().is(Items.MUSIC_DISC_CAT)
                    && burner.getFluidCapability().getFluidInTank(0).getAmount() == 100,
                    "The emptied burner lost its disc or fuel tank contents");
            var anchor = ritual.anchor;
            commands.performPrefixedCommand(source.withPosition(center.add(30, 0, 0)), "cmi particle allaystorm 16");
            commands.performPrefixedCommand(source.withPosition(center.add(30, 0, 0)), "cmi particle allaystorm 1024");
            h.assertTrue(ritual.anchor.equals(anchor) && ritual.count == 1024, "An active storm could be retargeted");
            AllayStormManager.stopStorm(level);

            ServerConfig.stormSummonConvertVanillaAllays = true;
            ServerConfig.stormSummonConvertBurnerAllays = false;
            level.setBlockAndUpdate(burnerPos, state);
            commands.performPrefixedCommand(source, "cmi particle allaystorm 16");
            h.assertTrue(level.getData(CMIAttachments.STORM_DATA.get()).count == 16 && living.isAlive(),
                    "A nonritual count converted sources");
            AllayStormManager.stopStorm(level);
            commands.performPrefixedCommand(source, "cmi particle allaystorm 1024");
            var result = level.getData(CMIAttachments.STORM_DATA.get());
            h.assertTrue(result.count == 1024 && result.originalAllays.containsValue(living.getUUID())
                    && living.isRemoved() && remote.isAlive()
                    && level.getBlockState(burnerPos).getValue(AllayBurnerBlock.HEAT_LEVEL)
                    == AllayBurnerBlock.HeatLevel.IDLE, "Explicit ritual or independent burner switch failed");
        } finally {
            remote.discard();
            level.removeBlock(burnerPos, false);
            AllayStormManager.stopStorm(level);
            level.setData(CMIAttachments.STORM_DATA.get(), saved);
            ServerConfig.stormSummonConvertVanillaAllays = vanilla;
            ServerConfig.stormSummonConvertBurnerAllays = burners;
            ServerConfig.stormSummonConvertBiotechAllays = biotech;
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void ritualEmptiesAPersistentMovingBurner(GameTestHelper h) {
        var level = h.getLevel();
        var saved = level.getData(CMIAttachments.STORM_DATA.get());
        boolean vanilla = ServerConfig.stormSummonConvertVanillaAllays;
        boolean burners = ServerConfig.stormSummonConvertBurnerAllays;
        boolean biotech = ServerConfig.stormSummonConvertBiotechAllays;
        var anchor = h.absolutePos(new BlockPos(3, 4, 3));
        var at = Vec3.atCenterOf(anchor);
        var contraption = new BearingContraption(false, Direction.UP);
        contraption.anchor = anchor;
        contraption.bounds = new AABB(BlockPos.ZERO);
        var original = UUID.randomUUID();
        var captures = BurnerCaptures.get(level);
        var allay = new net.minecraft.nbt.CompoundTag();
        allay.putFloat("Health", 12);
        var token = captures.add(original, allay);
        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putUUID(BurnerCaptures.KEY, token);
        tag.putInt("burnTimeRemaining", 100);
        tag.putString("TestRetainedComponent", "record and tank data travel with the block");
        var state = CMIBlocks.ALLAY_BURNER.get().defaultBlockState()
                .setValue(AllayBurnerBlock.HEAT_LEVEL, AllayBurnerBlock.HeatLevel.ALLAYHEATED);
        var info = new StructureBlockInfo(BlockPos.ZERO, state, tag);
        contraption.getBlocks().put(BlockPos.ZERO, info);
        var context = new MovementContext(level, info, contraption);
        contraption.getActors().add(MutablePair.of(info, context));
        var entity = OrientedContraptionEntity.create(level, contraption, Direction.NORTH);
        entity.setNoGravity(true);
        entity.moveTo(at.x, at.y, at.z, 0, 0);
        h.assertTrue(level.addFreshEntity(entity), "Could not add the moving burner fixture");
        try {
            level.setData(CMIAttachments.STORM_DATA.get(), new AllayStormData());
            ServerConfig.stormSummonConvertVanillaAllays = false;
            ServerConfig.stormSummonConvertBurnerAllays = true;
            ServerConfig.stormSummonConvertBiotechAllays = false;
            var result = StormSummoning.summon(level, anchor, at);
            var updated = contraption.getBlocks().get(BlockPos.ZERO);
            h.assertTrue(result != null && result.burners() == 1 && captures.find(token) == null,
                    "Moving burner did not transfer its capture exactly once");
            h.assertTrue(AllayBurnerBlock.getHeatLevelOf(updated.state()) == AllayBurnerBlock.HeatLevel.NONE
                    && context.state == updated.state() && !updated.nbt().contains("burnTimeRemaining")
                    && updated.nbt().contains("TestRetainedComponent")
                    && level.getData(CMIAttachments.STORM_DATA.get()).originalAllays.containsValue(original),
                    "The moving burner state was not emptied and synchronized with its actor");
        } finally {
            entity.discard();
            captures.consume(token);
            AllayStormManager.stopStorm(level);
            level.setData(CMIAttachments.STORM_DATA.get(), saved);
            ServerConfig.stormSummonConvertVanillaAllays = vanilla;
            ServerConfig.stormSummonConvertBurnerAllays = burners;
            ServerConfig.stormSummonConvertBiotechAllays = biotech;
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void ritualBoundsAndOrdersDistinctSources(GameTestHelper h) {
        var candidates = new ArrayList<StormSummoning.Source>();
        UUID token = UUID.randomUUID();
        UUID original = UUID.randomUUID();
        for (int i = 1027; i > 0; i--) {
            candidates.add(new StormSummoning.Source(StormSummoning.Kind.VANILLA, "position:" + i,
                    new Vec3(i, 0, 0), i == 1 ? original : null, null, new net.minecraft.nbt.CompoundTag(),
                    () -> true, StormSummoning::unchanged, StormSummoning.unchanged(), ItemStack.EMPTY));
        }
        candidates.add(new StormSummoning.Source(StormSummoning.Kind.BURNER, "b", Vec3.ZERO,
                original, token, new net.minecraft.nbt.CompoundTag(), () -> true,
                StormSummoning::unchanged, StormSummoning.unchanged(), ItemStack.EMPTY));
        candidates.add(new StormSummoning.Source(StormSummoning.Kind.BURNER, "a", Vec3.ZERO,
                original, token, new net.minecraft.nbt.CompoundTag(), () -> true,
                StormSummoning::unchanged, StormSummoning.unchanged(), ItemStack.EMPTY));
        var selected = StormSummoning.select(candidates, Vec3.ZERO);
        h.assertTrue(selected.size() == 1024 && selected.getFirst().order().equals("a")
                && selected.get(1).position().x == 2 && selected.getLast().position().x == 1024,
                "Ritual did not use bounded stable nearest-first selection and deduplication");
        var distant = new Vec3(25_000_000, 100, 25_000_000);
        h.assertFalse(StormSummoning.loaded(h.getLevel(), distant), "Ritual treated an unloaded chunk as a conversion source");
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void fullStormDispersesAndRetriesSurvivorWithoutDuplication(GameTestHelper h) {
        var level = h.getLevel();
        var saved = level.getData(CMIAttachments.STORM_DATA.get());
        var data = new AllayStormData();
        data.active = true;
        data.count = 1999;
        data.finalCount = 2000;
        data.anchor = h.absolutePos(new BlockPos(2, 3, 2));
        data.createdAtGameTime = level.getGameTime();
        data.stormSeed = level.random.nextInt(1 << 24);
        data.dead.set(1, data.count);
        h.assertFalse(data.readyToDisperse(), "A growing storm dispersed before its final population");
        data.count++;
        h.assertFalse(data.readyToDisperse(), "A storm dispersed at exactly one per thousand");
        data.dead.set(1, data.count);
        data.paused.set(1);
        data.hp.put(0, 8);
        var original = UUID.randomUUID();
        data.originalAllays.put(0, original);
        var identity = StormIdentity.of(level, data);
        var index = AllayStormManager.interactionSamples(level);
        var source = UUID.randomUUID();
        index.reset(identity);
        index.add(source);
        index.authority(source);
        index.demand(source, 0);
        long tick = level.getGameTime();
        var position = Vec3.atBottomCenterOf(data.anchor);
        index.dispatch(tick, (player, request) -> index.accept(player,
                new StormInteractionPackets.Samples(identity, request.sequence(), tick, 0, 0,
                        List.of(new StormInteractionPackets.Sample(0, position, Vec3.ZERO))), tick, member -> member == 0));
        var post = new LevelTickEvent.Post(() -> true, level);
        level.setData(CMIAttachments.STORM_DATA.get(), data);
        Consumer<EntityJoinLevelEvent> cancel = event -> {
            if (event.getEntity().getUUID().equals(original)) event.setCanceled(true);
        };
        NeoForge.EVENT_BUS.addListener(cancel);
        try {
            AllayStormManager.onLevelTick(post);
            h.assertFalse(data.active, "A full storm with one survivor did not stop");
            h.assertTrue(level.getEntity(original) == null, "A canceled materialization was accepted");
        } finally {
            NeoForge.EVENT_BUS.unregister(cancel);
        }
        try {
            var storage = StormMaterialization.get(level);
            StormMaterialization.load(storage.save(new net.minecraft.nbt.CompoundTag(), level.registryAccess()),
                    level.registryAccess()).tick(level);
            storage.tick(level);
            h.assertTrue(level.getEntity(original) instanceof Allay allay && allay.getHealth() == 8,
                    "Retry lost the original survivor or failed to restore its health");
            h.assertTrue(level.getEntitiesOfClass(Allay.class, new AABB(position, position).inflate(8),
                    entity -> entity.getUUID().equals(original)).size() == 1, "Retry spawned a duplicate");
            level.getEntity(original).discard();
            data.active = true;
            data.dead.set(0, data.count);
            AllayStormManager.onLevelTick(post);
            h.assertFalse(data.active, "A full storm with zero surviving members did not stop");
        } finally {
            level.setData(CMIAttachments.STORM_DATA.get(), saved);
            index.reset(null);
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void biotechRitualCountsTaskAndCarrierOnceAndKeepsPackages(GameTestHelper h) {
        boolean absent = Boolean.getBoolean("cmi.storm.expectBiotechAbsent");
        h.assertTrue(ModList.get().isLoaded(OptionalModVersions.CREATE_BIOTECH.modId()) != absent,
                "Unexpected Create-Biotech runtime contents");
        if (!absent) {
            h.assertTrue(OptionalModVersions.active(OptionalModVersions.CREATE_BIOTECH),
                    "Expected the supported Create-Biotech release");
            BiotechFixture.run(h);
        }
        h.succeed();
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void biotechPartialPortConversionKeepsRemainingReturn(GameTestHelper h) {
        if (OptionalModVersions.active(OptionalModVersions.CREATE_BIOTECH)) BiotechFixture.partialPort(h);
        h.succeed();
    }

    // Keep upstream types out of the class loaded by the test registry on the
    // same dedicated server when Create-Biotech is absent.
    private static final class BiotechFixture {
        static void run(GameTestHelper h) {
            var level = h.getLevel();
            var saved = level.getData(CMIAttachments.STORM_DATA.get());
            boolean vanilla = ServerConfig.stormSummonConvertVanillaAllays;
            boolean burners = ServerConfig.stormSummonConvertBurnerAllays;
            boolean biotech = ServerConfig.stormSummonConvertBiotechAllays;
            var anchor = h.absolutePos(new BlockPos(3, 3, 3));
            var pos = Vec3.atCenterOf(anchor);
            var portPos = anchor.east();
            var cargo = PackageItem.containing(List.of(new ItemStack(Items.DIAMOND)));
            try {
                level.setData(CMIAttachments.STORM_DATA.get(), new AllayStormData());
                ServerConfig.stormSummonConvertVanillaAllays = false;
                ServerConfig.stormSummonConvertBurnerAllays = false;
                ServerConfig.stormSummonConvertBiotechAllays = false;
                level.setBlockAndUpdate(portPos, CBBlocks.ALLAY_PORT.get().defaultBlockState());
                var port = (AllayPortBlockEntity) level.getBlockEntity(portPos);
                var inventory = port.getCarrierInventory();
                h.assertTrue(port.receivePackageAndScheduleCarrierReturnToPlayer(cargo.copy(), UUID.randomUUID(), 100),
                        "Port setup failed");
                var task = AllayCourierTask.forCarrierReturnToPlayer(UUID.randomUUID(), level, UUID.randomUUID(),
                        level.dimension(), pos, new Vec3(1, 0, 0));
                h.assertTrue(AllayCourierTaskManager.addTask(level.getServer(), task), "Task setup failed");
                var courier = AllayCourierEntity.createWaiting(level, cargo.copy(), new Vec3(1, 0, 0));
                courier.setPos(pos.add(-2, 0, 0));
                level.addFreshEntity(courier);

                var disabled = StormSummoning.summon(level, anchor, pos);
                h.assertTrue(disabled.couriers() == 0 && !inventory.getStackInSlot(0).isEmpty() && courier.isAlive(),
                        "Disabling Biotech conversion did not preserve its allays");
                AllayStormManager.stopStorm(level);
                ServerConfig.stormSummonConvertBiotechAllays = true;
                Consumer<EntityJoinLevelEvent> cancel = event -> {
                    if (event.getEntity() instanceof PackageEntity) event.setCanceled(true);
                };
                NeoForge.EVENT_BUS.addListener(cancel);
                var tasks = AllayCourierTaskSavedData.getOrCreate(level.getServer()).getTasks();
                try {
                    h.assertTrue(StormSummoning.summon(level, anchor, pos) == null && courier.isAlive()
                            && tasks.contains(task) && !inventory.getStackInSlot(0).isEmpty()
                            && returns(port, level).size() == 1, "A canceled cargo drop partially converted the ritual");
                } finally {
                    NeoForge.EVENT_BUS.unregister(cancel);
                }

                var result = StormSummoning.summon(level, anchor, pos);
                h.assertTrue(result != null && result.couriers() == 3 && !courier.isAlive() && !tasks.contains(task)
                        && inventory.getStackInSlot(0).isEmpty() && returns(port, level).isEmpty(),
                        "Courier sources " + result + ", standalone alive " + courier.isAlive()
                                + ", reserved carrier items " + inventory.getStackInSlot(0).getCount());
                h.assertTrue(packages(port) == 1, "Port package was removed during conversion");
                var drops = level.getEntitiesOfClass(PackageEntity.class, new AABB(pos, pos).inflate(5));
                h.assertTrue(drops.size() == 1, "Cargo was lost or duplicated");
                drops.forEach(PackageEntity::discard);
            } finally {
                if (level.getBlockEntity(portPos) instanceof AllayPortBlockEntity port) {
                    port.clearContent();
                    level.removeBlock(portPos, false);
                }
                AllayStormManager.stopStorm(level);
                level.setData(CMIAttachments.STORM_DATA.get(), saved);
                ServerConfig.stormSummonConvertVanillaAllays = vanilla;
                ServerConfig.stormSummonConvertBurnerAllays = burners;
                ServerConfig.stormSummonConvertBiotechAllays = biotech;
            }
        }

        static void partialPort(GameTestHelper h) {
            var level = h.getLevel();
            var pos = h.absolutePos(new BlockPos(3, 3, 3));
            level.setBlockAndUpdate(pos, CBBlocks.ALLAY_PORT.get().defaultBlockState());
            var port = (AllayPortBlockEntity) level.getBlockEntity(pos);
            try {
                var cargo = PackageItem.containing(List.of(new ItemStack(Items.DIAMOND)));
                var remaining = UUID.randomUUID();
                h.assertTrue(port.receivePackageAndScheduleCarrierReturnToPlayer(cargo, UUID.randomUUID(), 30)
                        && port.receivePackageAndScheduleCarrierReturnToPlayer(cargo, remaining, 100), "Port setup failed");
                var sources = new ArrayList<StormSummoning.Source>();
                StormBiotechConversions.collect(level, List.of(), List.of(port), sources);
                var selected = sources.stream().filter(source -> source.order().startsWith("port:")).findFirst().orElseThrow();
                var rollback = selected.stage().get();
                h.assertTrue(rollback != null && returns(port, level).size() == 2, "Port staging consumed a pending return");
                rollback.run();
                h.assertTrue(port.getCarrierInventory().getStackInSlot(0).getCount() == 2, "Port rollback lost a carrier");
                h.assertTrue(selected.stage().get() != null, "Port could not be staged again");
                selected.finish().run();
                port.tick();
                var remainingReturns = returns(port, level);
                h.assertTrue(packages(port) == 2 && port.getCarrierInventory().getStackInSlot(0).getCount() == 1
                        && remainingReturns.size() == 1 && remainingReturns.getCompound(0).getUUID("PlayerId").equals(remaining)
                        && remainingReturns.getCompound(0).getInt("DelayTicks") == 99,
                        "Remaining return lost its package, carrier, owner, or processing");
            } finally {
                port.clearContent();
                level.removeBlock(pos, false);
            }
        }

        private static net.minecraft.nbt.ListTag returns(AllayPortBlockEntity port, ServerLevel level) {
            return port.saveWithoutMetadata(level.registryAccess()).getList("PendingReturnCarriers", Tag.TAG_COMPOUND);
        }

        private static int packages(AllayPortBlockEntity port) {
            int count = 0;
            for (int i = 0; i < port.inventory.getSlots(); i++) count += port.inventory.getStackInSlot(i).getCount();
            return count;
        }
    }

    @GameTest(template = TEMPLATE, batch = BATCH)
    public static void ritualStripsBrainsweptStateFromMembers(GameTestHelper h) {
        var level = h.getLevel();
        var saved = level.getData(CMIAttachments.STORM_DATA.get());
        boolean vanilla = ServerConfig.stormSummonConvertVanillaAllays;
        boolean burners = ServerConfig.stormSummonConvertBurnerAllays;
        boolean biotech = ServerConfig.stormSummonConvertBiotechAllays;
        var anchor = h.absolutePos(new BlockPos(3, 4, 3));
        var allay = h.spawn(EntityType.ALLAY, 3, 3, 3);
        allay.getPersistentData().putBoolean(ClientboundMindReturnedPacket.BRAINSWEPT_TAG, true);
        try {
            level.setData(CMIAttachments.STORM_DATA.get(), new AllayStormData());
            ServerConfig.stormSummonConvertVanillaAllays = true;
            ServerConfig.stormSummonConvertBurnerAllays = false;
            ServerConfig.stormSummonConvertBiotechAllays = false;
            var result = StormSummoning.summon(level, anchor, Vec3.atCenterOf(anchor));
            var data = level.getData(CMIAttachments.STORM_DATA.get());
            h.assertTrue(result != null && result.vanilla() >= 1,
                    "The ritual did not convert the brainswept allay");
            h.assertTrue(data.spellState.values().stream().noneMatch(state ->
                            state.getCompound("NeoForgeData").getBoolean(ClientboundMindReturnedPacket.BRAINSWEPT_TAG)),
                    "A storm member kept the brainswept flag");
        } finally {
            AllayStormManager.stopStorm(level);
            level.setData(CMIAttachments.STORM_DATA.get(), saved);
            ServerConfig.stormSummonConvertVanillaAllays = vanilla;
            ServerConfig.stormSummonConvertBurnerAllays = burners;
            ServerConfig.stormSummonConvertBiotechAllays = biotech;
        }
        h.succeed();
    }

    private static FakePlayer fake(ServerLevel level) {
        return new FakePlayer(level, new GameProfile(UUID.randomUUID(), "BurnerFixture"));
    }
}
