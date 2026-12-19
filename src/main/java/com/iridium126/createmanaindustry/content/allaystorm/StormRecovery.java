package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.CMIFluids;
import com.iridium126.createmanaindustry.CreateManaIndustry;
import com.iridium126.createmanaindustry.compat.hexcasting.HexCompat;
import com.iridium126.createmanaindustry.content.kinetics.kineticatomizer.KineticAtomizerBlockEntity;
import com.iridium126.createmanaindustry.content.fluids.CMIFluidConversions;
import com.iridium126.createmanaindustry.mixin.allaystorm.create.*;
import com.simibubi.create.content.fluids.tank.FluidTankBlockEntity;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.chute.ChuteBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.EjectorBlockEntity;
import com.simibubi.create.content.logistics.packagePort.frogport.FrogportBlockEntity;
import com.simibubi.create.content.logistics.packager.PackagerBlockEntity;
import com.simibubi.create.content.logistics.vault.ItemVaultBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import java.util.List;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandlerModifiable;
import static net.minecraft.world.item.Items.*;

/** Sweep actual inventory owners once, excluding render copies and structural blocks. */
final class StormRecovery {
    private final StormWarehouse.Recovery hands;
    private int moved;

    StormRecovery(StormWarehouse stock,int[] crew) {
        hands=stock.new Recovery(crew);
    }

    static long mediaBlocks(StormFactory factory) {
        if (factory==null) return 0;
        long mb=0;
        for (var machine : factory.machines) if (machine.kind==StormMachine.Kind.MIST) {
            for (var pos : machine.targets.keySet()) {
                var be=factory.level.getBlockEntity(pos);
                if (be==null || be.isRemoved()) continue;
                net.neoforged.neoforge.fluids.FluidStack fluid;
                if (be instanceof FluidTankBlockEntity tank && tank.isController())
                    fluid=tank.getTankInventory().getFluid();
                else if (be instanceof KineticAtomizerBlockEntity nozzle) {
                    var side=be.getBlockState().getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.FACING);
                    fluid=nozzle.getFluidHandler(side.getOpposite()).getFluidInTank(0);
                } else continue;
                if (fluid.getFluid().isSame(CMIFluids.LIQUID_MEDIA.getSource())) mb+=fluid.getAmount();
            }
        }
        long shard=CreateManaIndustry.HEX_ACTIVE ? HexCompat.getShardMediaAmount() : 50000L;
        return shard<=0 ? 0 : CMIFluidConversions.fluidAmountToMedia(Math.toIntExact(mb))/shard/4;
    }

    private boolean take(ItemStack s) {
        if (s==null || s.isEmpty()) return false;
        if (PackageItem.isPackage(s)) {
            var contents=PackageItem.getContents(s);
            int before=moved;
            boolean empty=inventory(contents);
            if (before==moved) return false;
            if (!empty) s.set(com.simibubi.create.AllDataComponents.PACKAGE_CONTENTS,
                    com.simibubi.create.foundation.item.ItemHelper.containerContentsFromHandler(contents));
            else s.shrink(1);
        } else if (s.is(COBBLESTONE) || s.is(AMETHYST_BLOCK) || s.is(GRAVEL) || s.is(SAND)
                || s.is(GLASS) || s.is(IRON_NUGGET) || s.is(FLINT) || s.is(CLAY_BALL)) {
            int n=hands.take(s);
            moved+=n;
            s.shrink(n);
        }
        return s.isEmpty();
    }

    private boolean inventory(IItemHandlerModifiable inv) {
        boolean empty=true;
        for (int i=0;i<inv.getSlots();i++) {
            var s=inv.getStackInSlot(i);
            if (s.isEmpty()) continue;
            if (take(s)) inv.setStackInSlot(i,ItemStack.EMPTY);
            else empty=false;
        }
        return empty;
    }

    private boolean beltItem(TransportedItemStack item) { return take(item.stack); }

    void collect(List<BlockEntity> entities) {
        for (var be : entities) {
            if (be.isRemoved()) continue;
            int before=moved;
            if (be instanceof Container container) {
                for (int i=0;i<container.getContainerSize();i++)
                    if (take(container.getItem(i))) container.setItem(i,ItemStack.EMPTY);
            } else if (be instanceof ItemVaultBlockEntity vault) inventory(vault.getInventoryOfBlock());
            else if (be instanceof BasinBlockEntity basin) {
                inventory(basin.getInputInventory());
                inventory(basin.getOutputInventory());
                ((StormBasinAccessor)basin).cmi$spoutputBuffer().removeIf(this::take);
            } else if (be instanceof PackagerBlockEntity packer) {
                inventory(packer.inventory);
                var queue=packer.queuedExitingPackages;
                var remainders=new java.util.ArrayList<com.simibubi.create.content.logistics.BigItemStack>();
                for (var entry : queue) {
                    for (int i=0;i<entry.count;i++) {
                        var copy=entry.stack.copy();
                        if (!take(copy)) remainders.add(new com.simibubi.create.content.logistics.BigItemStack(copy,1));
                    }
                }
                queue.clear();
                queue.addAll(remainders);
            } else if (be instanceof FrogportBlockEntity frog) {
                inventory(frog.inventory);
                if (take(frog.animatedPackage)) frog.animatedPackage=null;
            } else if (be instanceof ChainConveyorBlockEntity wheel) {
                wheel.getLoopingPackages().removeIf(box -> take(box.item));
                for (var boxes : wheel.getTravellingPackages().values()) boxes.removeIf(box -> take(box.item));
            } else if (be instanceof ChuteBlockEntity chute) {
                if (take(chute.getItem())) chute.setItem(ItemStack.EMPTY);
            } else if (be instanceof CrushingWheelControllerBlockEntity crusher) {
                if (inventory(crusher.inventory)) crusher.inventory.clear();
            } else if (be instanceof BeltBlockEntity belt && belt.isController()) {
                var inv=belt.getInventory();
                var pending=(StormBeltAccessor)inv;
                inv.getTransportedItems().removeAll(pending.cmi$toRemove());
                pending.cmi$toRemove().clear();
                pending.cmi$toInsert().removeIf(this::beltItem);
                inv.getTransportedItems().removeIf(this::beltItem);
            } else if (be instanceof SmartBlockEntity smart) {
                if (smart instanceof EjectorBlockEntity ejector)
                    ((StormEjectorAccessor)ejector).cmi$launchedItems().removeIf(item -> take(item.getValue()));
                var depot=smart.getBehaviour(DepotBehaviour.TYPE);
                if (depot!=null) {
                    if (take(depot.getHeldItemStack())) depot.removeHeldItem();
                    var pending=(StormDepotAccessor)depot;
                    pending.cmi$incoming().removeIf(this::beltItem);
                    inventory(pending.cmi$processingOutputBuffer());
                }
            }
            if (before!=moved) {
                if (be instanceof SmartBlockEntity smart) smart.notifyUpdate();
                else be.setChanged();
            }
        }
    }
}
