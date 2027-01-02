package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormTrialGameTests {
    private static final class SaveCycle {
        static StormSableBodies.Body reload(ServerLevel level, StormSableBodies.Body body) {
            var container = SubLevelContainer.getContainer(level);
            var saved = SubLevelSerializer.fromData(SubLevelSerializer.toData(body.subLevel(), List.of()).fullTag().copy());
            body.remove();
            container.processSubLevelRemovals();
            var reloaded = SubLevelSerializer.fullyLoad(level, saved);
            return StormSableBodies.find(level, reloaded.getUniqueId());
        }
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100, batch = "trial_move")
    public static void trialAssemblyAndRollback(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { helper.succeed(); return; }
        var level = helper.getLevel();
        var anchor = helper.absolutePos(new BlockPos(2, 3, 2)).atY(198);
        var cargo = List.of(anchor, anchor.east(), anchor.south(), anchor.west(), anchor.north());
        var states = List.of(Blocks.TUFF_BRICKS.defaultBlockState(), Blocks.CHEST.defaultBlockState(),
                Blocks.TRIAL_SPAWNER.defaultBlockState(), Blocks.VAULT.defaultBlockState(),
                Blocks.WAXED_COPPER_BULB.defaultBlockState().setValue(net.minecraft.world.level.block.CopperBulbBlock.LIT, true));
        var layout = new TrialLayout(List.of());
        for (int i = 0; i < cargo.size(); i++) {
            level.setBlock(cargo.get(i), states.get(i), 18);
            layout.cells.put(cargo.get(i).asLong(), new TrialLayout.Expected(states.get(i).getBlock(), 0));
        }
        ((ChestBlockEntity) level.getBlockEntity(anchor.east())).setItem(0, new ItemStack(Items.DIAMOND, 29));
        var q = new TrialChamberGeometry(cargo);
        var terrain = new StormRingNavigation.Terrain(level);
        var start = Vec3.atCenterOf(anchor.above(3));
        var end = Vec3.atCenterOf(anchor.below(3));
        level.setBlock(anchor.below(2), Blocks.STONE.defaultBlockState(), 18);
        helper.assertTrue(StormRingNavigation.hit(terrain, start, end).getBlockPos().equals(anchor),
                "Ordinary beam ignored the shell");
        helper.assertTrue(StormRingNavigation.hit(terrain, start, end, q.cargo).getBlockPos().equals(anchor.below(2)),
                "Precision beam missed trapped stone");
        level.setBlock(anchor.below(2), Blocks.AIR.defaultBlockState(), 18);
        var assembly = TrialAssembly.begin(level, anchor, q.cargo);
        helper.assertTrue(assembly.advance(cargo, layout), "Small assembly did not complete");
        var body = assembly.body;
        var origin = body.plotAnchor();
        for (int i = 0; i < cargo.size(); i++) {
            var pos = origin.offset(cargo.get(i).subtract(anchor));
            helper.assertTrue(level.isEmptyBlock(cargo.get(i)) && level.getBlockState(pos) == states.get(i), "Incorrect move " + i);
            if (states.get(i).hasBlockEntity())
                helper.assertTrue(level.getBlockEntity(pos) != null && level.getBlockEntity(pos).getBlockPos().equals(pos),
                        "Lost block entity " + i);
        }
        helper.assertTrue(((ChestBlockEntity) level.getBlockEntity(origin.east())).getItem(0).getCount() == 29,
                "Moved inventory lost its contents");
        helper.assertTrue(body.blocks().size() == cargo.size() && !body.armed, "Invalid trial plot");
        var saved = SaveCycle.reload(level, body);
        helper.assertTrue(saved.id().equals(body.id()), "Reloaded chamber UUID mismatch");
        helper.assertTrue(saved.blocks(true).size() == cargo.size(), "Reloaded chamber size " + saved.blocks(true).size());
        var chestPos = saved.plotAnchor().east();
        var plot = saved.subLevel().getPlot();
        var restoredChunk = plot.getChunkHolder(plot.toLocal(new ChunkPos(chestPos))).getChunk();
        var restoredChest = (ChestBlockEntity) restoredChunk.getBlockEntity(chestPos);
        helper.assertTrue(restoredChest.getItem(0).getCount() == 29, "Reloaded inventory " + restoredChest.getItem(0));

        var test = anchor.above(6);
        level.setBlock(test, Blocks.CHEST.defaultBlockState(), 18);
        ((ChestBlockEntity) level.getBlockEntity(test)).setItem(3, new ItemStack(Items.EMERALD, 11));
        var small = List.of(test, test.east());
        layout.cells.put(test.asLong(), layout.cells.get(anchor.east().asLong()));
        var interrupted = TrialAssembly.begin(level, test, new TrialChamberGeometry(small).cargo);
        try {
            interrupted.advance(small, layout);
            helper.fail("Missing source cell was accepted");
        } catch (IllegalStateException expected) {
            helper.assertTrue(interrupted.body.data().getInt("Moved") == 1, "Invalid journal");
        }
        interrupted.close();
        var restored = SaveCycle.reload(level, interrupted.body);
        var recovered = new TrialAssembly(restored, null);
        level.setBlock(test, Blocks.GOLD_BLOCK.defaultBlockState(), 18);
        try {
            recovered.rollback();
            helper.fail("Rollback overwrote a new block");
        } catch (IllegalStateException expected) {
            helper.assertTrue(level.getBlockState(test).is(Blocks.GOLD_BLOCK) && restored.data().getInt("Moved") == 1,
                    "Lost ownership after a rollback conflict");
        }
        level.setBlock(test, Blocks.AIR.defaultBlockState(), 18);
        helper.assertTrue(recovered.rollback() && level.getBlockEntity(test) instanceof ChestBlockEntity chest
                && chest.getItem(3).getCount() == 11, "Rollback lost cargo");
        helper.runAfterDelay(2, () -> {
            helper.assertTrue(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest
                    && chest.getItem(0).getCount() == 29, "World did not see the reloaded chest");
            saved.remove();
            helper.succeed();
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 60000, batch = "trial_whole")
    public static void trialCompleteVanillaLift(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE || !Boolean.getBoolean("cmi.trial.full")) { helper.succeed(); return; }
        var level = helper.getLevel();
        var generator = level.getChunkSource().getGenerator();
        var vanilla = TrialLayout.structure(level);
        var testChunk = new ChunkPos(helper.absolutePos(BlockPos.ZERO));
        var chunk = new ChunkPos(testChunk.x + 24, testChunk.z + 24);
        var source = new ChunkPos(90, 96);
        var generated = vanilla.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                level.getChunkSource().randomState(), level.getStructureManager(), Integer.getInteger("cmi.trial.seed", 314178),
                source, 0, level, ignored -> true);
        for (var piece : generated.getPieces()) piece.move((chunk.x-source.x)*16, 100, (chunk.z-source.z)*16);
        var start = new net.minecraft.world.level.levelgen.structure.StructureStart(vanilla, chunk, 0,
                new net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer(generated.getPieces()));
        var bounds = start.getBoundingBox();
        var origin = bounds.getCenter();
        boolean rugged = Boolean.getBoolean("cmi.trial.rugged");
        boolean buried = rugged || Boolean.getBoolean("cmi.trial.buried");
        int ceiling = rugged ? 198 : 161;
        boolean empty = Boolean.getBoolean("cmi.trial.empty");
        boolean bulk = buried || Boolean.getBoolean("cmi.trial.rock");
        var center = Vec3.atCenterOf(origin.atY(bulk ? 195 : 135));
        // Isolated GameTest fixture only. Production never places a start.
        level.getChunk(chunk.x, chunk.z).setStartForStructure(vanilla, start);
        if (buried) {
            for (var p : BlockPos.betweenClosed(bounds.minX() - 4, bounds.minY() - 2, bounds.minZ() - 4,
                    bounds.maxX() + 4, ceiling, bounds.maxZ() + 4)) {
                if (rugged) {
                    int x = p.getX() - origin.getX(), z = p.getZ() - origin.getZ();
                    if (p.getY() > 168 + 20 * Math.cos(x * .09) + 10 * Math.sin(z * .13)
                            || p.getY() > bounds.maxY() && Math.sin(x * .19) + Math.cos(z * .15)
                            + Math.sin(p.getY() * .22) > 1.4) continue;
                }
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 18);
            }
        }
        start.placeInChunk(level, level.structureManager(), generator,
                net.minecraft.util.RandomSource.create(97), bounds, chunk);
        var original = new java.util.HashMap<BlockPos, net.minecraft.world.level.block.state.BlockState>();
        int[] entityCount = {0};
        for (var p : BlockPos.betweenClosed(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX(), bounds.maxY(), bounds.maxZ())) {
            var state = level.getBlockState(p);
            if (!state.isAir() && (!buried || !state.is(Blocks.STONE))) original.put(p.immutable(), state);
            if (state.hasBlockEntity()) entityCount[0]++;
        }
        var storm = AllayStormData.create(origin, 32768, level.getGameTime(), 7);
        var roof = original.keySet().stream().filter(p -> bulk || original.get(p).is(Blocks.TUFF_BRICKS))
                .max(Comparator.<BlockPos>comparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ)).orElseThrow();
        var cap = roof.above(11);
        var obstruction = roof.above(4);
        if (!bulk) {
            // A later feature cut into the shell. Its replacement is rock, not cargo.
            original.remove(roof);
            level.setBlock(roof, Blocks.COBBLESTONE.defaultBlockState(), 18);
            level.setBlock(obstruction, Blocks.CHEST.defaultBlockState(), 18);
            level.setBlock(obstruction.above(2), Blocks.CRYING_OBSIDIAN.defaultBlockState(), 18);
        }
        var footprint = new TrialChamberGeometry(List.copyOf(original.keySet()));
        int[] rock = {0};
        var outside = new ArrayList<BlockPos>();
        if (buried) {
            for (var c : footprint.order) for (int y = c.floor; y <= ceiling; y++)
                if (level.getBlockState(new BlockPos(c.x, y, c.z)).is(Blocks.STONE)) rock[0]++;
            for (var p : BlockPos.betweenClosed(bounds.minX() - 3, 161, bounds.minZ() - 3,
                    bounds.maxX() + 3, 161, bounds.maxZ() + 3)) {
                if (!footprint.swept(p) && level.getBlockState(p).is(Blocks.STONE)) outside.add(p.immutable());
            }
        } else if (bulk) {
            for (var c : footprint.order) for (int y = Math.max(c.floor, c.roof + 1); y <= 161; y++) {
                level.setBlock(new BlockPos(c.x, y, c.z), Blocks.STONE.defaultBlockState(), 18);
                rock[0]++;
            }
        } else {
            // A compact rock cap, with an overhanging edge outside the irregular mask.
            for (var p : BlockPos.betweenClosed(cap.offset(-13, 0, -13), cap.offset(13, 13, 13))) {
                level.setBlock(p, Blocks.STONE.defaultBlockState(), 18);
                if (footprint.swept(p)) rock[0]++;
                else outside.add(p.immutable());
            }
        }
        CreateManaIndustry.LOGGER.info("TrialFixture rock={} outOfMask={} cargo={} entities={}", rock[0],
                outside.size(), original.size(), entityCount[0]);
        var warehouse = new net.minecraft.nbt.CompoundTag();
        var stacks = new net.minecraft.nbt.ListTag();
        for (int i = 0; i < (empty ? 0 : bulk ? 640 : 24); i++) {
            var row = new net.minecraft.nbt.CompoundTag();
            row.putInt("Member", i);
            row.put("Stack", new ItemStack(Items.AMETHYST_BLOCK, 64).save(level.registryAccess()));
            stacks.add(row);
        }
        warehouse.put("Warehouse", stacks);
        storm.hands.read(warehouse, level.registryAccess(), storm.count, storm.dead);
        var geodes = new StormStructureController(level);
        var rings = new StormRings();
        var reserved = new StormMemberRegistry();
        geodes.inventory = new StormWarehouse(storm, reserved);
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var lift = new java.util.concurrent.atomic.AtomicReference<StormFormationPackets.Frame>();
        var carry = new java.util.concurrent.atomic.AtomicReference<StormFormationPackets.Frame>();
        var observer = java.util.UUID.randomUUID();
        var replacement = java.util.UUID.randomUUID();
        int[] handoff = {0};
        int[] gridState = {-1,0,0};
        var columns = new java.util.concurrent.atomic.AtomicReference<int[]>();
        int[] impacts = {0}, invertedAt = {-1};
        var contacts = new java.util.HashMap<BlockPos, Integer>();
        long[] samples = new long[60001];
        long[] time = {System.nanoTime()};
        var dig = TrialExcavation.discover(level, center, StormIdentity.of(level, storm).epoch(),
                (chunk.z - (origin.getZ() >> 4) + 8) * 17 + chunk.x - (origin.getX() >> 4) + 8, level.getGameTime());
        helper.assertTrue(dig != null, "Actual structure start was not discoverable");
        verifyCancellation(helper, storm, center, dig);
        StormStructureData.get(level.getServer()).trial(level.dimension().location(), dig);
        helper.onEachTick(() -> {
            int tick = (int) helper.getTick();
            int moving = invertedAt[0] < 0 ? 0 : Math.min(100, tick - invertedAt[0]);
            var core = center.add(.15 * moving, 0, -.12 * moving);
            long now = System.nanoTime();
            samples[tick] = now - time[0];
            time[0] = now;
            rings.tick(level, storm, core, List.of(), List.of(), reserved, (i, p, r) -> {}, () -> null, ids::incrementAndGet, unused -> {});
            var frames = new ArrayList<StormFormationPackets.Frame>();
            var elected = handoff[0] == 0 ? observer : replacement;
            geodes.tick(storm, core, List.of(), java.util.Set.of(elected), reserved, (i, p, r) -> {}, rings,
                    ids::incrementAndGet, frame -> {
                        frames.add(frame);
                        if (frame.grid() != null) {
                            var wire = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
                            try {
                                StormFormationPackets.Frame.CODEC.encode(wire, frame);
                                gridState[2] += wire.readableBytes();
                                var update = StormFormationPackets.Frame.CODEC.decode(wire).grid();
                                if (update.snapshot()) {
                                    columns.set(new int[update.width()*update.depth()]);
                                    gridState[0] = frame.id();
                                } else gridState[1]++;
                                helper.assertTrue(frame.id()==gridState[0], "Shaft identity changed");
                                update.apply(columns.get(), new java.util.BitSet());
                            } finally { wire.release(); }
                        }
                        if (frame.seats().size() < 1000) return;
                        if (frame.phase() == StormFormationPackets.GATHER) {
                            helper.assertTrue(frame.formation()==StormFormationPackets.Formation.PROJECTED && gridState[0]>0,
                                    "Missing projected shaft before gathering");
                            var anchor = BlockPos.containing(frame.naturalAnchor());
                            for (var seat : frame.seats()) {
                                var p = BlockPos.containing(seat.local()).offset(anchor);
                                helper.assertTrue(level.isEmptyBlock(p), "Occupied seat " + p);
                                boolean brick = false;
                                for (var side : net.minecraft.core.Direction.values()) {
                                    var state = original.get(p.relative(side));
                                    if (state != null && state.is(Blocks.TUFF_BRICKS)) { brick = true; break; }
                                }
                                helper.assertTrue(brick, "Non-brick seat " + p);
                            }
                        }
                        if (frame.phase() == StormFormationPackets.LIFT) {
                            lift.set(frame);
                            var moved = StormSableBodies.find(level, frame.body());
                            var delta = moved.plotAnchor().subtract(BlockPos.containing(frame.naturalAnchor()));
                            int missing = 0;
                            for (var e : original.entrySet()) {
                                var at = e.getKey().offset(delta);
                                if (!level.getBlockState(at).is(e.getValue().getBlock())) {
                                    if (++missing < 12) CreateManaIndustry.LOGGER.info("TrialDifference {} {} -> {}", e.getKey(), e.getValue(), level.getBlockState(at));
                                }
                            }
                            CreateManaIndustry.LOGGER.info("TrialCompare original={} missing={} entities={}", original.size(), missing, entityCount[0]);
                            helper.assertTrue(missing == 0, "Source mismatch at lift");
                        }
                        if (frame.phase() == StormFormationPackets.CARRY) carry.set(frame);
                        CreateManaIndustry.LOGGER.info("TrialPhase tick={} phase={} seats={}", helper.getTick(), frame.phase(), frame.seats().size());
                    });
            geodes.spheres.tick(level, geodes, storm, core, List.of(), reserved, (i, p, r) -> {}, ids::incrementAndGet, frames::add);
            helper.assertTrue(rings.activeDrills() <= 128, "Exceeded drill concurrency");
            for (var frame : frames) {
                if (frame.phase() >= StormFormationPackets.LAUNCH && frame.phase() <= StormFormationPackets.IMPACT)
                    CreateManaIndustry.LOGGER.info("TrialShot tick={} id={} phase={} point={} stock={}",
                            helper.getTick(), frame.id(), frame.phase(), frame.center(), geodes.inventory.available());
                if (frame.phase() == StormFormationPackets.IMPACT) {
                    impacts[0]++;
                    helper.assertTrue(contacts.merge(BlockPos.containing(frame.center()), 1, Integer::sum) <= 2,
                            "Repeated ineffective hit at " + frame.center());
                }
                if (frame.phase() != StormFormationPackets.GATHER) continue;
                var seats = new java.util.BitSet();
                for (var seat : frame.seats()) seats.set(seat.lane());
                if (frame.seats().size() > 1000) {
                    if (handoff[0] == 0) handoff[0] = frame.revision();
                    else {
                        helper.assertTrue(frame.revision() > handoff[0], "Observer change reused a revision");
                        handoff[0] = -1;
                    }
                }
                geodes.ready(elected, List.of(new StormFormationPackets.Arrival(frame.id(), frame.revision(), seats.toLongArray())));
            }
            if (helper.getTick() % 100 == 0) CreateManaIndustry.LOGGER.info("TrialLive tick={} {} active={}", helper.getTick(), geodes.trialStatus(), rings.activeDrills());
            if (tick > 0 && tick % 100 == 0)
                helper.assertTrue(!geodes.trialStatus().startsWith("idle") && !geodes.trialStatus().contains("retry="), "Chamber job stopped at tick " + tick);
            if (carry.get() == null) {
                if (tick % 200 == 0 && lift.get() != null) {
                    var rising = StormSableBodies.find(level, lift.get().body());
                    CreateManaIndustry.LOGGER.info("TrialRise y={} bottom={} filter={}", rising.position().y,
                            rising.bounds().minY, rising.ignoresStaticTerrain());
                }
                return;
            }
            helper.assertTrue(lift.get() != null && lift.get().body().equals(carry.get().body()), "Changed body during lift");
            var body = StormSableBodies.find(level, carry.get().body());
            helper.assertTrue(body != null && !body.armed && body.impact == null && !body.ignoresStaticTerrain(),
                    "Invalid chamber contacts or collision filter");
            if (helper.getTick() % 200 == 0) CreateManaIndustry.LOGGER.info("TrialFollow tick={} delta={} up={} flip={}",
                    helper.getTick(), body.position().subtract(TrialMotion.goal(core)),
                    body.orientation().transform(new org.joml.Vector3d(0, 1, 0)), body.data().getLong("Flip"));
            if (body.position().distanceToSqr(TrialMotion.goal(core)) > 4 ||
                    body.orientation().transform(new org.joml.Vector3d(0, 1, 0)).y > -.999) return;
            if (invertedAt[0] < 0) invertedAt[0] = tick;
            if (moving < 100) return;
            var blocks = body.blocks(true);
            int entities = 0;
            for (var p : blocks) if (level.getBlockState(p).hasBlockEntity()) {
                helper.assertTrue(level.getBlockEntity(p) != null, "Missing plot block entity");
                entities++;
            }
            CreateManaIndustry.LOGGER.info("TrialInverted tick={} blocks={} blockEntities={}", helper.getTick(), blocks.size(), entities);
            var delta = body.plotAnchor().subtract(BlockPos.containing(lift.get().naturalAnchor()));
            original.forEach((p, state) -> helper.assertTrue(!level.getBlockState(p.offset(delta)).isAir()
                    && level.getBlockState(p).isAir(), "Missing or duplicated " + state + " at " + p));
            helper.assertTrue(entities == entityCount[0], "Lost or duplicate block entities");
            for (var p : outside) helper.assertTrue(level.getBlockState(p).is(Blocks.STONE), "Mask leaked at " + p);
            helper.assertTrue((bulk || level.isEmptyBlock(obstruction) && level.isEmptyBlock(obstruction.above(2))) && (empty ? impacts[0] == 0 : impacts[0] > 0) && level.isEmptyBlock(cap), "No actual masked sphere impact");
            helper.assertTrue(entities > 10 && blocks.size() == original.size(), "Incomplete structure");
            java.util.Arrays.sort(samples, 1, tick + 1);
            CreateManaIndustry.LOGGER.info("TrialTiming ticks={} impacts={} p50us={} p95us={} p99us={} maxUs={}",
                    tick, impacts[0], samples[tick/2]/1000, samples[tick*95/100]/1000,
                    samples[tick*99/100]/1000, samples[tick]/1000);
            helper.assertTrue(handoff[0] == -1, "Lift accepted stale observer report");
            helper.assertTrue(gridState[1]>0, "Missing shaft deltas");
            CreateManaIndustry.LOGGER.info("TrialShaft id={} deltas={} bytes={}",gridState[0],gridState[1],gridState[2]);
            geodes.unload();
            var saved = SaveCycle.reload(level, body);
            var restart = new StormStructureController(level);
            var slots = new StormMemberRegistry();
            restart.inventory = new StormWarehouse(storm, slots);
            var resumed = new ArrayList<StormFormationPackets.Frame>();
            restart.resumeFlights(storm, core, slots, ids::incrementAndGet, resumed::add);
            restart.resumeFlights(storm, core, slots, ids::incrementAndGet, resumed::add);
            helper.assertTrue(resumed.size() == 1 && saved.id().equals(body.id()) && saved.control != null
                    && !saved.armed && saved.blocks(true).size() == original.size(), "Airborne restore mismatch");
            var restored = resumed.getFirst();
            var restoredGrid = StormProjectedShaft.load(saved.data().getCompound(StormBodyFlight.KEY));
            helper.assertTrue(restoredGrid != null && java.util.Arrays.equals(columns.get(),restoredGrid.patch(true).values()),
                    "Persisted shaft differs from the streamed post-lift geometry");
            helper.assertTrue(restored.initial() && restored.phase() == StormFormationPackets.CARRY
                    && restored.initialOccupants().size() == carry.get().seats().size(), "Seat restore mismatch");
            for (int client = 0; client < 2; client++) {
                var roster = new ArrayList<StormFormationPackets.Seat>();
                restored.send(part -> {
                    var wire = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
                    try {
                        StormFormationPackets.Frame.CODEC.encode(wire, part);
                        var decoded = StormFormationPackets.Frame.CODEC.decode(wire);
                        helper.assertTrue(decoded.formation()==StormFormationPackets.Formation.PROJECTED, "Lost formation");
                        roster.addAll(decoded.seats());
                    } finally { wire.release(); }
                });
                helper.assertTrue(roster.equals(restored.seats()) && StormFormationPackets.uniqueCrew(roster), "Roster fragmentation");
            }
            restart.stopStorm(StormIdentity.of(level, storm), slots, unused -> {});
            helper.assertTrue(!saved.removed() && slots.mask().stream().allMatch(restart.inventory::holds),
                    "Stop lost body or retained seats");
            saved.remove();
            restart.unload();
            helper.succeed();
        });
    }

    private static void verifyCancellation(GameTestHelper helper, AllayStormData storm, Vec3 center,
                                           StormStructureData.Dig dig) {
        var level = helper.getLevel();
        var data = StormStructureData.get(level.getServer());
        var dimension = level.dimension().location();
        var griefing = level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_MOBGRIEFING);
        boolean previous = griefing.get();
        var observer = java.util.UUID.randomUUID();
        for (int mode = 0; mode < 2; mode++) {
            var controller = new StormStructureController(level);
            var slots = new StormMemberRegistry();
            var rings = new StormRings();
            var ids = new java.util.concurrent.atomic.AtomicInteger();
            Runnable advance = () -> controller.tick(storm, center, List.of(), java.util.Set.of(observer), slots,
                    (member, at, margin) -> {}, rings, ids::incrementAndGet, ignored -> {});
            try {
                data.trial(dimension, dig);
                advance.run();
                helper.assertTrue(controller.trialStatus().startsWith("survey"), "Survey did not start");
                if (mode == 0) griefing.set(false, level.getServer());
                else storm.dead.set(30000);
                advance.run();
                helper.assertTrue(controller.trialStatus().startsWith("idle (") && !data.trials.containsKey(dimension)
                        && slots.mask().isEmpty(), "Disabled or undersized storm kept its trial");
            } finally {
                storm.dead.clear(30000);
                griefing.set(previous, level.getServer());
                controller.unload();
            }
        }
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 100)
    public static void trialPauseAndSuspendLifecycle(GameTestHelper helper) {
        var level = helper.getLevel();
        var absorbed = new long[]{BlockPos.asLong(1, 2, 3)};
        var dig = new StormStructureData.Dig(7, new ChunkPos(0, 0).toLong(), 0, absorbed);
        var excavation = new TrialExcavation(level, dig, Runnable::run, 11);
        helper.assertTrue(java.util.Arrays.equals(absorbed, excavation.digState().absorbed()),
                "Absorbed positions were not restored from the dig pointer");
        long now = level.getGameTime();
        excavation.pause(now);
        helper.assertTrue(excavation.paused() && !excavation.suspended(), "Pause flag missing");
        excavation.resume(now + 50);
        helper.assertTrue(!excavation.paused(), "Resume failed");
        excavation.suspend(now + 100);
        helper.assertTrue(excavation.suspended() && excavation.paused(), "Suspend did not freeze");
        helper.assertTrue(excavation.status().startsWith("suspended"), "Unexpected status " + excavation.status());
        excavation.close();
        helper.assertTrue(!excavation.protects(BlockPos.ZERO), "Closed excavation kept protection");
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 200)
    public static void trappedStoneUnderCanopyIsUnreachable(GameTestHelper helper) {
        var level = helper.getLevel();
        var base = helper.absolutePos(new BlockPos(2, 2, 2)).atY(120);
        var cargo = new ArrayList<BlockPos>();
        for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) cargo.add(base.offset(dx, 0, dz));
        var trapped = base.above(4);
        var roof = new ArrayList<BlockPos>();
        for (int dx = -10; dx <= 10; dx++) for (int dz = -10; dz <= 10; dz++) roof.add(base.offset(dx, 46, dz));
        var full = new ArrayList<>(cargo);
        full.addAll(roof);
        for (var p : full) level.setBlock(p, Blocks.TUFF_BRICKS.defaultBlockState(), 18);
        level.setBlock(trapped, Blocks.DEEPSLATE.defaultBlockState(), 18);
        var quarry = new TrialChamberGeometry(full);
        quarry.set(trapped, true);
        var terrain = new StormRingNavigation.Terrain(level);
        java.util.function.Predicate<BlockPos> mask = p -> quarry.swept(p) && !level.isEmptyBlock(p);
        helper.assertTrue(TrialExcavation.unreachable(level, quarry, 1, base.getY() + 47, trapped,
                        quarry.at(trapped), mask, terrain),
                "Trapped deepslate under a cargo canopy should be unreachable");
        for (var p : roof) level.setBlock(p, Blocks.AIR.defaultBlockState(), 18);
        var open = new TrialChamberGeometry(cargo);
        open.set(trapped, true);
        var openTerrain = new StormRingNavigation.Terrain(level);
        java.util.function.Predicate<BlockPos> openMask = p -> open.swept(p) && !level.isEmptyBlock(p);
        helper.assertFalse(TrialExcavation.unreachable(level, open, 1, base.getY() + 5, trapped,
                        open.at(trapped), openMask, openTerrain),
                "Exposed rock should remain drillable");
        helper.succeed();
    }

    private static TrialLayout layout(ServerLevel level, int i) {
        var generator = level.getChunkSource().getGenerator();
        var vanilla = TrialLayout.structure(level);
        var start = vanilla.generate(level.registryAccess(), generator, generator.getBiomeSource(),
                level.getChunkSource().randomState(), level.getStructureManager(), 314159L + i,
                new ChunkPos(i * 13, i * -7), 0, level, ignored -> true);
        if (!TrialLayout.valid(start, vanilla)) throw new IllegalStateException("Invalid vanilla trial start " + i);
        var pieces = new ArrayList<TrialLayout.Piece>();
        for (int j = 0; j < start.getPieces().size(); j++) {
            var piece = TrialLayout.read(level, start, j);
            if (piece == null) throw new IllegalStateException("Unsupported vanilla piece " + start.getPieces().get(j));
            pieces.add(piece);
        }
        var layout = new TrialLayout(pieces);
        layout.cells.long2ObjectEntrySet().forEach(e -> layout.accept(BlockPos.of(e.getLongKey()), e.getValue()));
        if (!layout.complete()) throw new IllegalStateException("Incomplete vanilla start " + i);
        return layout;
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 1000)
    public static void trialJigsawSamples(GameTestHelper helper) {
        int samples = Integer.getInteger("cmi.trial.samples", 3);
        var sizes = new ArrayList<int[]>();
        for (int i = 0; i < samples; i++) {
            final int sample = i;
            helper.runAtTickTime(i + 1, () -> {
                long start = System.nanoTime();
                var plan = layout(helper.getLevel(), sample);
                var q = new TrialChamberGeometry(plan.cargo);
                int projection = (int) q.order.stream().filter(TrialChamberGeometry.Column::projected).count();
                int rock = q.order.stream().mapToInt(c -> 65 - c.floor).sum() - plan.cargo.size();
                sizes.add(new int[]{sample, projection, rock});
                CreateManaIndustry.LOGGER.info("TrialSample seed={} pieces={} blocks={} projected={} clearance={} prism={} height={} seats={} us={}",
                        314159 + sample, plan.pieceCount, plan.cargo.size(), projection, q.order.size(),
                        rock, q.top - q.bottom + 1, q.exterior(plan.bricks).size(), (System.nanoTime() - start) / 1000);
                if (sizes.size() == samples) {
                    sizes.sort(Comparator.comparingInt(row -> row[1]));
                    if (samples >= 8) for (int rank : new int[]{0, samples / 2, samples - 1}) {
                        int id = sizes.get(rank)[0];
                        var fixture = layout(helper.getLevel(), id);
                        for (int mode = 0; mode < 3; mode++) simulate(fixture, id, mode);
                    }
                    helper.succeed();
                }
            });
        }
    }

    // Generated shell geometry, synthetic rock, dry ideal vertical impacts. No world writes.
    private static void simulate(TrialLayout fixture, int id, int mode) {
        var q = new TrialChamberGeometry(fixture.cargo);
        var pos = new BlockPos.MutableBlockPos();
        for (var c : q.survey) {
            int height = mode == 1 ? 110 + (int) (26 * Math.cos(c.x * .06)) : 64;
            for (int y = c.floor; y <= height; y++) {
                if (mode == 2 && Math.sin(.11 * c.x) + Math.cos(.08 * c.z) + Math.cos(.17 * y) > .9) continue;
                if (y > c.roof || !c.projected()) q.set(pos.set(c.x, y, c.z), true);
            }
        }
        var profile = GeodeImpactProfile.of(GeodeImpactProfile.STANDARD_RADIUS,
                StormGeodeSeed.power(StormSphere.CELLS.size()), false, 48);
        int total = q.remaining(), count = 0, peak = 0;
        long planner = 0;
        while (count < 500) {
            long now = System.nanoTime();
            var search = new SphereStrikePlanner(q, List.of());
            while (!search.advance(Long.MAX_VALUE)) {}
            var target = search.best();
            planner += System.nanoTime() - now;
            if (target == null || !SphereStrikePlanner.worthRound(target.gain(), peak)) break;
            peak = Math.max(peak, target.gain());
            var shape = BlastShape.ground(Vec3.atBottomCenterOf(target.hit().above()), profile, ++count);
            for (var p : BlockPos.betweenClosed(shape.minX(), shape.shapeMinY(), shape.minZ(),
                    shape.maxX(), shape.shapeMaxY(), shape.maxZ()))
                if (q.rock(p) && shape.contains(p, 6)) q.set(p, false);
        }
        CreateManaIndustry.LOGGER.info("TrialSim seed={} terrain={} total={} rounds={} remaining={} plannerMs={}",
                314159 + id, mode, total, count, q.remaining(), planner / 1e6);
        if (count == 0 || count == 500 || q.remaining() >= total / 2)
            throw new IllegalStateException("No effective Sphere progress");
    }
}
