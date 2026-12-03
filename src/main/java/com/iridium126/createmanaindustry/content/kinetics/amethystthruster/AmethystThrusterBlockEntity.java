package com.iridium126.createmanaindustry.content.kinetics.amethystthruster;

import com.iridium126.createmanaindustry.client.render.amethystthruster.AmethystThrusterWorldIndex;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import dev.ryanhcode.sable.api.block.propeller.BlockEntityPropeller;
import dev.ryanhcode.sable.api.block.propeller.BlockEntitySubLevelPropellerActor;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

public final class AmethystThrusterBlockEntity extends BlockEntity
        implements BlockEntityPropeller, BlockEntitySubLevelPropellerActor {
    // Sable's fan bridge multiplies Create's angular speed by the integer quotient 10 / 3.
    private static final float PROPELLER_SPEED = KineticBlockEntity.convertToAngular(256.0f) * 3;

    private boolean nozzleOpen;

    public AmethystThrusterBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
    }

    @Override
    public void onLoad() {
        super.onLoad();
        if (level != null && level.isClientSide) AmethystThrusterWorldIndex.loaded(this);
    }

    @Override
    public void setRemoved() {
        super.setRemoved();
        if (level != null && level.isClientSide) AmethystThrusterWorldIndex.removed(this);
    }

    @Override
    public void sable$tick(ServerSubLevel subLevel) {
        nozzleOpen = isNozzleClear();
    }

    public boolean isNozzleClear() {
        return level != null && level.getBlockState(worldPosition.relative(getBlockDirection())).isAir();
    }

    @Override
    public BlockEntityPropeller getPropeller() {
        return this;
    }

    @Override
    public Direction getBlockDirection() {
        return getBlockState().getValue(AmethystThrusterBlock.FACING);
    }

    @Override
    public double getAirflow() {
        return PROPELLER_SPEED * 0.1f;
    }

    @Override
    public double getThrust() {
        return PROPELLER_SPEED * 0.3f;
    }

    @Override
    public boolean isActive() {
        return nozzleOpen && !isRemoved();
    }
}
