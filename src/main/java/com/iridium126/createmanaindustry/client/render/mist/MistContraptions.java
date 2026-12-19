package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.mixin.render.MistControllerAccessor;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.contraptions.*;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.createmod.catnip.animation.AnimationTickHolder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Keep rigid geometry in Create's local coordinates and share it between sources. */
public final class MistContraptions {
    private static final Map<Contraption, Entry> cache = new IdentityHashMap<>();
    private static final List<Entry> visible = new ArrayList<>();
    private static long revision;

    public static void invalidate(Contraption structure) {
        if (!Minecraft.getInstance().isSameThread()) return;
        var entry = cache.get(structure);
        if (entry != null) entry.dirty = true;
    }

    static void prepare(ClientLevel level, List<MistSpaces.Space> spaces, long frame) {
        visible.clear();
        float partial = AnimationTickHolder.getPartialTicks();
        for (var ref : ContraptionHandler.loadedContraptions.get(level).values()) {
            var entity = ref.get();
            if (entity == null || !entity.isAlive() || entity.level() != level) continue;
            var structure = entity.getContraption();
            if (structure == null || structure.bounds == null || structure.getBlocks().isEmpty()) continue;
            var entry = cache.computeIfAbsent(structure, Entry::new);
            entry.space = MistSpaces.containing(entity,spaces);
            entry.position = new Vec3(Mth.lerp(partial,entity.xOld,entity.getX()),
                    Mth.lerp(partial,entity.yOld,entity.getY()),Mth.lerp(partial,entity.zOld,entity.getZ()));
            entry.bounds = entity.getBoundingBox().move(entry.position.subtract(entity.position())).inflate(1);
            entry.entity = entity;
            entry.frame = frame;
            visible.add(entry);
        }
        cache.values().removeIf(entry -> {
            if (entry.frame == frame) {
                if ((entry.mesh != null || entry.sweep!=null) && frame-entry.used >= 60) entry.close();
                return false;
            }
            entry.close();
            return true;
        });
    }

    static boolean animateDelta(float degrees) {
        // Create advances by 0.3 degrees per tick per RPM. Allow float error at 360 degrees.
        return Math.abs(Mth.wrapDegrees(degrees)) <= 32f * .3f + .0001f;
    }

    static long collect(MistClientHandler.Source source, Quaterniond inverse, MistOcclusion.Batch batch, long hash) {
        for (var entry : visible) {
            var center = entry.space.localCenter(source.center());
            if (entry.bounds.distanceToSqr(center) > source.extent()*source.extent()) continue;
            if (entry.used != entry.frame) entry.updatePose();
            if ((entry.mesh == null && entry.sweep == null) || entry.dirty) entry.build();
            entry.used = entry.frame;
            if (entry.sweep!=null && java.util.Objects.equals(entry.space.id(),source.owner())) {
                var delta=entry.position.subtract(Vec3.atCenterOf(source.pos()));
                batch.sweep(entry.sweep.place(entry.sweepAxis.ordinal(),1,
                        (float)delta.x+.5f,(float)delta.y+.5f,(float)delta.z+.5f));
                continue;
            }
            if (entry.mesh==null) entry.mesh=new MistGeometry.Mesh(entry.sweep.mesh());
            if (entry.mesh.count == 0) continue;
            var rotation = new Quaterniond(inverse).mul(entry.space.rotation());
            var delta = entry.position.subtract(center);
            var offset = rotation.transform(new Vector3d(delta.x,delta.y,delta.z));
            var transform = new Matrix4f().translation((float)offset.x,(float)offset.y,(float)offset.z)
                    .rotate(new Quaternionf(rotation)).mul(entry.local);
            batch.dynamic.add(new MistOcclusion.Draw(entry.mesh,transform,-1,63));
            hash = 31*hash + entry.version;
        }
        return hash;
    }

    static void clear() {
        cache.values().forEach(Entry::close);
        cache.clear();
        visible.clear();
    }

    private static final class Entry {
        final Contraption structure;
        AbstractContraptionEntity entity;
        MistSpaces.Space space;
        Matrix4f local;
        Vec3 position;
        AABB bounds;
        MistGeometry.Mesh mesh;
        boolean dirty;
        Direction.Axis sweepAxis;
        MistSweep sweep;
        long frame, used, version;

        Entry(Contraption structure) { this.structure = structure; }

        void updatePose() {
            // Use actual RPM when available. Client angle corrections can otherwise
            // repeatedly cross the threshold at a constant 32 RPM.
            Direction.Axis axis=null;
            if (entity instanceof ControlledContraptionEntity controlled
                    && controlled.getRotationAxis() != null) {
                var controller = ((MistControllerAccessor)controlled).cmi$mistController();
                boolean animate = controller instanceof KineticBlockEntity kinetic
                        ? MistRotors.animate(kinetic.getSpeed())
                        : animateDelta(controlled.getAngle(1) - controlled.getAngle(0));
                if (!animate) axis=controlled.getRotationAxis();
            }
            if (axis!=sweepAxis) {
                dirty=true;
                sweepAxis=axis;
            }
            if (axis!=null) {
                if (dirty || local==null) local=new Matrix4f();
                return;
            }
            var stack = new PoseStack();
            entity.applyLocalTransforms(stack,AnimationTickHolder.getPartialTicks());
            local = stack.last().pose();
        }

        void build() {
            close();
            var vertices = new FloatArrayList();
            var world = structure.getContraptionWorld();
            sweep = sweepAxis==null ? null : new MistSweep(sweepAxis);
            for (var info : structure.getBlocks().values()) {
                var pos = info.pos();
                var shape = info.state().getCollisionShape(world,pos);
                if (shape.isEmpty()) continue;
                int x=pos.getX(),y=pos.getY(),z=pos.getZ();
                if (sweep==null) MistGeometry.append(vertices,shape,x,y,z,-2);
                else shape.forAllBoxes((a,b,c,u,v,w) -> sweep.box(
                        (float)(x+a),(float)(y+b),(float)(z+c),(float)(x+u),(float)(y+v),(float)(z+w)));
            }
            if (sweep==null) mesh = new MistGeometry.Mesh(vertices);
            dirty = false;
            version = ++revision;
        }

        void close() {
            if (mesh != null) mesh.close();
            mesh = null;
            sweep = null;
        }
    }
}
