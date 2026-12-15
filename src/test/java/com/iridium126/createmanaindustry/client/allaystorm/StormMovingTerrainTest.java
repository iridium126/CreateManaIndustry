package com.iridium126.createmanaindustry.client.allaystorm;

import static com.iridium126.createmanaindustry.client.allaystorm.StormMovingTerrain.*;
import static com.iridium126.createmanaindustry.client.gpu.GpuResourceConstants.STORM_MOVING_POSE_WORDS;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import net.minecraft.world.phys.AABB;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

class StormMovingTerrainTest {
    @Test void sweptBoundsContainAllIntermediateCorners() {
        var local = new AABB(-4, -3, 2, 40, 7, 8);
        var start = new Pose(0, 0, 0, new Quaternionf());
        for (float angle : new float[]{0, .0005f, .15f, 1.57f, 3.14159f}) {
            for (boolean yaw : new boolean[]{true, false}) {
                var rotation = yaw ? new Quaternionf().rotationY(angle)
                        : new Quaternionf().rotationAxis(angle, 2f/3, -1f/3, 2f/3);
                var end = new Pose(3, -1, 7, rotation);
                var swept = sweptBounds(local, start, end, angle);
                if (yaw) assertEquals(11.008, swept.getYsize(), 1e-6);
                for (int step = 0; step <= 64; step++) {
                    float t = step / 64f;
                    var q = new Quaternionf().slerp(rotation, t);
                    for (int i = 0; i < 8; i++) {
                        var v = q.transform(new org.joml.Vector3f((i&1)==0 ? -4 : 40,
                                (i&2)==0 ? -3 : 7, (i&4)==0 ? 2 : 8));
                        assertTrue(swept.contains(v.x + 3*t, v.y - t, v.z + 7*t));
                    }
                }
            }
        }
    }

    @Test void mergedSectionsCoverExactlyTheOccupiedCells() {
        var occupancy = new BitSet();
        for (int cell = 0; cell < 4096; cell++)
            if ((cell & 15) < 6 && cell >>> 8 < 5 || cell % 13 == 0) occupancy.set(cell);
        var boxes = boxes(new AABB(-16, 16, -32, 0, 32, -16), occupancy);
        assertTrue(boxes.size() < occupancy.cardinality());
        for (int cell = 0; cell < 4096; cell++) {
            int x = (cell & 15) - 16, y = (cell >>> 8) + 16, z = ((cell >>> 4) & 15) - 32;
            long overlaps = boxes.stream().filter(box -> box.bounds().contains(x + .5, y + .5, z + .5)).count();
            assertEquals(occupancy.get(cell) ? 1 : 0, overlaps, "cell " + cell);
        }
    }

    @Test void movingAPlotDoesNotUploadItsGeometryAgain() {
        var bounds = new AABB(0, 0, 0, 1, 1, 1);
        var local = tree(new ArrayList<>(List.of(new Leaf(bounds, 0))));
        var origin = new Pose(0, 0, 0, new Quaternionf());
        var next = new Pose(3, 5, 7, new Quaternionf().rotationY(.5f));
        var before = pack(List.of(new Body(bounds, origin, origin, 0, 1, 0, local.length)), local);
        var after = pack(List.of(new Body(bounds.inflate(8), origin, next, .5f, 2, 0, local.length)), local);
        var initial = before.changesFrom(null);
        assertEquals(List.of(0, STORM_MOVING_POSE_WORDS), initial.patches().stream().map(Patch::offset).toList());
        var delta = after.changesFrom(before);
        assertFalse(delta.patches().isEmpty());
        assertTrue(delta.patches().stream().allMatch(p -> p.offset() < STORM_MOVING_POSE_WORDS));
        assertEquals(0, after.changesFrom(after).bytes());
        var encoded = ByteBuffer.allocate(delta.bytes()).order(ByteOrder.LITTLE_ENDIAN);
        delta.write(encoded);
        assertEquals(delta.bytes(), encoded.position());
        assertEquals(delta.patches().getFirst().offset(), encoded.getInt(0));
        assertEquals(delta.patches().getFirst().length(), encoded.getInt(4));
    }

    @Test void editingOneSourceLeavesOtherRangesUntouched() {
        var poses = new int[]{8, 12};
        var geometry = new int[256];
        var original = new Snapshot(poses, geometry);
        var edited = geometry.clone();
        edited[16] = 7;
        edited[160] = 1;
        var upload = new Snapshot(poses, edited).changesFrom(original);
        assertEquals(List.of(STORM_MOVING_POSE_WORDS + 16, STORM_MOVING_POSE_WORDS + 160),
                upload.patches().stream().map(Patch::offset).toList());
        assertTrue(upload.patches().stream().allMatch(patch -> patch.length() == 1));
        assertFalse(EMPTY.active());
        assertEquals(0, EMPTY.changesFrom(original).bytes());
    }
}
