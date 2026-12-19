package com.iridium126.createmanaindustry.content.allaystorm;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.content.kinetics.belt.BeltBlock;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/** Local glass.nbt cells, excluding motors, generated controllers and saved BE data.
 * StormChain controls the output lever after installation. */
final class StormGlass {
    private static final Map<Rotation,Map<BlockPos,BlockState>> LAYOUT = layouts();

    private static void add(Map<BlockPos,BlockState> map, String name, String properties, BlockPos... cells) {
        var tag = new CompoundTag();
        tag.putString("Name",name);
        var props = new CompoundTag();
        if (!properties.isEmpty()) for (String pair : properties.split(",")) {
            int i = pair.indexOf('=');
            props.putString(pair.substring(0,i),pair.substring(i+1));
        }
        tag.put("Properties",props);
        var state = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(),tag);
        if (state.isAir()) throw new IllegalStateException("Missing factory block " + name);
        for (var cell : cells) map.put(cell,state);
    }

    private static Map<Rotation,Map<BlockPos,BlockState>> layouts() {
        var map = new LinkedHashMap<BlockPos,BlockState>();
        add(map, "minecraft:smooth_basalt", "", new BlockPos(0,4,1), new BlockPos(0,4,4), new BlockPos(1,4,0), new BlockPos(1,4,2), new BlockPos(1,4,3), new BlockPos(1,4,5), new BlockPos(2,4,1), new BlockPos(2,4,4));
        add(map, "minecraft:lever", "face=wall,powered=false,facing=east", new BlockPos(2,0,5));
        add(map, "minecraft:lava", "level=0", new BlockPos(1,4,1), new BlockPos(1,4,4));
        add(map, "minecraft:lever", "face=wall,powered=true,facing=north", new BlockPos(4,4,4));
        add(map, "minecraft:barrel", "facing=down,open=false", new BlockPos(1,0,4));
        add(map, "create:packager", "powered=false,facing=south,linked=false", new BlockPos(1,0,5));
        add(map, "create:smart_chute", "powered=false", new BlockPos(1,1,4));
        add(map, "create:package_frogport", "", new BlockPos(1,1,5));
        add(map, "create:encased_chain_drive", "part=start,axis=y,axis_along_first=true", new BlockPos(4,1,3));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=end,facing=west,slope=horizontal", new BlockPos(4,1,4));
        add(map, "create:encased_chain_drive", "part=end,axis=z,axis_along_first=true", new BlockPos(5,1,3));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=pulley,facing=west,slope=horizontal", new BlockPos(5,1,4));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=middle,facing=west,slope=horizontal", new BlockPos(6,1,4), new BlockPos(7,1,4));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=start,facing=west,slope=horizontal", new BlockPos(8,1,4));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=end,facing=north,slope=horizontal", new BlockPos(1,2,1));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=start,facing=north,slope=horizontal", new BlockPos(1,2,2));
        add(map, "create:item_drain", "", new BlockPos(1,2,3));
        add(map, "create:weighted_ejector", "waterlogged=false,facing=north", new BlockPos(1,2,4));
        add(map, "create:item_vault", "large=false,axis=z", new BlockPos(2,2,1), new BlockPos(2,2,2), new BlockPos(2,2,3), new BlockPos(2,2,4), new BlockPos(3,2,1), new BlockPos(3,2,2), new BlockPos(3,2,3), new BlockPos(3,2,4), new BlockPos(2,3,1), new BlockPos(2,3,2), new BlockPos(2,3,3), new BlockPos(2,3,4), new BlockPos(3,3,1), new BlockPos(3,3,2), new BlockPos(3,3,3), new BlockPos(3,3,4));
        add(map, "create:gearbox", "axis=y", new BlockPos(3,2,5));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=start,facing=east,slope=horizontal", new BlockPos(3,2,6));
        add(map, "create:gearbox", "axis=z", new BlockPos(4,2,3), new BlockPos(4,2,5), new BlockPos(4,4,5));
        add(map, "create:andesite_belt_funnel", "waterlogged=false,powered=false,shape=retracted,facing=east", new BlockPos(4,2,4));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=middle,facing=east,slope=horizontal", new BlockPos(4,2,6), new BlockPos(5,2,6), new BlockPos(6,2,6));
        add(map, "create:crushing_wheel", "axis=x", new BlockPos(5,2,3), new BlockPos(5,2,5), new BlockPos(6,2,3), new BlockPos(6,2,5), new BlockPos(7,2,3), new BlockPos(7,2,5), new BlockPos(8,2,3), new BlockPos(8,2,5), new BlockPos(5,4,5), new BlockPos(6,4,5), new BlockPos(7,4,5), new BlockPos(8,4,5));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=end,facing=east,slope=horizontal", new BlockPos(7,2,6));
        add(map, "create:depot", "waterlogged=false", new BlockPos(8,2,6));
        add(map, "create:brass_belt_funnel", "waterlogged=false,powered=false,shape=pushing,facing=west", new BlockPos(1,3,1), new BlockPos(1,3,4));
        add(map, "minecraft:barrel", "facing=up,open=false", new BlockPos(3,3,6));
        add(map, "create:gantry_carriage", "facing=north,axis_along_first=false", new BlockPos(4,3,3));
        add(map, "create:gantry_shaft", "powered=true,part=single,facing=east", new BlockPos(4,3,4));
        add(map, "create:gantry_carriage", "facing=south,axis_along_first=false", new BlockPos(4,3,5));
        add(map, "create:brass_belt_funnel", "waterlogged=false,powered=false,shape=retracted,facing=east", new BlockPos(4,3,6));
        add(map, "create:andesite_belt_funnel", "waterlogged=false,powered=false,shape=pulling,facing=south", new BlockPos(5,3,6), new BlockPos(6,3,6), new BlockPos(7,3,6), new BlockPos(8,3,6));
        add(map, "create:shaft", "waterlogged=false,axis=y", new BlockPos(4,4,3));
        add(map, "create:encased_fan", "facing=down", new BlockPos(1,5,1), new BlockPos(1,5,4));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=end,facing=west,slope=sideways", new BlockPos(1,5,3));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=middle,facing=west,slope=sideways", new BlockPos(2,5,3), new BlockPos(3,5,3));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=start,facing=west,slope=sideways", new BlockPos(4,5,3));
        add(map, "create:chain_conveyor", "", new BlockPos(4,5,5));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=end,facing=north,slope=sideways", new BlockPos(1,6,1));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=middle,facing=north,slope=sideways", new BlockPos(1,6,2));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=pulley,facing=north,slope=sideways", new BlockPos(1,6,3));
        add(map, "create:belt", "casing=false,waterlogged=false,glowing=false,part=start,facing=north,slope=sideways", new BlockPos(1,6,4));
        var layouts = new EnumMap<Rotation,Map<BlockPos,BlockState>>(Rotation.class);
        for (var turn : Rotation.values()) {
            var rotated = new LinkedHashMap<BlockPos,BlockState>();
            map.forEach((cell,state) -> {
                // Mirror the pair across the return belt to use the opposite gearbox.
                if (AllBlocks.ENCASED_CHAIN_DRIVE.has(state)
                        && turn.rotate(Direction.SOUTH).getAxisDirection()==Direction.AxisDirection.NEGATIVE)
                    cell = cell.south(2);
                rotated.put(cell.rotate(turn),state.rotate(turn));
            });
            layouts.put(turn,rotated);
        }
        return layouts;
    }

    static void layout(StormMachine m) {
        LAYOUT.get(m.rotation).forEach((offset,state) -> m.targets.put(m.anchor.offset(offset),state));
        m.input = m.p(3,3,6);
        m.output = m.p(1,0,4);
        for (int x=5;x<=8;x++) {
            m.controllers.add(m.p(x,2,4));
            m.controllers.add(m.p(x,3,5));
        }
        // Only reserve access and the open slow-belt / drain path. Other template
        // air may contain shell, player blocks or unrelated machinery.
        m.clear.add(m.p(1,3,2));
        m.clear.add(m.p(1,3,3));
        m.clear.add(m.p(3,3,7));
        m.clear.add(m.p(1,0,3));
    }

    private static boolean filter(ServerLevel level, BlockPos pos, Item item, int count, boolean upTo) {
        var be = level.getBlockEntity(pos);
        if (be == null) return false;
        var tag = be.saveWithoutMetadata(level.registryAccess());
        tag.put("Filter",new ItemStack(item).save(level.registryAccess()));
        tag.putInt("FilterAmount",count);
        tag.putBoolean("UpTo",upTo);
        be.loadWithComponents(tag,level.registryAccess());
        be.setChanged();
        return true;
    }

    static boolean configure(ServerLevel level, StormMachine m) {
        if (!filter(level,m.p(1,3,1),Items.SAND,16,false)
                || !filter(level,m.p(1,3,4),Items.SAND,63,false)
                || !filter(level,m.p(1,1,4),Items.GLASS,64,true)) return false;
        var ejector = level.getBlockEntity(m.p(1,2,4));
        if (ejector == null) return false;
        var tag = ejector.saveWithoutMetadata(level.registryAccess());
        tag.putInt("HorizontalDistance",1);
        tag.putInt("VerticalDistance",0);
        tag.putInt("ScrollValue",1024);
        tag.putString("State","CHARGED");
        ejector.loadWithComponents(tag,level.registryAccess());
        ejector.setChanged();
        for (var entry : m.targets.entrySet())
            if (AllBlocks.BELT.has(entry.getValue())) BeltBlock.initBelt(level,entry.getKey());
        return true;
    }
}
