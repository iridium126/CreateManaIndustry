package com.iridium126.createmanaindustry.content.allaystorm;

import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeodeImpactProfileTest {
    @Test void measuredShellIsIndependentOfPivotAndDoesNotFillHoles() {
        int[] shell = {1, 9, 9, 9, 9, 9, 9, 9, 1};
        assertEquals(4.5f, GeodeImpactProfile.visualRadius(shell, shell, shell, 65, new Vec3(1,1,1)));
        int[] tail = {1, 200, 200, 200, 200};
        assertEquals(2, GeodeImpactProfile.visualRadius(tail, tail, tail, 801, new Vec3(1,1,1)));
        assertEquals(3.5, GeodeImpactProfile.visualRadius(tail, tail, tail, 801, new Vec3(2,1,2)));
    }

    @Test void craterUsesDustAndIsIndependentOfDamage() {
        float power = StormGeodeSeed.power(257);
        var standard = GeodeImpactProfile.of(4.5f, power, false, 30);
        assertEquals(20.592, standard.crater(), .002);
        assertEquals(standard.dustRadius(), standard.crater(), .001);
        assertTrue(standard.crater() > 2 * standard.fireRadius());
        assertEquals(5, standard.fragmentCount());
        var wet = GeodeImpactProfile.of(4.5f, power, true, 30);
        assertEquals(standard.crater(), wet.crater(), .001);
        assertTrue(wet.fragmentCount() < standard.fragmentCount());
        var large = GeodeImpactProfile.of(44, 20, false, 30);
        assertEquals(30, large.crater());
        assertEquals(20, large.power());
        assertEquals(12, large.fragmentCount());
    }

    @Test void allAxesShareOneEnvelopeAndResistanceOnlyErodes() {
        var at = new BlockPos(20_000_000,100,-20_000_000);
        var shape = BlastShape.ground(Vec3.atCenterOf(at), new GeodeImpactProfile(9,18,20,false), 21);
        for (var side : net.minecraft.core.Direction.values()) {
            assertTrue(shape.contains(at.relative(side, 12), 99));
            assertTrue(shape.contains(at.relative(side, 16), 6));
            assertFalse(shape.contains(at.relative(side, 19), 6));
            assertTrue(shape.planContains(at.relative(side, 20)));
            assertFalse(shape.planContains(at.relative(side, 21)));
            assertFalse(shape.contains(at.relative(side, 21), 0));
        }
        assertFalse(shape.contains(at, 100));
        assertFalse(shape.planContains(at.offset(15, 15, 0)));
    }

    @Test void onlyImpactAddsAuthoritativeProfileToThePacket() {
        var id = new StormIdentity(ResourceLocation.withDefaultNamespace("overworld"), 1);
        var launch = new StormFormationPackets.Frame(id, 3, StormFormationPackets.LAUNCH, UUID.randomUUID(),
                new Vec3(-31,90,112), Vec3.ZERO, Vec3.ZERO, 22, 0, 0, 1, false, List.of());
        var impact = launch.impact(GeodeImpactProfile.of(7.5f, 16, true, 9));
        assertEquals(7.5f, impact.radius());
        assertEquals(9, impact.craterRadius());
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            for (var f : List.of(launch, impact, launch)) StormFormationPackets.Frame.CODEC.encode(bytes, f);
            for (var f : List.of(launch, impact, launch)) assertEquals(f, StormFormationPackets.Frame.CODEC.decode(bytes));
            assertFalse(bytes.isReadable());
        } finally {
            bytes.release();
        }
    }

    @Test void openingShotsNoLongerScoreRockOutsideTheRealSphere() {
        var field = StormBlastCoverage.ground(StormGeodeSeed.power(257));
        assertEquals(0, field.score(BlockPos.ZERO, p -> p.getX() >= 19 ? 6 : -1, 0));
        assertTrue(field.score(BlockPos.ZERO, p -> p.getY() == 8 ? 6 : -1, 0) > 0);
    }
}
