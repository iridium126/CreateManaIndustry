package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.mixin.allaystorm.TrialPaletteAccessor;
import com.iridium126.createmanaindustry.mixin.allaystorm.TrialPoolAccessor;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CopperBulbBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/** Read-only ownership index. Never place templates or use their NBT as cargo. */
final class TrialLayout {
    record Piece(BlockPos origin, Rotation rotation, List<StructureTemplate.StructureBlockInfo> cells) {}
    record Expected(Block block, int piece) {
        boolean matches(BlockState live) {
            return live.is(block) || block instanceof CopperBulbBlock && live.getBlock() instanceof CopperBulbBlock;
        }
    }

    static Structure structure(ServerLevel level) {
        return level.registryAccess().registryOrThrow(Registries.STRUCTURE).get(BuiltinStructures.TRIAL_CHAMBERS);
    }

    static boolean valid(StructureStart start, Structure vanilla) {
        if (start == null || !start.isValid() || start.getStructure() != vanilla
                || start.getPieces().size() < 2 || start.getPieces().size() > 2048) return false;
        var b = start.getBoundingBox();
        return b.getXSpan() <= 256 && b.getZSpan() <= 256 && b.getYSpan() <= 192;
    }

    // Resolve only a few templates per level tick. Vanilla 1.21.1 uses rigid single elements.
    // Missing resources and unsupported data pack elements invalidate the entire start.
    static Piece read(ServerLevel level, StructureStart start, int index) {
        if (!(start.getPieces().get(index) instanceof PoolElementStructurePiece piece)
                || !(piece.getElement() instanceof SinglePoolElement single)
                || single.getProjection() != StructureTemplatePool.Projection.RIGID) return null;
        var name = ((TrialPoolAccessor) single).cmi$trialTemplate().left().orElse(null);
        if (name == null || !name.getNamespace().equals("minecraft")
                || !name.getPath().startsWith("trial_chambers/")) return null;
        var template = level.getStructureManager().get(name).orElse(null);
        if (template == null) return null;
        var palettes = ((TrialPaletteAccessor) template).cmi$trialPalettes();
        if (palettes.size() != 1) return null;
        return new Piece(piece.getPosition(), piece.getRotation(), palettes.getFirst().blocks());
    }

    final Long2ObjectOpenHashMap<Expected> cells = new Long2ObjectOpenHashMap<>();

    final ArrayList<BlockPos> cargo = new ArrayList<>();
    final ArrayList<BlockPos> bricks = new ArrayList<>();

    // The palettes belong to finished vanilla templates. Only read them, in placement order.
    final int pieceCount;

    TrialLayout(List<Piece> pieces) {
        pieceCount = pieces.size();

        for (int i = 0; i < pieces.size(); i++) {
            var piece = pieces.get(i);
            for (var info : piece.cells) {
                Block block = info.state().getBlock();
                if (block == Blocks.JIGSAW) {
                    String state = info.nbt().getString("final_state");
                    int end = state.indexOf('[');
                    var key = ResourceLocation.parse(end < 0 ? state : state.substring(0, end));
                    block = BuiltInRegistries.BLOCK.getOptional(key).orElseThrow();
                }
                if (block == Blocks.STRUCTURE_VOID || block == Blocks.STRUCTURE_BLOCK) continue;
                var local = StructureTemplate.transform(info.pos(), Mirror.NONE, piece.rotation, BlockPos.ZERO);
                long key = piece.origin.offset(local).asLong();
                if (block.defaultBlockState().isAir()) cells.remove(key);
                else cells.put(key, new Expected(block, i));
            }
        }
    }

    void accept(BlockPos pos, Expected cell) {
        cargo.add(pos);
        if (cell.block == Blocks.TUFF_BRICKS) bricks.add(pos);
    }

    boolean complete() {
        return !bricks.isEmpty();
    }
}
