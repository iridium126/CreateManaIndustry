package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.rift.sable.RiftSableFreeze;
import com.mojang.authlib.GameProfile;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.serialization.SubLevelSerializer;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.Ticket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.neoforged.neoforge.common.util.FakePlayer;

@GameTestHolder("createmanaindustry")
@PrefixGameTestTemplate(false)
public final class StormSableBodiesGameTests {
    private static final boolean REQUIRE_TERRAIN_FILTER = Boolean.getBoolean("cmi.geode.requireTerrainFilter");
    private static final boolean EXPECT_TERRAIN_FALLBACK = Boolean.getBoolean("cmi.geode.expectTerrainFallback");

    @GameTest(template = "storm_combat_test", timeoutTicks = 40)
    public static void fixedSeedReplaysNaturalGeodeShell(GameTestHelper helper) {
        var level = helper.getLevel();
        var feature = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE)
                .getHolderOrThrow(net.minecraft.data.worldgen.placement.CavePlacements.AMETHYST_GEODE).value();
        var config = (net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration)
                feature.feature().value().config();
        var seed = new StormGeodeSeed(314159, -64, 320, 6, 17, feature, config);
        StormGeodeSeed.Candidate first = null;
        net.minecraft.world.level.ChunkPos origin = null;
        for (int x = -8; x < 8 && first == null; x++) for (int z = -8; z < 8 && first == null; z++) {
            origin = new net.minecraft.world.level.ChunkPos(x, z);
            first = seed.candidate(origin);
        }
        if (first == null) throw new IllegalStateException("Expected a deterministic vanilla geode candidate");
        var replay = seed.candidate(origin);
        helper.assertTrue(first.origin().equals(replay.origin()) && first.shape().equals(replay.shape()),
                "A fixed feature seed should produce the same shell");
        helper.assertTrue(!first.interior().isEmpty() && first.interior().equals(replay.interior())
                        && first.interior().longStream().noneMatch(first.shape()::containsKey),
                "The seed should reproduce the original interior separately from the shell");
        helper.assertTrue(StormGeodeSeed.complete(first.counts(), replay.counts()), "Every natural shell layer must exist");
        helper.succeed();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 60)
    public static void naturalGeodeReplayCoversEveryVanillaWrite(GameTestHelper helper) {
        var level = helper.getLevel();
        var feature = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.PLACED_FEATURE)
                .getHolderOrThrow(net.minecraft.data.worldgen.placement.CavePlacements.AMETHYST_GEODE).value();
        var configured = feature.feature().value();
        var config = (net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration) configured.config();
        var generator = level.getChunkSource().getGenerator();
        var placement = feature.placement();
        helper.assertTrue(placement.size() == 4
                        && placement.getLast() instanceof net.minecraft.world.level.levelgen.placement.BiomeFilter,
                "The replayed placement chain changed");
        long seed = 314159;
        int step = 6, index = 17;
        int bottom = Math.max(level.getMinBuildHeight(), generator.getMinY());
        int top = bottom + Math.min(level.getHeight(), generator.getGenDepth());
        var replay = new StormGeodeSeed(seed, bottom, top, step, index, feature, config);
        int compared = 0;
        for (int x = -20; x < 20; x++) for (int z = -20; z < 20; z++) {
            var chunk = new ChunkPos(x, z);
            var candidate = replay.candidate(chunk);
            if (candidate == null) continue;
            var random = new net.minecraft.world.level.levelgen.WorldgenRandom(
                    new net.minecraft.world.level.levelgen.XoroshiroRandomSource(0));
            random.setFeatureSeed(random.setDecorationSeed(seed, chunk.getMinBlockX(), chunk.getMinBlockZ()), index, step);
            var region = new GeodeWriteRegion(level, seed, chunk, bottom, top);
            var context = new net.minecraft.world.level.levelgen.placement.PlacementContext(region, generator,
                    java.util.Optional.empty());
            var origins = java.util.stream.Stream.of(new BlockPos(chunk.getMinBlockX(), 0, chunk.getMinBlockZ()));
            // The biome gate is verified separately by the site; every other modifier is replayed.
            for (var modifier : placement.subList(0, placement.size() - 1))
                origins = origins.flatMap(pos -> modifier.getPositions(context, random, pos));
            var placed = origins.toList();
            helper.assertTrue(placed.size() == 1 && placed.getFirst().equals(candidate.origin()),
                    "Replayed origin " + candidate.origin() + " diverged from vanilla " + placed);
            helper.assertTrue(configured.place(region, generator, random, candidate.origin()),
                    "Vanilla generation failed at " + candidate.origin());
            var written = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            for (var entry : region.writes.entrySet()) {
                var pos = entry.getKey();
                var state = entry.getValue();
                written.add(pos.asLong());
                byte group = candidate.shape().get(pos.asLong());
                if (group != 0) {
                    helper.assertTrue(StormGeodeSeed.material(state) == group,
                            "Replayed layer " + group + " at " + pos + " holds " + state);
                } else {
                    helper.assertTrue(candidate.interior().contains(pos.asLong()),
                            "Vanilla wrote " + state + " at " + pos + " outside the replayed footprint");
                    helper.assertTrue(state.isAir() || StormGeodeSeed.crystal(state),
                            "Replayed cavity at " + pos + " holds " + state);
                }
            }
            for (long key : candidate.shape().keySet())
                helper.assertTrue(written.contains(key), "Replayed shell at " + BlockPos.of(key) + " was never generated");
            compared++;
        }
        helper.assertTrue(compared >= 24, "Only " + compared + " natural geodes were compared");
        helper.succeed();
    }

    private static final class GeodeWriteRegion extends net.minecraft.server.level.WorldGenRegion {
        private final long seed;
        private final int bottom, top;
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> writes = new java.util.HashMap<>();

        GeodeWriteRegion(ServerLevel level, long seed, ChunkPos chunk, int bottom, int top) {
            super(level, null, net.minecraft.world.level.chunk.status.ChunkPyramid.GENERATION_PYRAMID
                            .getStepTo(net.minecraft.world.level.chunk.status.ChunkStatus.FEATURES),
                    new net.minecraft.world.level.chunk.ProtoChunk(chunk,
                            net.minecraft.world.level.chunk.UpgradeData.EMPTY, level,
                            level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME), null));
            this.seed = seed;
            this.bottom = bottom;
            this.top = top;
        }

        @Override public long getSeed() { return seed; }

        @Override public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos pos) {
            return writes.getOrDefault(pos, Blocks.STONE.defaultBlockState());
        }

        @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
            return getBlockState(pos).getFluidState();
        }

        @Override public boolean setBlock(BlockPos pos, net.minecraft.world.level.block.state.BlockState state,
                                         int flags, int recursion) {
            if (pos.getY() < bottom || pos.getY() >= top) return false;
            writes.put(pos.immutable(), state);
            return true;
        }
    }

    @GameTest(template = "storm_combat_test", batch = "storm_geode_impulse", timeoutTicks = 120)
    public static void geodeSableImpulseReachesLockedTargetAndReportsWorldContact(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.assertFalse(new StormStructureController(helper.getLevel()).available(),
                    "The geode attack must be unavailable without Sable");
            helper.succeed();
            return;
        }
        runSable(helper);
    }

    @GameTest(template = "storm_combat_test", batch = "storm_geode_impact", timeoutTicks = 420)
    public static void geodeLaunchIgnoresItsOwnShellAndExplodesOnTerrain(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.assertTrue(!REQUIRE_TERRAIN_FILTER && !EXPECT_TERRAIN_FALLBACK, "The Sable runtime fixture was not loaded");
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        // Keep physics close to the origin, where Rapier resolves substep motion accurately.
        var origin = new BlockPos(328, 224, 408);
        var originChunk = new ChunkPos(origin);
        var forced = new ArrayList<ChunkPos>();
        for (int x = originChunk.x - 3; x <= originChunk.x + 3; x++) {
            for (int z = originChunk.z - 3; z <= originChunk.z + 3; z++) {
                if (level.setChunkForced(x, z, true)) forced.add(new ChunkPos(x, z));
                level.getChunk(x, z);
            }
        }
        var roof = origin.above(2);
        var roofBlocks = BlockPos.betweenClosed(roof.offset(-1, 0, -1), roof.offset(1, 0, 1));
        if (REQUIRE_TERRAIN_FILTER)
            for (BlockPos p : roofBlocks) level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
        var landing = origin.offset(20, -18, 0);
        for (BlockPos p : BlockPos.betweenClosed(landing.offset(-6, -1, -6), landing.offset(6, -1, 6))) {
            level.setBlock(p, Blocks.STONE.defaultBlockState(), 3);
        }
        var shape = new Long2ByteOpenHashMap();
        var baseline = new int[4];
        for (BlockPos p : BlockPos.betweenClosed(origin.offset(-1, -1, -1), origin.offset(1, 1, 1))) {
            if (p.equals(origin)) continue;
            var state = switch (p.getY() - origin.getY()) {
                case -1 -> Blocks.AMETHYST_BLOCK.defaultBlockState();
                case 0 -> Blocks.CALCITE.defaultBlockState();
                default -> Blocks.SMOOTH_BASALT.defaultBlockState();
            };
            level.setBlock(p, state, 3);
            byte material = StormGeodeSeed.material(state);
            shape.put(p.asLong(), material);
            baseline[material]++;
        }
        var player = new FakePlayer(level, new GameProfile(UUID.randomUUID(), "GeodeVictim"));
        player.setGameMode(GameType.SURVIVAL);
        player.setNoGravity(true);
        var lockedTarget = Vec3.atBottomCenterOf(landing);
        player.setPos(lockedTarget);
        level.addNewPlayer(player);
        var shelter = landing.above(4);
        for (BlockPos pos : BlockPos.betweenClosed(shelter.offset(-2, 0, -2), shelter.offset(2, 0, 2)))
            level.setBlock(pos, Blocks.OBSIDIAN.defaultBlockState(), 3);

        var geodes = new StormStructureController(level);
        var rings = new StormRings();
        var reserved = new StormMemberRegistry();
        var ids = new AtomicInteger();
        var center = Vec3.atCenterOf(origin);
        var storm = AllayStormData.create(origin, 1024, level.getGameTime(), 9);
        var candidate = new StormGeodeSeed.Candidate(origin, center, shape, baseline, LongSet.of(origin.asLong()));
        helper.assertTrue(geodes.admit(candidate, ids.incrementAndGet(), level.getGameTime()), "Site was not admitted");
        var frames = new ArrayList<StormFormationPackets.Frame>();
        double[] clearanceAtCarry = {Double.NaN};
        var terrainEnabledAtCarry = new AtomicBoolean();
        var launchedBody = new java.util.concurrent.atomic.AtomicReference<StormSableBodies.Body>();
        Vec3[] lastPosition = {null};
        Vec3[] contact = {null};
        long[] carriedAt = {-1};
        helper.succeedWhen(() -> {
            if (carriedAt[0] >= 0 && level.getGameTime() == carriedAt[0] + 10)
                helper.assertTrue(!level.canSeeSky(player.blockPosition()), "The launch fixture must be sheltered during CARRY");
            if (carriedAt[0] >= 0 && level.getGameTime() == carriedAt[0] + 100) {
                helper.assertTrue(launchedBody.get() == null, "The geode launched at a sheltered player");
                for (BlockPos pos : BlockPos.betweenClosed(shelter.offset(-2, 0, -2), shelter.offset(2, 0, 2)))
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            }
            var current = launchedBody.get();
            if (current != null && !current.removed()) {
                lastPosition[0] = current.position();
                if (current.impact != null) contact[0] = current.impact;
            }
            geodes.tick(storm, center.add(0, 16, 0), List.of(player), java.util.Set.of(), reserved, (member, point, margin) -> {},
                    rings, ids::incrementAndGet, frame -> {
                        // Shaft visibility has its own lifecycle, independent of the projectile.
                        if (frame.phase() == StormFormationPackets.SHAFT_OPEN || frame.phase() == StormFormationPackets.SHAFT_CLOSE) return;
                        frames.add(frame);
                        if (frame.phase() == StormFormationPackets.LAUNCH)
                            launchedBody.set(StormSableBodies.find(level, frame.body()));
                        if (frame.phase() == StormFormationPackets.IMPACT)
                            helper.assertTrue(StormSableBodies.find(level, frame.body()) == null,
                                    "The Sable body was still registered when the impact was announced");
                        if (frame.phase() == StormFormationPackets.LIFT)
                            helper.assertTrue(!frame.seats().isEmpty() && frame.seats().stream()
                                            .allMatch(seat -> seat.state() == StormFormationPackets.OCCUPIED),
                                    "An unobserved geode did not seat its crew before lift");
                        if (frame.phase() == StormFormationPackets.LIFT && REQUIRE_TERRAIN_FILTER) {
                            for (BlockPos p : roofBlocks) level.setBlock(p, Blocks.OBSIDIAN.defaultBlockState(), 3);
                        }
                        if (frame.phase() == StormFormationPackets.CARRY) {
                            carriedAt[0] = level.getGameTime();
                            var body = StormSableBodies.find(level, frame.body());
                            clearanceAtCarry[0] = body.bounds().minY - frame.entrance().y;
                            terrainEnabledAtCarry.set(!body.ignoresStaticTerrain());
                        }
                    });
            var phases = frames.stream().map(StormFormationPackets.Frame::phase).toList();
            int impactIndex = phases.indexOf(StormFormationPackets.IMPACT);
            helper.assertTrue(impactIndex >= 0, "No impact after phases " + phases + ", last position "
                    + lastPosition[0] + ", contact " + contact[0]);
            helper.assertTrue(phases.subList(0, impactIndex + 1).equals(List.of(StormFormationPackets.GATHER, StormFormationPackets.LIFT,
                    StormFormationPackets.CARRY, StormFormationPackets.LAUNCH, StormFormationPackets.IMPACT)),
                    "Unexpected geode lifecycle " + phases);
            helper.assertTrue(clearanceAtCarry[0] > 1., "CARRY started before the shell cleared its shaft");
            helper.assertTrue(terrainEnabledAtCarry.get(), "CARRY still ignores terrain");
            if (REQUIRE_TERRAIN_FILTER)
                helper.assertTrue(level.getBlockState(roof).is(Blocks.OBSIDIAN), "Lifting did not preserve the static roof");
            var impact = frames.get(impactIndex);
            helper.assertTrue(Math.abs(impact.radius() - 1.5f) < .01f, "3x3 hollow Sable plot radius " + impact.radius());
            helper.assertTrue(Math.abs(impact.craterRadius() - 7.65f) < .01f && !impact.wet(),
                    "Impact lost its server dust radius " + impact.craterRadius());
            var shards = level.getEntitiesOfClass(GeodeFragmentEntity.class,
                    new net.minecraft.world.phys.AABB(impact.center(), impact.center()).inflate(6),
                    e -> impact.body().equals(e.body()));
            helper.assertTrue(shards.size() == 3, "Expected three world-space shell fragments, got " + shards.size());
            helper.assertTrue(StormGeodeSeed.horizontalDistanceSquared(impact.center(), lockedTarget) < 16,
                    "Geode missed the locked player position: " + impact.center());
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
            for (ChunkPos chunk : forced) level.setChunkForced(chunk.x, chunk.z, false);
        });
    }

    @GameTest(template = "storm_combat_test", batch = "storm_geode_carry_impact", timeoutTicks = 260)
    public static void geodeCarrySideImpactStopsControlAndReleasesTheCrew(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        // A wall left by an interrupted run raises the next shaft mouth in the persistent test world.
        var testPosition = helper.absolutePos(BlockPos.ZERO);
        var origin = new BlockPos(-1032 - 16 * Math.floorMod(testPosition.getX(), 64), 224,
                1032 + 16 * Math.floorMod(testPosition.getZ(), 64));
        var chunk = new ChunkPos(origin);
        boolean forced = level.setChunkForced(chunk.x, chunk.z, true);
        level.getChunk(chunk.x, chunk.z);
        level.setBlock(origin, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(origin.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(origin.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var geodes = new StormStructureController(level);
        var rings = new StormRings();
        var slots = new StormMemberRegistry();
        var ids = new AtomicInteger();
        int id = ids.incrementAndGet();
        var storm = AllayStormData.create(origin, 1024, level.getGameTime(), 9);
        var center = Vec3.atCenterOf(origin).add(0, 16, 0);
        helper.assertTrue(geodes.admit(candidate(origin, LongSet.of()), id, level.getGameTime()), "Site was not admitted");
        int startBudget = chaseBudget(geodes).occupied();
        var released = new BitSet();
        var events = new ArrayList<StormFormationPackets.Frame>();
        helper.succeedWhen(new Runnable() {
            StormSableBodies.Body body;
            int wallX;
            BlockPos wall;
            boolean spentSeat, installedWall, sawContact;
            long impactTick = -1;

            @Override
            public void run() {
                if (body != null && body.impact != null && !sawContact) {
                    sawContact = true;
                    helper.assertTrue(body.control == null, "The carry servo ran after terrain contact");
                    helper.assertTrue(Math.abs(body.impact.x - wallX) < .25, "Expected a side-wall contact: " + body.impact);
                }
                int first = events.size();
                geodes.tick(storm, center, List.of(), spentSeat ? java.util.Set.of(SEAT_OBSERVER) : java.util.Set.of(), slots,
                        (member, point, margin) -> released.set(member), rings, ids::incrementAndGet,
                        frame -> { if (frame.id() == id) events.add(frame); });
                for (int i = first; i < events.size(); i++) {
                    var frame = events.get(i);
                    if (frame.phase() == StormFormationPackets.LIFT && !spentSeat) {
                        spentSeat = true;
                        int member = frame.seats().getFirst().member();
                        storm.dead.set(member);
                        geodes.dead(member, slots);
                    }
                    if (frame.phase() == StormFormationPackets.CARRY && !installedWall && frame.seats().stream()
                            .anyMatch(seat -> seat.state() == StormFormationPackets.CHASE)) {
                        installedWall = true;
                        helper.assertTrue(chaseBudget(geodes).occupied() == startBudget + 1, "The chase permit was never acquired");
                        body = StormSableBodies.find(level, frame.body());
                        wallX = net.minecraft.util.Mth.floor(body.bounds().maxX) + 2;
                        wall = new BlockPos(wallX, (int) body.position().y, origin.getZ());
                        for (BlockPos pos : BlockPos.betweenClosed(wall.offset(0, -3, -4), wall.offset(0, 4, 4)))
                            level.setBlock(pos, Blocks.OBSIDIAN.defaultBlockState(), 3);
                        var controller = body.control;
                        body.control = step -> {
                            step.impulse(new Vec3(18, 0, 0).subtract(body.velocity()));
                            body.control = controller;
                        };
                    }
                }
                if (sawContact && impactTick < 0) {
                    helper.assertTrue(slots.mask().isEmpty() && released.cardinality() == 4,
                            "The first server update after contact did not release the full crew");
                    helper.assertTrue(chaseBudget(geodes).occupied() == startBudget, "CARRY impact leaked a chase permit");
                    var release = events.stream().filter(frame -> frame.phase() == StormFormationPackets.END).findFirst();
                    helper.assertTrue(release.isPresent(), "The client crew remained assigned while the blast was pending");
                    helper.assertTrue(release.orElseThrow().shaftRadius() == 0,
                            "The CARRY impact sent the crew back through the excavation shaft");
                }
                StormBlast.drain(level);
                long impacts = events.stream().filter(frame -> frame.phase() == StormFormationPackets.IMPACT).count();
                if (impacts == 1 && impactTick < 0) impactTick = level.getGameTime();
                helper.assertTrue(impactTick >= 0 && level.getGameTime() >= impactTick + 8,
                        "Waiting for CARRY impact after " + events.stream().map(StormFormationPackets.Frame::phase).toList()
                                + (events.isEmpty() ? "" : " entrance=" + events.getLast().entrance()));
                helper.assertTrue(impacts == 1 && events.stream().noneMatch(frame -> frame.phase() == StormFormationPackets.LAUNCH),
                        "CARRY impact emitted a launch or duplicate blast");
                var impact = events.stream().filter(frame -> frame.phase() == StormFormationPackets.IMPACT).findFirst().orElseThrow();
                helper.assertTrue(Math.abs(impact.center().x - wallX) < .25, "The blast did not use the wall contact point");
                for (BlockPos pos : BlockPos.betweenClosed(wall.offset(0, -3, -4), wall.offset(0, 4, 4)))
                    if (level.getBlockState(pos).is(Blocks.OBSIDIAN)) level.removeBlock(pos, false);
                geodes.unload();
                if (forced) level.setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static StormCarryCrew.ChaseBudget chaseBudget(StormStructureController geodes) {
        try {
            var getWork = StormStructureController.class.getDeclaredMethod("work");
            getWork.setAccessible(true);
            Object work = getWork.invoke(geodes);
            var chase = work.getClass().getDeclaredField("chase");
            chase.setAccessible(true);
            return (StormCarryCrew.ChaseBudget) chase.get(work);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inspect the fixture's active chase permits", exception);
        }
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 210)
    public static void geodeTerrainFilterPreservesOtherSublevelContacts(GameTestHelper helper) {
        if (!REQUIRE_TERRAIN_FILTER && !EXPECT_TERRAIN_FALLBACK) {
            helper.succeed();
            return;
        }
        helper.assertTrue(CreateManaIndustry.SABLE_ACTIVE, "The Sable runtime fixture was not loaded");
        // Use a scene the other geode tests have not reclassified yet.
        var level = java.util.Objects.requireNonNull(helper.getLevel().getServer().getLevel(Level.END));
        var testPosition = helper.absolutePos(BlockPos.ZERO);
        // Keep Rapier near the origin without reusing a previous failed run's saved bodies.
        var origin = new BlockPos(1032 + 16 * Math.floorMod(testPosition.getX(), 64), 224,
                1032 + 16 * Math.floorMod(testPosition.getZ(), 64));
        var chunk = new ChunkPos(origin);
        boolean forced = level.setChunkForced(chunk.x, chunk.z, true);
        level.getChunk(chunk.x, chunk.z);
        var roof = origin.above(2);
        var plate = origin.above(6);
        var restPosition = roof.offset(5, 1, 0);
        var plateBlocks = new ArrayList<BlockPos>();
        for (BlockPos p : BlockPos.betweenClosed(roof.offset(-2, 0, -2), roof.offset(2, 0, 2))) {
            level.setBlock(p, Blocks.STONE.defaultBlockState(), 3);
            var upper = p.above(4);
            level.setBlock(upper, Blocks.IRON_BLOCK.defaultBlockState(), 3);
            plateBlocks.add(upper);
        }
        level.setBlock(origin, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(restPosition.below(), Blocks.STONE.defaultBlockState(), 3);
        level.setBlock(restPosition, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        var lifting = StormSableBodies.assemble(level, origin, List.of(origin));
        var obstacle = StormSableBodies.assemble(level, plate, plateBlocks);
        var resting = StormSableBodies.assemble(level, restPosition, List.of(restPosition));
        lifting.retain(true);
        obstacle.retain(true);
        resting.retain(true);
        SableFixture.setObstacleFrozen(level, obstacle.id(), true);
        lifting.control = step -> {
            var change = new Vec3(0, 6, 0).subtract(lifting.velocity()).scale(3.25);
            step.impulse(change.subtract(step.gravity).scale(step.dt));
        };
        Runnable cleanup = () -> {
            lifting.remove();
            SableFixture.setObstacleFrozen(level, obstacle.id(), false);
            obstacle.remove();
            resting.remove();
            if (forced) level.setChunkForced(chunk.x, chunk.z, false);
        };
        helper.runAtTickTime(55, () -> {
            try {
                var bounds = lifting.bounds();
                helper.assertTrue(lifting.grounded && Math.abs(bounds.maxY - roof.getY()) < .15,
                        "Expected a live collision against the static roof before enabling the filter " + bounds);
                boolean enabled = lifting.ignoreStaticTerrain(true);
                helper.assertTrue(enabled == REQUIRE_TERRAIN_FILTER,
                        "Unexpected state of the CMI runtime terrain filter");
                lifting.armed = enabled;
                if (EXPECT_TERRAIN_FALLBACK) {
                    cleanup.run();
                    helper.succeed();
                }
            } catch (RuntimeException failure) {
                cleanup.run();
                throw failure;
            }
        });
        if (EXPECT_TERRAIN_FALLBACK) return;
        helper.runAtTickTime(110, () -> {
            try {
                var bounds = lifting.bounds();
                helper.assertTrue(bounds.minY > roof.getY() + 1.1, "The lifting body was stopped by static terrain " + bounds);
                helper.assertTrue(Math.abs(bounds.maxY - plate.getY()) < .15,
                        "The lifting body did not stop against the underside of the other sublevel " + bounds);
                helper.assertTrue(lifting.impact == null && lifting.control != null,
                        "An ordinary sublevel contact was reported as a terrain impact");
                helper.assertTrue(Math.abs(resting.bounds().minY - restPosition.getY()) < .15,
                        "Reclassifying terrain changed its collision with an ordinary sublevel");
                helper.assertTrue(lifting.ignoreStaticTerrain(false), "The native terrain filter could not be restored");
                lifting.armed = false;
                lifting.control = null;
                lifting.grounded = false;
            } catch (RuntimeException failure) {
                cleanup.run();
                throw failure;
            }
        });
        helper.runAtTickTime(165, () -> {
            try {
                helper.assertTrue(lifting.grounded && Math.abs(lifting.bounds().minY - roof.getY() - 1) < .15,
                        "The released body has not landed on the formerly ignored roof " + lifting.bounds());
            } finally {
                cleanup.run();
            }
            helper.succeed();
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 360)
    public static void unobservedDrillingAndLiftPreserveTheNaturalShell(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        BlockPos pos = helper.absolutePos(new BlockPos(3, 5, 3)).atY(235);
        BlockPos overhead = pos.above(3);
        BlockPos cargo = pos.east().south(), mouth = cargo.east(), crack = cargo.below(), outside = crack.east(2);
        BlockPos cavity = mouth.below(2);
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        level.setBlock(overhead, Blocks.WHITE_WOOL.defaultBlockState(), 3);
        level.setBlock(cargo, Blocks.CHEST.defaultBlockState(), 3);
        level.setBlock(mouth, Blocks.OAK_PLANKS.defaultBlockState(), 3);
        level.setBlock(crack, Blocks.COBBLESTONE.defaultBlockState(), 3);
        level.setBlock(outside, Blocks.BRICKS.defaultBlockState(), 3);
        ((ChestBlockEntity) level.getBlockEntity(cargo)).setItem(3, new ItemStack(Items.DIAMOND, 7));
        Vec3 center = Vec3.atCenterOf(pos);
        long start = level.getGameTime();
        var storm = AllayStormData.create(pos, 4096, start, 17);
        var rings = new StormRings();
        var geodes = new StormStructureController(level);
        var slots = new StormMemberRegistry();
        var ids = new java.util.concurrent.atomic.AtomicInteger();
        var bodyIds = new java.util.ArrayList<java.util.UUID>();
        var prepared = new java.util.concurrent.atomic.AtomicBoolean();
        var candidate = candidate(pos, LongSet.of(cargo.asLong(), mouth.asLong(), cavity.asLong()));
        helper.assertTrue(geodes.admit(candidate, ids.incrementAndGet(), start), "Could not reserve the synthetic geode");
        java.util.function.Consumer<StormFormationPackets.Frame> frames = frame -> {
            if (frame.phase() == StormFormationPackets.GATHER) {
                helper.assertTrue(level.isEmptyBlock(overhead), "Crew assembled before a logical ring cleared the shaft");
                helper.assertTrue(level.getBlockState(pos).is(Blocks.SMOOTH_BASALT)
                        && level.getBlockState(pos.east()).is(Blocks.CALCITE)
                        && level.getBlockState(pos.south()).is(Blocks.AMETHYST_BLOCK), "Excavation damaged the geode");
                prepared.set(true);
                level.setBlock(cavity.east(), Blocks.WATER.defaultBlockState(), 2);
            }
            if (frame.phase() == StormFormationPackets.LIFT) {
                helper.assertTrue(frame.seats().size() == 4 && frame.seats().stream()
                                .allMatch(seat -> seat.state() == StormFormationPackets.OCCUPIED),
                        "The unobserved lift must carry all four exterior seats");
                if (REQUIRE_TERRAIN_FILTER)
                    helper.assertTrue(StormSableBodies.find(level, frame.body()).ignoresStaticTerrain(),
                            "LIFT did not activate the terrain filter");
                bodyIds.add(frame.body());
            }
        };
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            Vec3 stormCenter = center.add(0, 54, 0);
            geodes.tick(storm, stormCenter, List.of(), java.util.Set.of(), slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            rings.tick(level, storm, stormCenter, List.of(), List.of(), slots, (m, point, margin) -> {},
                    StormNearbyRoster.lazy(storm, stormCenter, now + 4, slots.mask()), ids::incrementAndGet, packet -> {
                        helper.assertTrue(packet.frames().isEmpty(), "A logical ring created a visual frame");
                    });
            helper.assertTrue(prepared.get() && !bodyIds.isEmpty(), "The geode has not assembled");
            var body = StormSableBodies.find(level, bodyIds.getFirst());
            helper.assertTrue(body != null && body.position().y > pos.getY() + 1.5, "The assembled shell has not lifted");
            helper.assertTrue(level.getFluidState(cavity).isSource(), "Assembly did not refill the original interior air cell");
            helper.assertTrue(level.isEmptyBlock(cargo) && level.isEmptyBlock(mouth)
                            && level.getBlockState(crack).is(Blocks.COBBLESTONE)
                            && level.getBlockState(outside).is(Blocks.BRICKS),
                    "Cargo was left behind or the assembly crossed its footprint");
            var chestPos = body.plotAnchor().offset(cargo.subtract(pos));
            helper.assertTrue(level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest
                            && chest.getItem(3).is(Items.DIAMOND) && chest.getItem(3).getCount() == 7,
                    "The Sable plot lost the moved container or its inventory");
            storm.active = false;
            geodes.tick(storm, stormCenter, List.of(), java.util.Set.of(), slots, (m, point, margin) -> {},
                    rings, ids::incrementAndGet, frames);
            helper.assertTrue(!body.ignoresStaticTerrain(), "Aborting LIFT left terrain contacts disabled");
            checkReloadedPlot(helper, body, body.plotAnchor().offset(mouth.subtract(pos)), chestPos);
        });
    }

    private static void checkReloadedPlot(GameTestHelper helper, StormSableBodies.Body body,
                                           BlockPos removed, BlockPos chest) {
        var level = helper.getLevel();
        var added = body.plotAnchor().above();
        level.setBlock(removed, Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(added, Blocks.GOLD_BLOCK.defaultBlockState(), 3);
        var newBody = SableFixture.reload(helper, level, body);
        var current = newBody.blocks();
        helper.assertTrue(current.contains(chest) && current.contains(added) && !current.contains(removed),
                "The reloaded plot inventory ignored block changes");
        newBody.remove();
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 340)
    public static void recoveredGeodeKeepsGatherTargetsInItsWorldPose(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var origin = helper.absolutePos(new BlockPos(3, 4, 3)).atY(247);
        for (BlockPos p : BlockPos.betweenClosed(origin.offset(-6, -1, -6), origin.offset(6, -1, 6)))
            level.setBlock(p, Blocks.OBSIDIAN.defaultBlockState(), 3);
        level.setBlock(origin, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(origin.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(origin.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var body = StormSableBodies.assemble(level, origin, List.of(origin, origin.east(), origin.south()));
        body.retain(true);
        var moved = body.position().add(2, 0, -2);
        SableFixture.teleport(level, body.id(), moved);

        var tag = new net.minecraft.nbt.CompoundTag();
        tag.putLong("Origin", origin.asLong());
        tag.putLongArray("Shape", new long[]{origin.asLong(), origin.east().asLong(), origin.south().asLong()});
        tag.putByteArray("Groups", new byte[]{1, 2, 3});
        tag.putIntArray("Baseline", new int[]{0, 1, 1, 1});
        body.persist(tag);

        var storm = AllayStormData.create(origin, StormAttackKind.GEODE.minMembers(), level.getGameTime(), 19);
        var geodes = new StormStructureController(level);
        var rings = new StormRings();
        var reserved = new StormMemberRegistry();
        var ids = new AtomicInteger();
        var gathered = new java.util.concurrent.atomic.AtomicReference<StormFormationPackets.Frame>();
        helper.succeedWhen(() -> {
            geodes.tick(storm, moved.add(0, 10, 0), List.of(), java.util.Set.of(SEAT_OBSERVER), reserved, (member, at, margin) -> {},
                    rings, ids::incrementAndGet, frame -> {
                        if (frame.phase() == StormFormationPackets.GATHER && !frame.seats().isEmpty() && body.id().equals(frame.body())) gathered.set(frame);
                    });
            var sent = gathered.get();
            helper.assertTrue(sent != null, "The existing geode did not enter GATHER");
            var wire = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), level.registryAccess());
            StormFormationPackets.Frame frame;
            try {
                StormFormationPackets.Frame.CODEC.encode(wire, sent);
                frame = StormFormationPackets.Frame.CODEC.decode(wire);
            } finally {
                wire.release();
            }
            var plotAnchor = Vec3.atLowerCornerOf(body.plotAnchor());
            helper.assertTrue(frame.body().equals(body.id()) && plotAnchor.distanceTo(frame.naturalAnchor()) > 100,
                    "The restored frame confused the plot anchor and the natural anchor");
            helper.assertTrue(frame.seats().stream().allMatch(seat -> body.transform(plotAnchor.add(seat.local()))
                            .distanceTo(frame.center()) < frame.radius() + 1),
                    "A restored seat escaped the body's world bounds");
            geodes.unload();
            body.remove();
        });
    }

    @GameTest(template = "storm_combat_test", batch = "storm_geode_resume", timeoutTicks = 260)
    public static void airborneGeodeRestoresItsCrew(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) { helper.succeed(); return; }
        var level = helper.getLevel();
        var origin = new BlockPos(888, 224, 888);
        var chunk = new ChunkPos(origin);
        boolean forced = level.setChunkForced(chunk.x, chunk.z, true);
        level.getChunk(chunk.x, chunk.z);
        level.setBlock(origin, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(origin.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(origin.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var storm = AllayStormData.create(origin, 1024, level.getGameTime(), 9);
        var center = Vec3.atCenterOf(origin).add(0, 16, 0);
        var slots = new StormMemberRegistry();
        var ids = new AtomicInteger(1);
        var rings = new StormRings();
        var first = new StormStructureController(level);
        helper.assertTrue(first.admit(candidate(origin, LongSet.of()), 1, level.getGameTime()), "Site not admitted");
        helper.succeedWhen(new Runnable() {
            StormStructureController attack = first;
            StormSableBodies.Body loaded;
            long resumed;

            public void run() {
                var frames = new ArrayList<StormFormationPackets.Frame>();
                attack.tick(storm, center, List.of(), java.util.Set.of(), slots, (m, p, r) -> {}, rings,
                        ids::incrementAndGet, frames::add);
                if (loaded == null) {
                    var carry = frames.stream().filter(f -> f.phase() == StormFormationPackets.CARRY && f.id() == 1)
                            .findFirst().orElse(null);
                    helper.assertTrue(carry != null, "Waiting for lift");
                    var body = StormSableBodies.find(level, carry.body());
                    var original = (BitSet) slots.mask().clone();
                    attack.unload();
                    helper.assertTrue(body.control == null && !body.armed && SableFixture.ticketed(level, body.id()),
                            "Unload must retain the flight ticket but detach the old controller");
                    loaded = SableFixture.reload(helper, level, body);
                    slots.clear();
                    attack = new StormStructureController(level);
                    frames.clear();
                    attack.resumeFlights(storm, center, slots, ids::incrementAndGet, frames::add);
                    var restored = frames.stream().filter(f -> loaded.id().equals(f.body())).findFirst().orElseThrow();
                    helper.assertTrue(restored.initial() && restored.phase() == StormFormationPackets.CARRY
                            && !original.isEmpty() && original.equals(slots.mask()) && carry.seats().equals(restored.seats()),
                            "Reload lost the occupied members or assigned a fresh pursuit");
                    frames.clear();
                    attack.resumeFlights(storm, center, slots, ids::incrementAndGet, frames::add);
                    helper.assertTrue(frames.isEmpty() && SableFixture.ticketed(level, loaded.id()),
                            "Restoring twice duplicated the crew or lost the flight ticket");
                    resumed = level.getGameTime();
                }
                helper.assertTrue(level.getGameTime() - resumed >= 20, "Waiting for resumed physics");
                helper.assertTrue(loaded.control != null && loaded.armed && loaded.position().y > origin.getY(),
                        "The reloaded carrier lost its controller or fell");
                var saved = loaded.data().copy();
                attack.stopStorm(StormIdentity.of(level, storm), slots, frames::add);
                helper.assertTrue(loaded.control == null && !loaded.armed && slots.mask().isEmpty()
                        && !loaded.data().contains(StormBodyFlight.KEY) && !SableFixture.ticketed(level, loaded.id()),
                        "Storm stop leaked a controller, crew, saved flight or ticket");
                attack.unload();
                loaded.persist(saved.copy());
                loaded.retain(true);
                var replacement = AllayStormData.create(origin, 1024, level.getGameTime(), 10);
                var next = new StormStructureController(level);
                next.resumeFlights(replacement, center, slots, ids::incrementAndGet, frames::add);
                helper.assertTrue(slots.mask().isEmpty() && !loaded.data().contains(StormBodyFlight.KEY)
                        && !SableFixture.ticketed(level, loaded.id()), "New storm inherited the old flight");
                next.unload();
                loaded.persist(saved);
                loaded.retain(true);
                StormSableBodies.cancelDisabledFlights(level);
                helper.assertTrue(!loaded.data().contains(StormBodyFlight.KEY)
                        && !SableFixture.ticketed(level, loaded.id()) && loaded.data().contains("Shape"),
                        "Disabling attacks left an orphan flight or discarded the shell");
                loaded.remove();
                if (forced) level.setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    // The GameTest registry loads the outer class even when Sable is absent.
    private static final class SableFixture {
        static boolean ticketed(ServerLevel level, UUID id) {
            var ticket = SubLevelContainer.getContainer(level).getAllTickets().get(id);
            return ticket != null && ticket.tickets().size() == 1;
        }

        static void setObstacleFrozen(ServerLevel level, UUID id, boolean frozen) {
            var sub = (ServerSubLevel) SubLevelContainer.getContainer(level).getSubLevel(id);
            if (frozen) RiftSableFreeze.lock(sub);
            else RiftSableFreeze.unlock(sub, false);
        }

        static StormSableBodies.Body reload(GameTestHelper helper, ServerLevel level, StormSableBodies.Body body) {
            var container = SubLevelContainer.getContainer(level);
            var sub = (ServerSubLevel) container.getSubLevel(body.id());
            var saved = SubLevelSerializer.fromData(SubLevelSerializer.toData(sub, List.of()).fullTag().copy());
            body.remove();
            container.processSubLevelRemovals();
            var reloaded = SubLevelSerializer.fullyLoad(level, saved);
            helper.assertTrue(reloaded != null, "Sable could not reload the saved geode");
            return StormSableBodies.find(level, reloaded.getUniqueId());
        }

        static void teleport(ServerLevel level, UUID id, Vec3 moved) {
            var container = SubLevelContainer.getContainer(level);
            var sub = (ServerSubLevel) container.getSubLevel(id);
            var turn = new org.joml.Quaterniond().rotationY(Math.PI / 2);
            var point = new org.joml.Vector3d(moved.x, moved.y, moved.z);
            container.physicsSystem().getPipeline().teleport(sub, point, turn);
            sub.logicalPose().position().set(point);
            sub.logicalPose().orientation().set(turn);
            sub.updateLastPose();
        }
    }

    // Keep the timed observer handoff and live terrain edits isolated from concurrent fixtures.
    @GameTest(template = "storm_combat_test", timeoutTicks = 160, batch = "geode_edited_roster")
    public static void editedSeatsRequireFreshThreeQuarterCrewReadiness(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var pos = helper.absolutePos(new BlockPos(3, 4, 3)).atY(251);
        var added = pos.north();
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var center = Vec3.atCenterOf(pos).add(0, 30, 0);
        var storm = AllayStormData.create(pos, 4096, level.getGameTime(), 36);
        var rings = new StormRings();
        var geodes = new StormStructureController(level);
        var ids = new AtomicInteger();
        var slots = new StormMemberRegistry();
        var gatherings = new ArrayList<StormFormationPackets.Frame>();
        var lifts = new ArrayList<StormFormationPackets.Frame>();
        helper.assertTrue(geodes.admit(candidate(pos, LongSet.of(added.asLong())), ids.incrementAndGet(),
                level.getGameTime()), "Could not reserve test geode");
        long[] changed = {-1, -1};
        UUID alternate = new UUID(0, 2);
        helper.succeedWhen(() -> {
            long now = level.getGameTime();
            UUID viewer = changed[1] >= 0 && now == changed[1] + 5 ? alternate : SEAT_OBSERVER;
            geodes.tick(storm, center, List.of(), java.util.Set.of(viewer), slots, (member, point, margin) -> {}, rings, ids::incrementAndGet,
                    frame -> {
                        if (frame.phase() == StormFormationPackets.GATHER && !frame.seats().isEmpty()) gatherings.add(frame);
                        if (frame.phase() == StormFormationPackets.LIFT) lifts.add(frame);
                    });
            if (gatherings.size() == 1 && changed[0] < 0) {
                helper.assertTrue(gatherings.getFirst().seats().size() == 4, "Expected four original seats");
                level.setBlock(added, Blocks.BRICKS.defaultBlockState(), 3);
                geodes.terrainChanged(added);
                changed[0] = now;
            }
            if (gatherings.size() == 2 && changed[1] < 0) {
                var old = gatherings.getFirst();
                var fresh = gatherings.getLast();
                helper.assertTrue(old.id() != fresh.id() && fresh.seats().size() == 3, "The roster was not replaced");
                confirmSeats(geodes, old, old.seats().size());
                changed[1] = now;
            }
            if (changed[1] >= 0 && now == changed[1] + 2) {
                helper.assertTrue(lifts.isEmpty(), "Readiness from the old roster started the lift");
                confirmSeats(geodes, gatherings.getLast(), 2);
            }
            if (changed[1] >= 0 && now == changed[1] + 4) {
                helper.assertTrue(lifts.isEmpty(), "Two of three seats passed the 90 percent gate");
                confirmSeats(geodes, gatherings.getLast(), 3);
            }
            // A -> B -> A with the same three members. Replaying the old A report,
            // sending the current revision as B or setting an invalid bit must all fail.
            if (changed[1] >= 0 && now == changed[1] + 6) {
                var fresh = gatherings.getLast();
                confirmSeats(geodes, gatherings.get(1), 3);
                geodes.ready(alternate, List.of(new StormFormationPackets.Arrival(fresh.id(), fresh.revision(), new long[]{7})));
                geodes.ready(SEAT_OBSERVER, List.of(new StormFormationPackets.Arrival(fresh.id(), fresh.revision(), new long[]{15})));
            }
            if (changed[1] >= 0 && now == changed[1] + 8) {
                helper.assertTrue(lifts.isEmpty() && gatherings.size() >= 4
                        && gatherings.getLast().revision() > gatherings.get(1).revision()
                        && gatherings.getLast().seats().size() == 3, "Stale election report or missing full roster");
                confirmSeats(geodes, gatherings.getLast(), 3);
            }
            helper.assertTrue(!lifts.isEmpty() && changed[1] >= 0 && now > changed[1] + 8
                    && gatherings.size() >= 4, "The revised geode is not lifted, rosters=" + gatherings.size() + ", revision tick=" + changed[1]);
            storm.active = false;
            geodes.tick(storm, center, List.of(), java.util.Set.of(), slots, (member, point, margin) -> {}, rings, ids::incrementAndGet,
                    frame -> {});
            StormSableBodies.find(level, lifts.getFirst().body()).remove();
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 40)
    public static void geodeRefillReachesExistingAirButRespectsWaterHeadAndObstacles(GameTestHelper helper) {
        var level = helper.getLevel();
        var entry = helper.absolutePos(new BlockPos(3, 4, 3)).atY(257);
        var air = entry.east();
        var above = air.above();
        var barrier = air.east();
        var closed = barrier.east();
        var lava = entry.south(4);
        level.setBlock(entry.west(), Blocks.WATER.defaultBlockState(), 2);
        level.setBlock(barrier, Blocks.BEDROCK.defaultBlockState(), 2);
        level.setBlock(lava.west(), Blocks.LAVA.defaultBlockState(), 2);
        helper.assertTrue(StormBlast.refillGeode(level, LongSet.of(entry.asLong(), air.asLong(), above.asLong(),
                barrier.asLong(), closed.asLong(), lava.asLong()), () -> {}), "No connected refill was queued");
        helper.succeedWhen(() -> {
            StormBlast.drain(level);
            helper.assertTrue(level.getFluidState(entry).isSource() && level.getFluidState(air).isSource(),
                    "The refill did not spread to existing interior air");
            helper.assertTrue(level.isEmptyBlock(above) && level.isEmptyBlock(closed) && level.isEmptyBlock(lava),
                    "The refill crossed the water head, barrier, or lava source");
        });
    }

    @GameTest(template = "storm_combat_test", timeoutTicks = 180)
    public static void waitingShaftReleasesTicketsAndReplacementsKeepTheirLanes(GameTestHelper helper) {
        if (!CreateManaIndustry.SABLE_ACTIVE) {
            helper.succeed();
            return;
        }
        var level = helper.getLevel();
        var pos = new BlockPos(648, 224, 648);
        var chunk = new ChunkPos(pos);
        boolean forced = level.setChunkForced(chunk.x, chunk.z, true);
        level.getChunk(chunk.x, chunk.z);
        level.setBlock(pos, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        level.setBlock(pos.east(), Blocks.CALCITE.defaultBlockState(), 3);
        level.setBlock(pos.south(), Blocks.AMETHYST_BLOCK.defaultBlockState(), 3);
        var center = Vec3.atCenterOf(pos);
        var storm = AllayStormData.create(pos, 1024, level.getGameTime(), 26);
        var geodes = new StormStructureController(level);
        var rings = new StormRings();
        var ids = new AtomicInteger();
        int site = ids.incrementAndGet();
        var slots = new StormMemberRegistry();
        for (int i = 3; i < storm.count; i++) slots.hold(i);
        var frames = new ArrayList<StormFormationPackets.Frame>();
        var survivors = new ArrayList<StormFormationPackets.Seat>();
        var tickets = chunkTickets(level);
        helper.assertTrue(geodes.admit(candidate(pos, LongSet.of()), site, level.getGameTime()), "Could not admit test shaft");
        helper.succeedWhen(new Runnable() {
            boolean heldTicket, reacquiredTooEarly;
            long releasedAt = -1;

            @Override
            public void run() {
                long now = level.getGameTime();
                geodes.tick(storm, center, List.of(), java.util.Set.of(SEAT_OBSERVER), slots, (member, point, margin) -> {}, rings,
                        ids::incrementAndGet, frame -> {
                            if (frame.phase() == StormFormationPackets.GATHER && frame.id() == site && !frame.seats().isEmpty())
                                frames.add(frame);
                        });
                boolean holdsTicket = tickets.get(chunk.toLong()) instanceof Collection<?> entries
                        && entries.stream().anyMatch(entry -> entry instanceof Ticket<?> ticket
                                && ticket.getType().toString().equals("cmi_storm_geode"));
                if (releasedAt < 0) {
                    heldTicket |= holdsTicket;
                    if (heldTicket && !holdsTicket) releasedAt = now;
                }
                helper.assertTrue(releasedAt >= 0, "A completed shaft held its ticket while the crew was unavailable");
                if (now <= releasedAt + 12) {
                    reacquiredTooEarly |= holdsTicket || !frames.isEmpty();
                    if (now == releasedAt + 12) for (int i = 3; i < storm.count; i++) slots.drop(i);
                    helper.assertTrue(false, "Waiting for the crew deficit to end");
                }
                helper.assertTrue(!reacquiredTooEarly, "The shaft resumed while it was still short of crew");
                helper.assertTrue(!frames.isEmpty() && holdsTicket, "The shaft did not reload and gather when enough crew became available");
                var original = frames.getFirst().seats();
                helper.assertTrue(original.size() == 4, "Expected four exterior seats");
                var missing = original.getFirst();
                if (survivors.isEmpty()) {
                    storm.dead.set(missing.member());
                    geodes.dead(missing.member(), slots);
                    geodes.snapshot(StormIdentity.of(level, storm), frame -> {
                        if (frame.id() == site) survivors.addAll(frame.seats());
                    });
                }
                helper.assertTrue(survivors.equals(original.subList(1, original.size())), "A sparse snapshot renumbered surviving lanes");
                helper.assertTrue(frames.size() >= 2, "Waiting for a replacement");
                var replacement = frames.getLast().seats();
                helper.assertTrue(replacement.size() == original.size()
                                && replacement.getFirst().member() != missing.member()
                                && replacement.getFirst().lane() == missing.lane()
                                && replacement.subList(1, replacement.size()).equals(survivors),
                        "The replacement did not inherit its seat's original lane");
                storm.active = false;
                geodes.tick(storm, center, List.of(), java.util.Set.of(SEAT_OBSERVER), slots, (member, point, margin) -> {}, rings,
                        ids::incrementAndGet, frame -> {});
                if (forced) level.setChunkForced(chunk.x, chunk.z, false);
            }
        });
    }

    private static final UUID SEAT_OBSERVER = new UUID(0, 1);

    private static void confirmSeats(StormStructureController geodes, StormFormationPackets.Frame frame, int count) {
        var bits = new BitSet();
        for (int i = 0; i < Math.min(count, frame.seats().size()); i++) bits.set(frame.seats().get(i).lane());
        geodes.ready(SEAT_OBSERVER, List.of(new StormFormationPackets.Arrival(frame.id(), frame.revision(), bits.toLongArray())));
    }

    private static Long2ObjectMap<?> chunkTickets(ServerLevel level) {
        try {
            var field = DistanceManager.class.getDeclaredField("tickets");
            field.setAccessible(true);
            return (Long2ObjectMap<?>) field.get(level.getChunkSource().chunkMap.getDistanceManager());
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Cannot inspect the fixture's chunk tickets", exception);
        }
    }

    private static StormGeodeSeed.Candidate candidate(BlockPos pos, LongSet interior) {
        var shape = new Long2ByteOpenHashMap();
        shape.put(pos.asLong(), (byte) 1);
        shape.put(pos.east().asLong(), (byte) 2);
        shape.put(pos.south().asLong(), (byte) 3);
        return new StormGeodeSeed.Candidate(pos, Vec3.atCenterOf(pos), shape, new int[]{0, 1, 1, 1}, interior);
    }

    private static void runSable(GameTestHelper helper) {
        var level = helper.getLevel();
        helper.assertTrue(StormSableBodies.ready(level), "Expected a Sable Rapier body");
        // GameTestServer picks a random site up to ten million blocks away.
        // Rapier's single-precision translations lose substep movement at those coordinates.
        // Keep the launch body and target clear of terrain-section seams.
        BlockPos pos = new BlockPos(194, 193, 216);
        var forced = new java.util.ArrayList<net.minecraft.world.level.ChunkPos>();
        for (int x = 11; x <= 13; x++) for (int z = 12; z <= 13; z++) {
            if (level.setChunkForced(x, z, true)) forced.add(new net.minecraft.world.level.ChunkPos(x, z));
            level.getChunk(x, z);
        }
        for (BlockPos ground : BlockPos.betweenClosed(pos.offset(-3, -4, -3), pos.offset(15, -4, 3)))
            level.setBlock(ground, Blocks.STONE.defaultBlockState(), 3);
        for (BlockPos rock : List.of(pos, pos.east(), pos.south(), pos.above()))
            level.setBlock(rock, Blocks.SMOOTH_BASALT.defaultBlockState(), 3);
        var body = StormSableBodies.assemble(level, pos, List.of(pos, pos.east(), pos.south(), pos.above()));
        body.retain(true);
        double startingHeight = body.position().y;
        var fired = new java.util.concurrent.atomic.AtomicBoolean();
        var steps = new java.util.concurrent.atomic.AtomicInteger();
        Vec3 locked = Vec3.atBottomCenterOf(pos.offset(10, -3, 0));
        body.control = step -> {
            // Rapier commits the freshly assembled mass properties in its first native step.
            if (steps.incrementAndGet() <= 2) return;
            Vec3 from = body.position();
            Vec3 aim = locked.add(0, from.y - body.bounds().minY + .25, 0);
            var shot = StormGeodeMotion.solve(from, aim, step.gravity, step.drag, step.dt, 3, 72);
            if (shot == null) throw new IllegalStateException("No trajectory for the unobstructed fixture");
            step.impulse(shot.velocity().subtract(body.velocity()));
            body.control = null;
            body.armed = true;
            fired.set(true);
        };
        helper.runAtTickTime(8, () ->
                helper.assertTrue(body.position().y > startingHeight + 1,
                        "A mass-scaled impulse did not lift the body. fired=" + fired.get() + ", removed=" + body.removed()
                                + ", start=" + startingHeight + ", current=" + body.position() + ", velocity=" + body.velocity()));
        helper.succeedWhen(() -> {
            helper.assertTrue(body.impact != null && body.impact.y < startingHeight - 2,
                    "No static world contact was reported");
            helper.assertTrue(StormGeodeSeed.horizontalDistanceSquared(body.impact, locked) < 4,
                    "Impact " + body.impact + " missed locked position " + locked);
            body.remove();
            for (var chunk : forced) level.setChunkForced(chunk.x, chunk.z, false);
        });
    }
}
