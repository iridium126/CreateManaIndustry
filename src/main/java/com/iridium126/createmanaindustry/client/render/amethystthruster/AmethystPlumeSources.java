package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlockEntity;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.joml.Vector3d;

/** Reads Sable's client actor index independently of its block-entity render dispatcher. */
final class AmethystPlumeSources {
    private static final float RANGE = 120.0f;
    private static final float HALF_LENGTH = AmethystPlumeGpu.LENGTH * 0.5f;
    private static final float MAX_DRIFT = 0.45f;
    // Encloses the local box after the tail bends at most MAX_DRIFT.
    private static final float BOUND = (float) Math.hypot(HALF_LENGTH, Math.sqrt(2) * AmethystPlumeGpu.RADIUS + MAX_DRIFT);
    private static final double FACE_OFFSET = 0.502;

    private final FrustumIntersection frustum = new FrustumIntersection();
    private final Vector3d localMuzzle = new Vector3d();
    private final Vector3d muzzle = new Vector3d();
    private final Vector3d axis = new Vector3d();
    private final Vector3d tangent = new Vector3d();
    private final Vector3d drift = new Vector3d();
    private final Vector3d current = new Vector3d();

    void collect(ClientLevel level, Vec3 camera, float partialTick, Matrix4fc viewProjection, AmethystPlumeBatch batch) {
        var container = SubLevelContainer.getContainer(level);
        if (container == null) return;
        frustum.set(viewProjection);
        for (ClientSubLevel sub : container.getAllSubLevels()) {
            if (sub.isRemoved() || !sub.isFinalized() || !withinRange(sub, camera)) continue;
            var pose = sub.renderPose(partialTick);
            for (var actor : sub.getPlot().getBlockEntityActors()) {
                if (!(actor instanceof AmethystThrusterBlockEntity thruster)
                        || thruster.isRemoved() || thruster.getLevel() != level) continue;
                var pos = thruster.getBlockPos();
                Direction facing = thruster.getBlockDirection();
                int dx = facing.getStepX(), dy = facing.getStepY(), dz = facing.getStepZ();
                localMuzzle.set(pos.getX() + 0.5 + dx * FACE_OFFSET,
                        pos.getY() + 0.5 + dy * FACE_OFFSET, pos.getZ() + 0.5 + dz * FACE_OFFSET);
                pose.transformPosition(localMuzzle, muzzle);
                float x = (float) (muzzle.x - camera.x);
                float y = (float) (muzzle.y - camera.y);
                float z = (float) (muzzle.z - camera.z);
                float distanceSquared = x * x + y * y + z * z;
                long key = pos.asLong();
                if (!(distanceSquared <= RANGE * RANGE) || !batch.admits(distanceSquared, key)) continue;

                pose.transformNormal(axis.set(dx, dy, dz), axis).normalize();
                if (!frustum.testSphere(x + (float) axis.x * HALF_LENGTH, y + (float) axis.y * HALF_LENGTH,
                        z + (float) axis.z * HALF_LENGTH, BOUND) || !thruster.isNozzleClear()) continue;

                pose.transformNormal(tangent.set(dy == 0 ? -dz : 1, 0, dx), tangent).normalize();
                sub.lastPose().transformPosition(localMuzzle, drift);
                sub.logicalPose().transformPosition(localMuzzle, current);
                drift.sub(current);
                drift.fma(-drift.dot(axis), axis).mul(1.65);
                double driftSquared = drift.lengthSquared();
                if (driftSquared > MAX_DRIFT * MAX_DRIFT) drift.mul(MAX_DRIFT / Math.sqrt(driftSquared));
                float seed = ((Mth.getSeed(pos) >>> 32) & 0xffff) * (6.2831853f / 65536.0f);
                batch.add(x, y, z, axis, tangent, drift, distanceSquared, key, seed);
            }
        }
    }

    private static boolean withinRange(ClientSubLevel sub, Vec3 camera) {
        var bounds = sub.boundingBox();
        double range = RANGE + 1.0;
        return bounds.minX() <= camera.x + range && bounds.maxX() >= camera.x - range
                && bounds.minY() <= camera.y + range && bounds.maxY() >= camera.y - range
                && bounds.minZ() <= camera.z + range && bounds.maxZ() >= camera.z - range;
    }
}
