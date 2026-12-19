package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.CMIPartialModels;
import com.iridium126.createmanaindustry.content.kinetics.manacogwheel.EncasedManaCogwheelBlock;
import com.iridium126.createmanaindustry.content.kinetics.manacogwheel.ManaCogwheelBlock;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllPartialModels;
import com.simibubi.create.content.kinetics.base.IRotate;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import com.simibubi.create.content.kinetics.base.KineticBlockEntityRenderer;
import com.simibubi.create.content.kinetics.simpleRelays.BracketedKineticBlockEntityRenderer;
import com.simibubi.create.content.kinetics.simpleRelays.ICogWheel;
import com.simibubi.create.content.kinetics.simpleRelays.encased.EncasedCogwheelBlock;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.createmod.catnip.animation.AnimationTickHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Cache the same partials as Create's instanced visuals, independently of Flywheel's backend. */
final class MistRotors {
    private static final Map<Key, Part> meshes = new HashMap<>();
    private static final class Part {
        MistGeometry.Mesh mesh;
        final MistSweep sweep;

        Part(MistGeometry.Mesh mesh, MistSweep sweep) {
            this.mesh=mesh;
            this.sweep=sweep;
        }
    }
    private record Key(BakedModel model, BlockState state, Direction.Axis sweep) {}
    private static final int[] INDICES = {0,1,2,0,2,3};
    private static final Direction[] SIDES = Direction.values();

    static boolean animate(float rpm) {
        return Math.abs(rpm) <= 32f;
    }

    static boolean supports(BlockState state) {
        return AllBlocks.COGWHEEL.has(state) || AllBlocks.LARGE_COGWHEEL.has(state)
                || AllBlocks.SHAFT.has(state) || state.getBlock() instanceof ManaCogwheelBlock
                || state.getBlock() instanceof EncasedManaCogwheelBlock
                || state.getBlock() instanceof EncasedCogwheelBlock;
    }

    static void collect(ClientLevel level, BlockPos pos, Matrix4f center, MistOcclusion.Batch batch, boolean home) {
        if (!(level.getBlockEntity(pos) instanceof KineticBlockEntity be)) return;
        var state = be.getBlockState();
        if (!(state.getBlock() instanceof IRotate rotate)) return;
        var axis = KineticBlockEntityRenderer.getRotationAxisOf(be);
        var facing = Direction.fromAxisAndDirection(axis, Direction.AxisDirection.POSITIVE);
        boolean large = ICogWheel.isLargeCog(state);
        boolean mana = state.getBlock() instanceof ManaCogwheelBlock || state.getBlock() instanceof EncasedManaCogwheelBlock;
        boolean encased = state.getBlock() instanceof EncasedCogwheelBlock || state.getBlock() instanceof EncasedManaCogwheelBlock;
        float speed = be.getSpeed();
        boolean fast = !animate(speed);
        var out=batch.dynamic;
        var fixed=fast && home ? batch : null;
        float degrees = !fast ? AnimationTickHolder.getRenderTime(level) * speed * 3f / 10 : 0f;
        float angle = (float)Math.toRadians((degrees + KineticBlockEntityRenderer.getRotationOffsetForPosition(be,pos,axis)) % 360);
        float shaft = large ? (float)Math.toRadians((degrees
                + BracketedKineticBlockEntityRenderer.getShaftAngleOffset(axis, pos)) % 360) : angle;
        var model = large ? AllPartialModels.SHAFTLESS_LARGE_COGWHEEL
                : mana ? (encased ? CMIPartialModels.MANA_COGWHEEL_SHAFTLESS : CMIPartialModels.MANA_COGWHEEL)
                : encased ? AllPartialModels.SHAFTLESS_COGWHEEL
                : AllBlocks.SHAFT.has(state) ? AllPartialModels.SHAFT : AllPartialModels.COGWHEEL;
        add(out, fixed, model.get(), null, fast ? Direction.Axis.Y : null, orient(center, angle, facing, Direction.UP, facing));
        if (encased) {
            if (fixed!=null) {
                var boxes=new FloatArrayList();
                state.getCollisionShape(level,pos).forAllBoxes((x,y,z,a,b,c) -> {
                    boxes.add(-2);
                    boxes.add((float)x); boxes.add((float)y); boxes.add((float)z);
                    boxes.add((float)a); boxes.add((float)b); boxes.add((float)c);
                });
                fixed.fixed.add(new MistDiffusion.Section(pos,boxes.toFloatArray()));
                fixed.geometry=31*fixed.geometry+pos.asLong()+state.hashCode();
            } else add(out, null, Minecraft.getInstance().getBlockRenderer().getBlockModel(state), state, null,
                    new Matrix4f(center).translate(-.5f,-.5f,-.5f));
            for (var d : SIDES) if (d.getAxis() == axis && rotate.hasShaftTowards(level,pos,state,d))
                add(out, fixed, AllPartialModels.SHAFT_HALF.get(), null, fast ? Direction.Axis.Z : null, orient(center,shaft,facing,Direction.SOUTH,d));
        } else if (large) {
            add(out, fixed, AllPartialModels.COGWHEEL_SHAFT.get(), null, fast ? Direction.Axis.Y : null, orient(center,shaft,facing,Direction.UP,facing));
        }
    }

    private static Matrix4f orient(Matrix4f center, float angle, Direction axis, Direction from, Direction to) {
        return new Matrix4f(center).rotate(angle,axis.getStepX(),axis.getStepY(),axis.getStepZ())
                .rotate(new Quaternionf().rotationTo(from.getStepX(),from.getStepY(),from.getStepZ(),
                        to.getStepX(),to.getStepY(),to.getStepZ())).translate(-.5f,-.5f,-.5f);
    }

    private static void add(List<MistOcclusion.Draw> out, MistOcclusion.Batch fixed, BakedModel model, BlockState state, Direction.Axis sweep, Matrix4f transform) {
        if (model == null) return;
        var part = meshes.computeIfAbsent(new Key(model,state,sweep), MistRotors::bake);
        if (fixed!=null) {
            var axis=transform.getColumn(sweep.ordinal(),new org.joml.Vector3f());
            int h=axis.maxComponent();
            var p=transform.transformPosition(new org.joml.Vector3f(.5f));
            fixed.sweep(part.sweep.place(h,axis.get(h)>0 ? 1 : -1,Math.round(p.x),Math.round(p.y),Math.round(p.z)));
        } else {
            if (part.mesh==null) part.mesh=new MistGeometry.Mesh(part.sweep.mesh());
            if (part.mesh.count > 0) out.add(new MistOcclusion.Draw(part.mesh, transform, -1));
        }
    }

    private static Part bake(Key key) {
        var data = new FloatArrayList();
        var random = RandomSource.create(42);
        for (int side = -1; side < SIDES.length; side++) {
            random.setSeed(42);
            for (var quad : key.model.getQuads(key.state, side < 0 ? null : SIDES[side], random, ModelData.EMPTY, null)) {
                int[] raw = quad.getVertices();
                for (int i : INDICES) {
                    int offset = i * (raw.length / 4);
                    for (int n = 0; n < 3; n++) data.add(Float.intBitsToFloat(raw[offset+n]));
                    data.add(-2);
                }
            }
        }
        if (key.sweep!=null) {
            var sweep=new MistSweep(key.sweep);
            sweep.triangles(data);
            return new Part(null,sweep);
        }
        return new Part(new MistGeometry.Mesh(data),null);
    }

    static void clear() {
        for (var part:meshes.values()) if (part.mesh!=null) part.mesh.close();
        meshes.clear();
    }
}
