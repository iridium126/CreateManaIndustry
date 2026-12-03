package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.content.kinetics.amethystthruster.AmethystThrusterBlockEntity;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.FrustumIntersection;
import org.joml.Matrix4fc;
import org.joml.Vector3d;

/** Collects world and Sable nozzles independently of the block-entity render dispatcher. */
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
        frustum.set(viewProjection);
        collectWorld(level, camera, batch);
        var container = SubLevelContainer.getContainer(level);
        if (container == null) return;
        for (ClientSubLevel sub : container.getAllSubLevels()) {
            if (sub.isRemoved() || !sub.isFinalized() || !withinRange(sub, camera)) continue;
            var pose = sub.renderPose(partialTick);
            for (var actor : sub.getPlot().getBlockEntityActors()) {
                if (!(actor instanceof AmethystThrusterBlockEntity thruster)
                        || thruster.isRemoved() || thruster.getLevel() != level) continue;
                collectNozzle(thruster, sub, pose, camera, batch);
            }
        }
    }

    private void collectWorld(ClientLevel level, Vec3 camera, AmethystPlumeBatch batch) {
        var chunks = AmethystThrusterWorldIndex.chunks(level);
        if (chunks == null) return;
        double reach = RANGE + 1.0;
        int minX = Mth.floor(camera.x - reach) >> 4, maxX = Mth.floor(camera.x + reach) >> 4;
        int minZ = Mth.floor(camera.z - reach) >> 4, maxZ = Mth.floor(camera.z + reach) >> 4;
        if (chunks.size() < (maxX - minX + 1) * (maxZ - minZ + 1)) {
            var entries = chunks.long2ObjectEntrySet().fastIterator();
            while (entries.hasNext()) {
                var entry = entries.next();
                long key = entry.getLongKey();
                int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
                if (x >= minX && x <= maxX && z >= minZ && z <= maxZ) {
                    collectWorldChunk(level, entry.getValue().values(), camera, batch);
                }
            }
        } else {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    var thrusters = chunks.get(ChunkPos.asLong(x, z));
                    if (thrusters != null) collectWorldChunk(level, thrusters.values(), camera, batch);
                }
            }
        }
    }

    private void collectWorldChunk(ClientLevel level, Iterable<AmethystThrusterBlockEntity> thrusters,
                                   Vec3 camera, AmethystPlumeBatch batch) {
        for (var thruster : thrusters) {
            if (!thruster.isRemoved() && thruster.getLevel() == level) {
                collectNozzle(thruster, null, null, camera, batch);
            }
        }
    }

    private void collectNozzle(AmethystThrusterBlockEntity thruster, @Nullable ClientSubLevel sub,
                               @Nullable Pose3dc pose, Vec3 camera, AmethystPlumeBatch batch) {
        var pos = thruster.getBlockPos();
        Direction facing = thruster.getBlockDirection();
        int dx = facing.getStepX(), dy = facing.getStepY(), dz = facing.getStepZ();
        localMuzzle.set(pos.getX() + 0.5 + dx * FACE_OFFSET,
                pos.getY() + 0.5 + dy * FACE_OFFSET, pos.getZ() + 0.5 + dz * FACE_OFFSET);
        if (pose == null) muzzle.set(localMuzzle);
        else pose.transformPosition(localMuzzle, muzzle);
        float x = (float) (muzzle.x - camera.x);
        float y = (float) (muzzle.y - camera.y);
        float z = (float) (muzzle.z - camera.z);
        float distanceSquared = x * x + y * y + z * z;
        long key = pos.asLong();
        if (!(distanceSquared <= RANGE * RANGE) || !batch.admits(distanceSquared, key)) return;

        axis.set(dx, dy, dz);
        if (pose != null) pose.transformNormal(axis, axis).normalize();
        if (!frustum.testSphere(x + (float) axis.x * HALF_LENGTH, y + (float) axis.y * HALF_LENGTH,
                z + (float) axis.z * HALF_LENGTH, BOUND) || !thruster.isNozzleClear()) return;

        tangent.set(dy == 0 ? -dz : 1, 0, dx);
        drift.zero();
        if (pose != null && sub != null) {
            pose.transformNormal(tangent, tangent).normalize();
            sub.lastPose().transformPosition(localMuzzle, drift);
            sub.logicalPose().transformPosition(localMuzzle, current);
            drift.sub(current);
            drift.fma(-drift.dot(axis), axis).mul(1.65);
            double driftSquared = drift.lengthSquared();
            if (driftSquared > MAX_DRIFT * MAX_DRIFT) drift.mul(MAX_DRIFT / Math.sqrt(driftSquared));
        }
        float seed = ((Mth.getSeed(pos) >>> 32) & 0xffff) * (6.2831853f / 65536.0f);
        batch.add(x, y, z, axis, tangent, drift, distanceSquared, key, seed);
    }

    private static boolean withinRange(ClientSubLevel sub, Vec3 camera) {
        var bounds = sub.boundingBox();
        double range = RANGE + 1.0;
        return bounds.minX() <= camera.x + range && bounds.maxX() >= camera.x - range
                && bounds.minY() <= camera.y + range && bounds.maxY() >= camera.y - range
                && bounds.minZ() <= camera.z + range && bounds.maxZ() >= camera.z - range;
    }
}
