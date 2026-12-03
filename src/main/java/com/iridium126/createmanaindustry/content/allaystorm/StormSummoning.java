package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIAttachments;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.content.allaystorm.rift.RiftKnownEntities;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlockEntity;
import com.iridium126.createmanaindustry.content.burner.BurnerCaptures;
import com.iridium126.createmanaindustry.content.logistics.gpupackage.PackageAuthorityManager;
import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import com.iridium126.createmanaindustry.infrastructure.loading.OptionalModVersions;
import com.iridium126.createmanaindustry.mixin.allaystorm.StormLoadedChunks;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.logistics.box.PackageEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class StormSummoning {
    static final int POPULATION = 1024;
    private static final ResourceLocation BIOTECH_PORT = ResourceLocation.parse("create_biotech:allay_port");
    private static final Set<ServerLevel> IN_PROGRESS = new HashSet<>();
    enum Kind { VANILLA, BURNER, COURIER }
    record Result(int vanilla, int burners, int couriers) {
        int converted() { return vanilla + burners + couriers; }
    }
    record Source(Kind kind, String order, Vec3 position, UUID original, UUID token, CompoundTag state,
                  BooleanSupplier valid, Supplier<Runnable> stage, Runnable finish, ItemStack cargo) {}

    private StormSummoning() {}

    static Result summon(ServerLevel level, BlockPos anchor, Vec3 origin) {
        if (level.getData(CMIAttachments.STORM_DATA.get()).active || !IN_PROGRESS.add(level)) return null;
        try {
            return prepare(level, anchor, origin);
        } finally {
            IN_PROGRESS.remove(level);
        }
    }

    private static Result prepare(ServerLevel level, BlockPos anchor, Vec3 origin) {
        var sources = new ArrayList<Source>();
        boolean vanilla = ServerConfig.stormSummonConvertVanillaAllays;
        boolean burners = ServerConfig.stormSummonConvertBurnerAllays;
        boolean biotech = ServerConfig.stormSummonConvertBiotechAllays && OptionalModVersions.active(OptionalModVersions.CREATE_BIOTECH);
        if (vanilla || burners || biotech) {
            var entities = new LinkedHashMap<UUID, Entity>();
            var blocks = new ArrayList<BlockEntity>();
            var chunks = level.getChunkSource();
            for (var holder : ((StormLoadedChunks) chunks.chunkMap).cmi$loadedChunkHolders()) {
                var pos = holder.getPos();
                var chunk = chunks.getChunkNow(pos.x, pos.z);
                if (chunk == null) continue;
                if (burners || biotech) for (var blockPos : chunk.getBlockEntitiesPos()) {
                    var blockType = chunk.getBlockState(blockPos).getBlock();
                    if (!(burners && blockType instanceof AllayBurnerBlock)
                            && !(biotech && BuiltInRegistries.BLOCK.getKey(blockType).equals(BIOTECH_PORT))) continue;
                    var block = chunk.getBlockEntity(blockPos);
                    if (block != null) blocks.add(block);
                }
                for (var entity : RiftKnownEntities.column(level, pos)) {
                    if (entity instanceof Allay || burners && entity instanceof AbstractContraptionEntity)
                        entities.putIfAbsent(entity.getUUID(), entity);
                }
            }
            for (var entity : entities.values()) {
                if (vanilla && entity.getType() == EntityType.ALLAY && entity.isAlive() && loaded(level, entity.position())) {
                    sources.add(new Source(Kind.VANILLA, entity.getUUID().toString(), entity.position(),
                            entity.getUUID(), null, entity.saveWithoutId(new CompoundTag()),
                            () -> entity.isAlive() && loaded(level, entity.position()),
                            StormSummoning::unchanged, entity::discard, ItemStack.EMPTY));
                }
                if (burners && entity instanceof AbstractContraptionEntity contraption && contraption.isAlive())
                    collectMovingBurners(level, contraption, sources);
            }
            if (burners) for (var block : blocks)
                if (block instanceof AllayBurnerBlockEntity burner) collectBurner(level, burner, sources);
            if (biotech) {
                try {
                    StormBiotechConversions.collect(level, entities.values(), blocks, sources);
                } catch (LinkageError | RuntimeException exception) {
                    CreateManaIndustry.LOGGER.error("Cannot prepare Create-Biotech allays for the storm ritual", exception);
                    return null;
                }
            }
        }

        var selected = select(sources, origin);
        AllayStormManager.RitualStart ritual;
        try {
            ritual = AllayStormManager.prepareRitual(level, anchor, selected);
        } catch (RuntimeException failure) {
            CreateManaIndustry.LOGGER.warn("Cannot prepare member state for the storm ritual", failure);
            return null;
        }

        var drops = new ArrayList<PackageEntity>();
        for (var source : selected) {
            if (source.cargo().isEmpty()) continue;
            var at = source.position();
            var drop = PackageEntity.fromItemStack(level, at, source.cargo().copy());
            if (!PackageAuthorityManager.stageNativeDrop(level, drop)) {
                drops.forEach(Entity::discard);
                return null;
            }
            drops.add(drop);
        }
        if (level.getData(CMIAttachments.STORM_DATA.get()).active
                || selected.stream().anyMatch(source -> !source.valid().getAsBoolean())) {
            drops.forEach(Entity::discard);
            return null;
        }
        var undo = new ArrayList<Runnable>();
        for (var source : selected) {
            var rollback = source.valid().getAsBoolean() ? source.stage().get() : null;
            if (rollback == null) {
                for (int i = undo.size() - 1; i >= 0; i--) undo.get(i).run();
                drops.forEach(Entity::discard);
                return null;
            }
            undo.add(rollback);
        }
        for (var source : selected) {
            source.finish().run();
            if (source.token() != null) BurnerCaptures.get(level).consume(source.token());
        }
        for (var drop : drops) PackageAuthorityManager.commitNativeDrop(level, drop);
        AllayStormManager.startRitual(level, ritual);
        int[] counts = new int[Kind.values().length];
        for (var source : selected) counts[source.kind().ordinal()]++;
        return new Result(counts[0], counts[1], counts[2]);
    }

    static List<Source> select(List<Source> sources, Vec3 origin) {
        sources.sort(Comparator.comparingDouble((Source source) -> source.position().distanceToSqr(origin))
                .thenComparing(Source::order));
        var selected = new ArrayList<Source>();
        Set<UUID> tokens = new HashSet<>();
        Set<UUID> originals = new HashSet<>();
        for (var source : sources) {
            if (selected.size() == POPULATION) break;
            if (!source.valid().getAsBoolean()) continue;
            if (source.token() != null && tokens.contains(source.token())
                    || source.original() != null && originals.contains(source.original())) continue;
            selected.add(source);
            if (source.token() != null) tokens.add(source.token());
            if (source.original() != null) originals.add(source.original());
        }
        return selected;
    }

    static Runnable unchanged() {
        return () -> {};
    }

    private static void collectBurner(ServerLevel level, AllayBurnerBlockEntity burner, List<Source> sources) {
        if (burner.getHeatLevelFromBlock() == AllayBurnerBlock.HeatLevel.NONE) return;
        var pos = burner.getBlockPos();
        var token = burner.capturedAllay();
        var state = burner.getBlockState();
        var preferred = Vec3.atBottomCenterOf(pos.relative(state.getValue(AllayBurnerBlock.FACING))).add(0, .125, 0);
        var exit = StormMaterialization.landing(level, preferred);
        if (exit == null) exit = StormMaterialization.landing(level, Vec3.atBottomCenterOf(pos.above()));
        if (exit == null) return;
        addBurner(level, sources, "burner:" + pos.asLong(), exit, token,
                () -> !burner.isRemoved() && level.getBlockEntity(pos) == burner
                        && burner.getHeatLevelFromBlock() != AllayBurnerBlock.HeatLevel.NONE
                        && java.util.Objects.equals(token, burner.capturedAllay()), burner::stageStormExtraction,
                burner::finishStormExtraction);
    }

    private static void collectMovingBurners(ServerLevel level, AbstractContraptionEntity entity, List<Source> sources) {
        var contraption = entity.getContraption();
        if (contraption == null) return;
        for (var info : contraption.getBlocks().values()) {
            if (!(info.state().getBlock() instanceof AllayBurnerBlock)
                    || AllayBurnerBlock.getHeatLevelOf(info.state()) == AllayBurnerBlock.HeatLevel.NONE) continue;
            var local = info.pos();
            var cage = entity.toGlobalVector(Vec3.atCenterOf(local), 1);
            if (!loaded(level, cage)) continue;
            var outside = local.relative(info.state().getValue(AllayBurnerBlock.FACING));
            var exit = StormMaterialization.landing(level, entity.toGlobalVector(Vec3.atCenterOf(outside), 1));
            if (exit == null) continue;
            addBurner(level, sources, entity.getUUID() + ":" + local.asLong(), exit, BurnerCaptures.token(info.nbt()),
                    () -> entity.isAlive() && contraption.getBlocks().get(local) == info, () -> {
                        var state = info.state().setValue(AllayBurnerBlock.HEAT_LEVEL, AllayBurnerBlock.HeatLevel.NONE);
                        var tag = info.nbt() == null ? new CompoundTag() : info.nbt().copy();
                        tag.remove(BurnerCaptures.KEY);
                        tag.remove("fuelLevel");
                        tag.remove("burnTimeRemaining");
                        tag.remove("isCreative");
                        var empty = new StructureBlockInfo(local, state, tag);
                        updateMovingBurner(entity, empty);
                        return () -> updateMovingBurner(entity, info);
                    }, unchanged());
        }
    }

    private static void updateMovingBurner(AbstractContraptionEntity entity, StructureBlockInfo info) {
        for (var actor : entity.getContraption().getActors()) {
            if (!actor.getLeft().pos().equals(info.pos())) continue;
            actor.setLeft(info);
            actor.getRight().state = info.state();
            actor.getRight().blockEntityData = info.nbt();
        }
        entity.setBlock(info.pos(), info);
    }

    private static void addBurner(ServerLevel level, List<Source> sources, String order, Vec3 exit, UUID token,
                                  BooleanSupplier valid, Supplier<Runnable> stage, Runnable finish) {
        var capture = token == null ? null : BurnerCaptures.get(level).find(token);
        if (token != null && capture == null) return;
        sources.add(new Source(Kind.BURNER, order, exit, capture == null ? null : capture.original(),
                token, capture == null ? new CompoundTag() : capture.state(), valid, stage, finish, ItemStack.EMPTY));
    }

    static boolean loaded(ServerLevel level, Vec3 position) {
        var block = BlockPos.containing(position);
        return !level.isOutsideBuildHeight(block) && level.getWorldBorder().isWithinBounds(block) && level.hasChunkAt(block);
    }
}
