package com.iridium126.createmanaindustry.client.render.geodeimpact;

import com.iridium126.createmanaindustry.client.allaystorm.StormGeodeVoxels;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;

/** Immutable last valid plot frame. All positions are relative to the server contact. */
record GeodeImpactBody(StormGeodeVoxels cells, Vec3 pivot, Vec3 pitch, Matrix3f worldToPlot,
                       Vec3 offset, Vec3 velocity, Vec3 omega, float radius) {
    static GeodeImpactBody capture(GeodeLaunch flight, Vec3 point, float packetRadius) {
        if (flight == null || flight.voxels == null || flight.aft == null || flight.pivot == null)
            return sphere(packetRadius);
        Vec3 pitch = flight.pitch.scale(flight.scale);
        float radius = Math.clamp(flight.voxels.visualRadius(pitch), .5f, 48f);
        var offset = flight.center().subtract(point);
        // A stale body must never project a second blast across a teleport.
        if (offset.length() > 3 * radius + 8) return sphere(packetRadius);
        var rotation = new Matrix3f(flight.plotRotation).mul(flight.basis().transpose());
        return new GeodeImpactBody(flight.voxels, flight.pivot, pitch, rotation,
                offset, flight.motion, flight.omega, radius);
    }

    /** Only the standalone burst and observers without a flight need the synthetic lattice. */
    static GeodeImpactBody sphere(float radius) {
        radius = Math.clamp(radius, .5f, 48f);
        var cells = StormGeodeVoxels.preview();
        double size = radius / 4.5;
        return new GeodeImpactBody(cells, cells.pivot(.5, .5, .5), new Vec3(size, size, size),
                new Matrix3f(), new Vec3(0, radius, 0), new Vec3(0, -32, 0), Vec3.ZERO, radius);
    }
}
