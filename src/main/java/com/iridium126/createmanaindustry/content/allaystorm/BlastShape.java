package com.iridium126.createmanaindustry.content.allaystorm;

import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.synth.SimplexNoise;
import net.minecraft.world.phys.Vec3;

/**
 * Analytic crater field shared by the beam and geode blast paths.
 *
 * Ground craters have a hard spherical envelope. Only the last few percent of a
 * material's radius erode with 3D noise. Beam geometry is independent.
 */
abstract class BlastShape {
    static final int SECTION_FULL = 0;
    static final int SECTION_PARTIAL = 1;
    static final int SECTION_SKIP = 2;

    static final float RESISTANCE_CUTOFF = 100f;
    static final float MIN_YIELD = .15f;
    static final float GROUND_NOISE = .065f;
    static final float GROUND_YIELD_DIVISOR = 64f;
    static final float BEAM_REACH = 1.75f;
    static final float BEAM_NOISE = .12f;
    static final float DETAIL = .05f;

    final Vec3 point;
    final float power;
    final long seed;
    final float radius;
    final float depth;
    final float height;
    final float amp;
    final double inner;
    final double outer;
    final SimplexNoise noise;

    BlastShape(Vec3 point, float power, long seed, float radius, float depth, float height, float amp) {
        this.point = point;
        this.power = power;
        this.seed = seed;
        this.radius = radius;
        this.depth = depth;
        this.height = height;
        this.amp = amp;
        this.inner = (1 - amp) * (1 - amp);
        this.outer = (1 + amp) * (1 + amp);
        this.noise = new SimplexNoise(RandomSource.create(seed));
    }

    static GroundShape ground(Vec3 point, GeodeImpactProfile profile, long seed) {
        return new GroundShape(point, profile, seed);
    }

    static BeamShape beam(Vec3 point, float power, long seed) {
        float radius = power * BEAM_REACH;
        return new BeamShape(point, power, seed, radius, radius, radius, BEAM_NOISE);
    }

    /** Normalized squared distance without the noisy shell. */
    double q0(double x, double y, double z) {
        double dx = x - point.x, dy = y - point.y, dz = z - point.z;
        double h = dy < 0 ? depth : height;
        double vy = dy / h;
        return (dx * dx + dz * dz) / ((double) radius * radius) + vy * vy;
    }

    boolean planContains(BlockPos pos) {
        return planContains(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5);
    }

    boolean planContains(double x, double y, double z) {
        return q0(x, y, z) <= outer;
    }

    boolean contains(BlockPos pos, float resistance) {
        if (resistance >= RESISTANCE_CUTOFF) return false;
        double x = pos.getX() + .5, y = pos.getY() + .5, z = pos.getZ() + .5;
        double dx = x - point.x, dy = y - point.y, dz = z - point.z;
        double h = dy < 0 ? depth : height;
        double vy = dy / h;
        double horizontal = dx * dx + dz * dz;
        double q0 = horizontal / ((double) radius * radius) + vy * vy;
        if (q0 > outer) return false;
        double n = 0;
        if (q0 > inner) {
            double frequency = 1 / (radius * .35);
            n = amp * clampNoise(noise.getValue(x * frequency, y * frequency, z * frequency));
            n += DETAIL * clampNoise(noise.getValue(x * frequency * 4.3, y * frequency * 4.3, z * frequency * 4.3));
        }
        double r = radius * (1 + n);
        if (r <= 0) return false;
        double factor = yieldFactor(resistance);
        double q = horizontal / (r * r) + vy * vy;
        return q <= factor * factor;
    }

    /** Resistance-scaled fraction of the radius that this material still yields to. */
    abstract float yieldFactor(float resistance);

    int minX() { return Mth.floor(point.x - radius * (1 + amp) - 1); }
    int maxX() { return Mth.floor(point.x + radius * (1 + amp) + 1); }
    int minZ() { return Mth.floor(point.z - radius * (1 + amp) - 1); }
    int maxZ() { return Mth.floor(point.z + radius * (1 + amp) + 1); }
    int shapeMinY() { return Mth.floor(point.y - depth * (1 + amp) - 1); }
    int shapeMaxY() { return Mth.floor(point.y + height * (1 + amp) + 1); }

    /** Classifies a 16³ section as fully inside, boundary, or fully outside the field. */
    int sectionKind(int sx, int sy, int sz) {
        double minX = sx << 4, maxX = minX + 16;
        double minY = sy << 4, maxY = minY + 16;
        double minZ = sz << 4, maxZ = minZ + 16;
        double nearX = Mth.clamp(point.x, minX, maxX);
        double nearY = Mth.clamp(point.y, minY, maxY);
        double nearZ = Mth.clamp(point.z, minZ, maxZ);
        if (q0(nearX, nearY, nearZ) > outer) return SECTION_SKIP;
        double farX = Math.abs(maxX - point.x) > Math.abs(minX - point.x) ? maxX : minX;
        double farY = Math.abs(maxY - point.y) > Math.abs(minY - point.y) ? maxY : minY;
        double farZ = Math.abs(maxZ - point.z) > Math.abs(minZ - point.z) ? maxZ : minZ;
        return q0(farX, farY, farZ) < inner ? SECTION_FULL : SECTION_PARTIAL;
    }

    private static double clampNoise(double value) {
        return value < -1 ? -1 : value > 1 ? 1 : value;
    }

    static float groundYield(float resistance) {
        return Mth.clamp(1 - resistance / GROUND_YIELD_DIVISOR, .65f, 1);
    }

    static final class GroundShape extends BlastShape {
        final boolean wet;
        GroundShape(Vec3 point, GeodeImpactProfile profile, long seed) {
            super(point, profile.power(), seed, profile.crater(), profile.crater(), profile.crater(), 0);
            wet = profile.wet();
        }

        @Override float yieldFactor(float resistance) { return groundYield(resistance); }

        @Override boolean contains(BlockPos pos, float resistance) {
            if (resistance >= RESISTANCE_CUTOFF) return false;
            double d2 = pos.distToCenterSqr(point);
            double reach = radius * yieldFactor(resistance);
            if (d2 > reach * reach) return false;
            if (d2 <= reach * reach * .874) return true;
            double frequency = 3.6 / Math.max(radius, 1);
            double x = (pos.getX() + .5 - point.x) * frequency;
            double y = (pos.getY() + .5 - point.y) * frequency;
            double z = (pos.getZ() + .5 - point.z) * frequency;
            double erode = .5 + .36 * noise.getValue(x, y, z) + .14 * noise.getValue(4*x, 4*y, 4*z);
            reach *= 1 - GROUND_NOISE * Mth.clamp(erode, 0, 1);
            return d2 <= reach * reach;
        }
    }

    /**
     * Beam crater: a sphere of reach {@code power × 1.75}. Resistance is normalized by that reach,
     * which keeps the stone crater near the historical ~2.5 block radius while the field still
     * reaches ~8.75 blocks through air.
     */
    static final class BeamShape extends BlastShape {
        BeamShape(Vec3 point, float power, long seed, float radius, float depth, float height, float amp) {
            super(point, power, seed, radius, depth, height, amp);
        }

        @Override
        float yieldFactor(float resistance) {
            return Mth.clamp(1 - resistance / (power * BEAM_REACH), MIN_YIELD, 1);
        }
    }
}
