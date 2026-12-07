package com.iridium126.createmanaindustry.compat.trickster.partition;

import java.util.UUID;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/** Contact with a finite Partition face. The impact normal points toward the source. */
public record PartitionHit(UUID field, int face, Direction normal, Vec3 point, double fraction) {
    static final Direction.Axis[] AXES = {Direction.Axis.X, Direction.Axis.Y, Direction.Axis.Z};

    static PartitionHit at(PartitionCollision.Barrier field, Vec3 from, Vec3 to, double time, int face) {
        int axis = face / 2;
        Direction normal = Direction.fromAxisAndDirection(AXES[axis],
                component(to, axis) > component(from, axis) ? Direction.AxisDirection.NEGATIVE : Direction.AxisDirection.POSITIVE);
        var bounds = field.bounds;
        Vec3 point = new Vec3(coordinate(bounds, from, to, time, face, 0),
                coordinate(bounds, from, to, time, face, 1), coordinate(bounds, from, to, time, face, 2));
        return new PartitionHit(field.id, face, normal, point, time);
    }

    private static double coordinate(PartitionBounds bounds, Vec3 from, Vec3 to, double time, int face, int axis) {
        if (face / 2 == axis) return (face & 1) == 0 ? bounds.low(axis) : bounds.high(axis);
        double start = component(from, axis);
        return Math.clamp(Math.fma(time, component(to, axis) - start, start), bounds.low(axis), bounds.high(axis));
    }

    static double component(Vec3 position, int axis) {
        return axis == 0 ? position.x : axis == 1 ? position.y : position.z;
    }
}
