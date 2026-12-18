package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIBlocks;
import com.iridium126.createmanaindustry.content.burner.AllayBurnerBlock;
import com.iridium126.createmanaindustry.content.fluids.mist.MistFieldStore;
import com.iridium126.createmanaindustry.content.kinetics.kineticatomizer.KineticAtomizerBlockEntity;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.infrastructure.config.AllConfigs;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import static net.minecraft.core.Direction.*;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.AXIS;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING;
import static net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING;

/** Coordinates relative to a single support. Only the targets may be written. */
final class StormMachine {
    enum Kind { CRUSH, MIX, MIST, SMELT, WASH }
    record Station(StormArrival.Role role, BlockPos port, BlockPos seat, int sign) {}

    final Kind kind;
    final Rotation rotation;
    final BlockPos anchor;
    final Set<BlockPos> support = new LinkedHashSet<>(), clear = new LinkedHashSet<>();
    final Map<BlockPos, BlockState> targets = new LinkedHashMap<>();
    final List<Station> stations = new ArrayList<>();
    BlockPos input, output, controller, nozzle;
    int generation;

    BlockPos p(int x, int y, int z) {
        return anchor.offset(new BlockPos(x, y, z).rotate(rotation));
    }

    private void crank(int x, int y, int z, Direction face, int sign) {
        var port = p(x,y,z);
        var facing = rotation.rotate(face);
        targets.put(port, AllBlocks.HAND_CRANK.getDefaultState().setValue(FACING, facing));
        if (facing.getAxisDirection() != face.getAxisDirection()) sign = -sign;
        station(StormArrival.Role.CRANK, port, port.relative(facing), sign);
    }

    private void station(StormArrival.Role role, BlockPos port, BlockPos seat, int sign) {
        stations.add(new Station(role, port, seat, sign));
        clear.add(seat);
    }

    boolean fan() { return kind == Kind.WASH || kind == Kind.SMELT; }

    StormMachine(Kind kind, BlockPos anchor, Rotation rotation) {
        this.kind = kind;
        this.anchor = anchor;
        this.rotation = rotation;
        var north = rotation.rotate(NORTH);
        var east = rotation.rotate(EAST);
        switch (kind) {
            case CRUSH -> {
                for (int y = -2; y <= 2; y++) support.add(p(0,y,0));
                input = p(0,2,-1);
                output = p(0,-2,-1);
                controller = p(0,0,-1);
                var barrel = Blocks.BARREL.defaultBlockState().setValue(FACING, north);
                targets.put(output, barrel);
                targets.put(input, barrel);
                for (int side : new int[]{-1,1}) {
                    support.add(p(side,0,0));
                    targets.put(p(0,side,-1), AllBlocks.CHUTE.getDefaultState());
                    targets.put(p(side,0,-1), AllBlocks.CRUSHING_WHEEL.getDefaultState().setValue(AXIS, north.getAxis()));
                    crank(side,0,-2,NORTH,side);
                }
                clear.add(input.relative(north));
                clear.add(output.relative(north));
            }
            case MIX -> {
                for (int y = 0; y <= 3; y++) support.add(p(0,y,0));
                for (int y = 2; y <= 3; y++) support.add(p(1,y,0));
                var burner = p(0,0,-1);
                targets.put(burner, CMIBlocks.ALLAY_BURNER.getDefaultState()
                        .setValue(AllayBurnerBlock.HEAT_LEVEL, AllayBurnerBlock.HeatLevel.NONE)
                        .setValue(HORIZONTAL_FACING, north));
                input = output = p(0,1,-1);
                targets.put(input, AllBlocks.BASIN.getDefaultState());
                targets.put(p(0,3,-1), AllBlocks.MECHANICAL_MIXER.getDefaultState());
                targets.put(p(1,3,-1), AllBlocks.COGWHEEL.getDefaultState().setValue(AXIS, Direction.Axis.Y));
                crank(1,2,-1,DOWN,1);
                clear.add(p(0,2,-1));
                clear.add(input.relative(north));
                station(StormArrival.Role.BURNER, burner, burner.relative(north), 0);
            }
            case MIST -> {
                // mist.nbt relative to (3,5,0). Only the tank may pierce the original shell.
                for (int x=0; x<2; x++) for (int z=0; z<2; z++) support.add(p(x,0,z));
                for (int y=-5; y<=2; y++) for (int x=-3; x<0; x++) for (int z=0; z<3; z++)
                    targets.put(p(x,y,z), AllBlocks.FLUID_TANK.getDefaultState());
                input = p(-1,1,1);
                nozzle = p(1,1,1);
                targets.put(p(0,1,1), AllBlocks.MECHANICAL_PUMP.getDefaultState().setValue(FACING, east));
                targets.put(nozzle, CMIBlocks.KINETIC_ATOMIZER.getDefaultState().setValue(FACING, east));
                for (int x=0; x<2; x++)
                    targets.put(p(x,1,0), AllBlocks.COGWHEEL.getDefaultState().setValue(AXIS, east.getAxis()));
                crank(2,1,0,EAST,1);
            }
            case SMELT, WASH -> {
                for (int z = 0; z < 4; z++) support.add(p(0,0,z));
                support.add(p(-1,1,1));
                support.add(p(1,1,1));
                input = output = p(0,1,0);
                targets.put(input, AllBlocks.DEPOT.getDefaultState());
                targets.put(p(0,1,2), AllBlocks.ENCASED_FAN.getDefaultState().setValue(FACING, north));
                crank(0,1,3,SOUTH,-1);
                targets.put(p(0,1,1), (kind == Kind.WASH ? Blocks.WATER : Blocks.LAVA).defaultBlockState());
                clear.add(input.above());
                clear.add(p(0,2,1));
                clear.add(p(0,2,2));
                clear.add(p(0,2,3));
            }
        }
    }

    boolean reaches(StormMachine mixer) {
        int radius = KineticAtomizerBlockEntity.computeRadius(AllConfigs.server().kinetics.maxRotationSpeed.get());
        return MistFieldStore.concentration(Math.sqrt(nozzle.distSqr(mixer.input)), radius) >= .1f;
    }

    Set<BlockPos> occupied() {
        var cells = new HashSet<>(targets.keySet());
        if (controller != null) cells.add(controller);
        cells.addAll(clear);
        return cells;
    }

    boolean fits(ServerLevel level, StormGeodeSable.Body body, Set<BlockPos> outside,
                 Set<BlockPos> natural, Set<BlockPos> locked) {
        for (var p : support)
            if (!body.owns(p) || !level.isLoaded(p) || locked.contains(p)
                    || !level.getBlockState(p).isSolidRender(level, p)) return false;
        for (var p : occupied()) {
            if (!body.owns(p) || !level.isLoaded(p) || locked.contains(p)) return false;
            var state = level.getBlockState(p);
            if (kind == Kind.MIST && targets.containsKey(p) && AllBlocks.FLUID_TANK.has(targets.get(p))) {
                if (!state.isAir() && (!natural.contains(p) || state.hasBlockEntity())) return false;
                for (var dir : Direction.values()) {
                    var adjacent = p.relative(dir);
                    if (!targets.containsKey(adjacent) && body.owns(adjacent) && level.isLoaded(adjacent)
                            && AllBlocks.FLUID_TANK.has(level.getBlockState(adjacent))) return false;
                }
                continue;
            }
            if (!state.isAir()) {
                if (!fan() || !targets.containsKey(p) || !natural.contains(p) || state.hasBlockEntity()
                        || !state.isSolidRender(level,p) || !outside.contains(p.above())) return false;
            } else if (!outside.contains(p)) return false;
        }
        return true;
    }

    // Sample actual container transitions once a second. A blocked output or
    // a stalled kinetic network is not evidence that more machines are needed.
    int previousOutput, throughput, idle, nuggets, glass;
    boolean overloaded;
    void sample(ServerLevel level) {
        if (output == null) return;
        var inventory = level.getBlockEntity(output) instanceof com.simibubi.create.content.processing.basin.BasinBlockEntity basin
                ? basin.getOutputInventory()
                : level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK,output,UP);
        if (inventory == null) return;
        int amount = 0;
        for (int i=0; i<inventory.getSlots(); i++) {
            var stack = inventory.getStackInSlot(i);
            if (stack.isEmpty() || kind == Kind.SMELT && stack.is(net.minecraft.world.item.Items.SAND)
                    || kind == Kind.WASH && stack.is(net.minecraft.world.item.Items.GRAVEL)) continue;
            amount += stack.getCount();
        }
        int produced = Math.max(0,amount-previousOutput);
        previousOutput = amount;
        throughput = (throughput * 7 + produced * 8) / 8;
        idle = produced > 0 ? 0 : Math.min(120,idle+1);
    }

    boolean intact(ServerLevel level) {
        if (controller != null && !level.getBlockState(controller).isAir()
                && !AllBlocks.CRUSHING_WHEEL_CONTROLLER.has(level.getBlockState(controller))) return false;
        for (var p : support) if (!level.isLoaded(p) || !level.getBlockState(p).isSolidRender(level,p)) return false;
        for (var entry : targets.entrySet()) {
            var p = entry.getKey();
            if (!level.isLoaded(p)) return false;
            var actual = level.getBlockState(p);
            var state = entry.getValue();
            if (!actual.is(state.getBlock()) || state.liquid() && !actual.getFluidState().isSource()) return false;
            if (state.hasProperty(HORIZONTAL_FACING) && state.getValue(HORIZONTAL_FACING) != actual.getValue(HORIZONTAL_FACING)) return false;
            if (state.hasProperty(AXIS) && state.getValue(AXIS) != actual.getValue(AXIS)) return false;
            if (state.hasProperty(FACING) && state.getValue(FACING) != actual.getValue(FACING)) return false;
        }
        for (var p : clear) if (!level.getBlockState(p).isAir()) return false;
        return true;
    }
}
