package com.iridium126.createmanaindustry.compat.trickster.partition;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Virtual block impact. The trace ends at the projectile center; effects originate on the incident side. */
public final class PartitionProjectileHit extends BlockHitResult {
    private final PartitionHit boundary;

    private PartitionProjectileHit(PartitionHit boundary, Vec3 center) {
        super(center, boundary.normal(), BlockPos.containing(center), false);
        this.boundary = boundary;
    }

    public PartitionHit boundary() { return boundary; }

    public static BlockHitResult nearer(Projectile projectile, Vec3 from, Vec3 to, BlockHitResult terrain) {
        if (!(projectile.level() instanceof ServerLevel level) || !PartitionManager.active(level)
                || PartitionCollision.exempt(projectile)) return terrain;
        var hit = PartitionManager.firstProjectileHit(level, from, to, projectile);
        if (hit == null) return terrain;
        Vec3 center = from.lerp(to, hit.fraction());
        if (terrain.getType() != Type.MISS && from.distanceToSqr(terrain.getLocation()) + 1e-9 < from.distanceToSqr(center))
            return terrain;
        // End the entity trace just before contact, also keeping impact explosions on the incoming side.
        var normal = hit.normal().getNormal();
        center = center.add(normal.getX() * 1e-5, normal.getY() * 1e-5, normal.getZ() * 1e-5);
        return new PartitionProjectileHit(hit, center);
    }

    public void arrive(Projectile projectile) {
        // Arrows perform their own impact step and back off slightly along the incident vector.
        if (!(projectile instanceof AbstractArrow)) {
            Vec3 position = getLocation();
            try (var ignored = PartitionCollision.transit()) {
                projectile.setPos(position.x, position.y, position.z);
            }
        }
        if (projectile.level() instanceof ServerLevel level) PartitionCombat.impact(level, boundary, Kind.PROJECTILE);
    }
}
