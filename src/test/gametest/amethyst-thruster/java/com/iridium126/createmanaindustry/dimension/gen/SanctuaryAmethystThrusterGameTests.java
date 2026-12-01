package com.iridium126.createmanaindustry.dimension.gen;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

@GameTestHolder(CreateManaIndustry.MODID)
@PrefixGameTestTemplate(false)
public final class SanctuaryAmethystThrusterGameTests {
    @GameTest(template = "amethyst_thruster_test")
    public static void sanctuaryReplaysOneThrusterPerCrackAcrossChunks(GameTestHelper helper) {
        var forward = new AllvrSanctuaryGenerator(137, 63, Blocks.WATER.defaultBlockState());
        var reverse = new AllvrSanctuaryGenerator(137, 63, Blocks.WATER.defaultBlockState());
        var chunkKeys = new LinkedHashSet<Long>();
        for (var site : forward.network.geodes()) {
            int minX = ((int) Math.floor(site.x() - 22)) >> 4;
            int minZ = ((int) Math.floor(site.z() - 22)) >> 4;
            int maxX = ((int) Math.floor(site.x() + 22)) >> 4;
            int maxZ = ((int) Math.floor(site.z() + 22)) >> 4;
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) chunkKeys.add(ChunkPos.asLong(x, z));
            }
        }
        var forwardChunks = new HashMap<Long, ProtoChunk>();
        for (long key : chunkKeys) forwardChunks.put(key, generate(helper, forward, new ChunkPos(key)));
        var reversed = new ArrayList<>(chunkKeys);
        Collections.reverse(reversed);
        var reverseChunks = new HashMap<Long, ProtoChunk>();
        for (long key : reversed) reverseChunks.put(key, generate(helper, reverse, new ChunkPos(key)));

        var thrusters = findThrusters(forwardChunks);
        helper.assertTrue(thrusters.equals(findThrusters(reverseChunks)), "Chunk order changed the sanctuary thrusters");
        int expected = Boolean.getBoolean("cmi.amethystThruster.expectSable") ? forward.network.geodes().size() : 0;
        helper.assertTrue(thrusters.size() == expected,
                "Expected " + expected + " seeded sanctuary thrusters, found " + thrusters);
        for (BlockPos pos : thrusters.keySet()) {
            long chunk = ChunkPos.asLong(pos);
            var state = forwardChunks.get(chunk).getBlockState(pos);
            var front = pos.relative(state.getValue(AmethystThrusterBlock.FACING));
            helper.assertTrue(forwardChunks.get(ChunkPos.asLong(front)).getBlockState(front).isAir(),
                    "Sanctuary structure blocked the nozzle at " + pos);
            var pending = forwardChunks.get(chunk).getBlockEntityNbt(pos);
            helper.assertTrue(pending != null && pending.getString("id").equals("DUMMY")
                            && pending.equals(reverseChunks.get(chunk).getBlockEntityNbt(pos)),
                    "Missing or order-dependent sanctuary block entity at " + pos);
            var level = helper.getLevel();
            var promotedChunk = new LevelChunk(level, forwardChunks.get(chunk), null);
            var entity = promotedChunk.getBlockEntity(pos);
            helper.assertTrue(entity != null && entity.getBlockState() == state,
                    "Promoting the protochunk lost the thruster block entity");
            var saved = entity.saveWithFullMetadata(level.registryAccess());
            var restored = BlockEntity.loadStatic(pos, state, saved, level.registryAccess());
            helper.assertTrue(restored != null && restored.getBlockState() == state,
                    "A replayed sanctuary thruster did not survive a block entity reload");
        }
        helper.succeed();
    }

    private static ProtoChunk generate(GameTestHelper helper, AllvrSanctuaryGenerator generator, ChunkPos pos) {
        var level = helper.getLevel();
        var chunk = new ProtoChunk(pos, UpgradeData.EMPTY, level,
                level.registryAccess().registryOrThrow(Registries.BIOME), null);
        generator.sculpt(chunk, true);
        generator.structures(level, chunk);
        generator.decorate(chunk);
        return chunk;
    }

    private static Map<BlockPos, Direction> findThrusters(Map<Long, ProtoChunk> chunks) {
        var result = new HashMap<BlockPos, Direction>();
        var pos = new BlockPos.MutableBlockPos();
        for (var chunk : chunks.values()) {
            int x0 = chunk.getPos().getMinBlockX();
            int z0 = chunk.getPos().getMinBlockZ();
            for (int y = -32; y <= 32; y++) {
                for (int z = z0; z < z0 + 16; z++) {
                    for (int x = x0; x < x0 + 16; x++) {
                        var state = chunk.getBlockState(pos.set(x, y, z));
                        if (state.getBlock() instanceof AmethystThrusterBlock) {
                            result.put(pos.immutable(), state.getValue(AmethystThrusterBlock.FACING));
                        }
                    }
                }
            }
        }
        return result;
    }
}
