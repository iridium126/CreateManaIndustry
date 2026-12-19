package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlock;
import com.iridium126.createmanaindustry.mixin.allaystorm.StormGeodeFeaturesAccessor;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.worldgen.placement.CavePlacements;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.GeodeConfiguration;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.HeightRangePlacement;
import net.minecraft.world.level.levelgen.placement.InSquarePlacement;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.RarityFilter;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import net.minecraft.world.phys.Vec3;

/** Read-only replay of the vanilla decorator and the natural layers, before material placement. */
final class StormGeodeSeed {
    static final int RANGE = 128;
    private static final int MAX_OFFSET = 32;
    final long seed;
    final int bottom, top, step, index;
    final PlacedFeature feature;
    final GeodeConfiguration config;

    private StormGeodeSeed(ServerLevel level, int step, int index, PlacedFeature feature, GeodeConfiguration config) {
        this(level.getSeed(), level.getMinBuildHeight(), level.getMaxBuildHeight(), step, index, feature, config);
    }

    StormGeodeSeed(long seed, int bottom, int top, int step, int index, PlacedFeature feature, GeodeConfiguration config) {
        this.seed = seed;
        this.bottom = bottom;
        this.top = top;
        this.step = step;
        this.index = index;
        this.feature = feature;
        this.config = config;
    }

    static StormGeodeSeed forLevel(ServerLevel level) {
        var registry = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
        var holder = registry.getHolder(CavePlacements.AMETHYST_GEODE);
        if (holder.isEmpty()) return null;
        var feature = holder.get().value();
        var configured = feature.feature().value();
        if (configured.feature() != Feature.GEODE || !(configured.config() instanceof GeodeConfiguration config)
                || config.minGenOffset < -MAX_OFFSET || config.maxGenOffset > MAX_OFFSET) return null;
        var placement = feature.placement();
        if (placement.size() != 4 || !(placement.get(0) instanceof RarityFilter)
                || !(placement.get(1) instanceof InSquarePlacement)
                || !(placement.get(2) instanceof HeightRangePlacement)
                || !(placement.get(3) instanceof BiomeFilter)) return null;
        var generator = (StormGeodeFeaturesAccessor) level.getChunkSource().getGenerator();
        var steps = generator.cmi$geodeFeatures().get();
        for (int step = 0; step < steps.size(); step++) {
            int index = steps.get(step).features().indexOf(feature);
            if (index >= 0) return new StormGeodeSeed(level, step, index, feature, config);
        }
        return null;
    }

    int margin() {
        return Math.max(Math.abs(config.minGenOffset), Math.abs(config.maxGenOffset));
    }

    static boolean inRange(Vec3 point, Vec3 storm) {
        return horizontalDistanceSquared(point, storm) <= RANGE * RANGE;
    }

    static double horizontalDistanceSquared(Vec3 point, Vec3 storm) {
        double dx = point.x - storm.x;
        double dz = point.z - storm.z;
        return dx * dx + dz * dz;
    }

    Candidate candidate(ChunkPos chunk) {
        var random = new WorldgenRandom(new XoroshiroRandomSource(0));
        long decoration = random.setDecorationSeed(seed, chunk.getMinBlockX(), chunk.getMinBlockZ());
        random.setFeatureSeed(decoration, index, step);
        if (random.nextFloat() >= 1f / 24) return null;
        int x = chunk.getMinBlockX() + random.nextInt(16);
        int z = chunk.getMinBlockZ() + random.nextInt(16);
        int minY = bottom + 6;
        if (minY > 30) return null;
        int y = minY + random.nextInt(31 - minY);
        BlockPos origin = new BlockPos(x, y, z);

        int count = config.distributionPoints.sample(random);
        if (count < 1 || count > 32) return null;
        double scale = (double) count / config.outerWallDistance.getMaxValue();
        var layers = config.geodeLayerSettings;
        var cracks = config.geodeCrackSettings;
        double innerAir = 1 / Math.sqrt(layers.filling);
        double inner = 1 / Math.sqrt(layers.innerLayer + scale);
        double middle = 1 / Math.sqrt(layers.middleLayer + scale);
        double outer = 1 / Math.sqrt(layers.outerLayer + scale);
        double crackLimit = 1 / Math.sqrt(cracks.baseCrackSize + random.nextDouble() / 2 + (count > 3 ? scale : 0));
        boolean cracked = random.nextFloat() < cracks.generateCrackChance;
        var sources = new ArrayList<Point>(count);
        for (int i = 0; i < count; i++) {
            int dx = config.outerWallDistance.sample(random);
            int dy = config.outerWallDistance.sample(random);
            int dz = config.outerWallDistance.sample(random);
            sources.add(new Point(origin.offset(dx, dy, dz), config.pointOffset.sample(random)));
        }
        List<BlockPos> fissures = List.of();
        if (cracked) {
            int direction = random.nextInt(4);
            int length = count * 2 + 1;
            int dx = direction == 0 || direction == 2 ? length : 0;
            int dz = direction == 1 || direction == 2 ? length : 0;
            fissures = List.of(origin.offset(dx, 7, dz), origin.offset(dx, 5, dz), origin.offset(dx, 1, dz));
        }
        var noise = NormalNoise.create(new WorldgenRandom(new LegacyRandomSource(seed)), -4, 1);
        var shape = new Long2ByteOpenHashMap();
        var interior = new LongOpenHashSet();
        int[] counts = new int[4];
        long cx = 0, cy = 0, cz = 0;
        int total = 0;
        for (BlockPos pos : BlockPos.betweenClosed(origin.offset(config.minGenOffset, config.minGenOffset, config.minGenOffset),
                origin.offset(config.maxGenOffset, config.maxGenOffset, config.maxGenOffset))) {
            if (pos.getY() < bottom || pos.getY() >= top || Math.abs((pos.getX() >> 4) - chunk.x) > 1
                    || Math.abs((pos.getZ() >> 4) - chunk.z) > 1) continue;
            double n = noise.getValue(pos.getX(), pos.getY(), pos.getZ()) * config.noiseMultiplier;
            double density = 0;
            for (var source : sources) density += Mth.invSqrt(pos.distSqr(source.pos) + source.offset) + n;
            if (density < outer) continue;
            if (density >= innerAir) {
                interior.add(pos.asLong());
                continue;
            }
            if (cracked) {
                double crack = 0;
                for (BlockPos point : fissures) crack += Mth.invSqrt(pos.distSqr(point) + cracks.crackPointOffset) + n;
                if (crack >= crackLimit) {
                    interior.add(pos.asLong());
                    continue;
                }
            }
            byte group = (byte) (density >= inner ? 3 : density >= middle ? 2 : 1);
            shape.put(pos.asLong(), group);
            counts[group]++;
            cx += pos.getX();
            cy += pos.getY();
            cz += pos.getZ();
            total++;
        }
        if (total == 0 || !complete(counts, counts)) return null;
        return new Candidate(origin, new Vec3(.5 + (double) cx / total, .5 + (double) cy / total,
                .5 + (double) cz / total), shape, counts, interior);
    }

    static byte material(BlockState block) {
        if (block.is(Blocks.SMOOTH_BASALT)) return 1;
        if (block.is(Blocks.CALCITE)) return 2;
        if (block.is(Blocks.AMETHYST_BLOCK) || block.is(Blocks.BUDDING_AMETHYST)
                || block.getBlock() instanceof AmethystThrusterBlock) return 3;
        return 0;
    }

    static boolean crystal(BlockState block) {
        return block.is(Blocks.SMALL_AMETHYST_BUD) || block.is(Blocks.MEDIUM_AMETHYST_BUD)
                || block.is(Blocks.LARGE_AMETHYST_BUD) || block.is(Blocks.AMETHYST_CLUSTER);
    }

    static boolean complete(int[] baseline, int[] actual) {
        for (int group = 1; group <= 3; group++) {
            if (baseline[group] == 0 || 2 * actual[group] < baseline[group]) return false;
        }
        return true;
    }

    static final int MAX_POWER_BLOCKS = 1024;

    static float power(long blocks) {
        return 10 + 10 * Math.clamp((blocks - 128f) / (MAX_POWER_BLOCKS - 128), 0, 1);
    }

    private record Point(BlockPos pos, int offset) {}

    record Candidate(BlockPos origin, Vec3 center, Long2ByteOpenHashMap shape, int[] counts, LongSet interior) {}
}

