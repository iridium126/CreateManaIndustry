package com.iridium126.createmanaindustry.client.particles.engine;

import com.iridium126.createmanaindustry.client.particles.emitter.DirectParticleBatch;
import com.iridium126.createmanaindustry.client.particles.emitter.EmitCommandWriter;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParticleSpaceTest {
    @AfterEach void clean() {
        ParticleSpace.reset();
        ParticleSpace.beginStorm(Vec3.ZERO);
    }

    @Test void preserveSubBlockMotionAndCommandLayoutAcrossAllAxes() {
        var writer = new EmitCommandWriter(3);
        for (int n : new int[] {0, 100_000, -1_000_000, 10_000_000, -29_999_984, 29_999_984}) {
            var camera = new Vec3(n, -n, n);
            var space = ParticleSpace.ZERO.follow(camera);
            var world = camera.add(.125, -.375, .25);
            writer.begin(space);
            assertTrue(writer.basic(1, 1, world, 0));
            assertTrue(writer.tracked(1, 1, 0xffa12345, -1, 0));
            var words = writer.encode(1);
            var direct = new DirectParticleBatch();
            assertTrue(direct.offer(world.x, world.y, world.z, 0, 0, 0, 0));
            var hex = direct.encode(1, 1, space);
            for (int axis=0; axis<3; axis++) {
                assertEquals(words.get(axis), hex.get(axis));
                assertEquals(0, words.get(EmitCommandWriter.WORDS + axis));
                float position = words.get(axis);
                assertEquals(.001, (position+.001f)-position, 1e-5);
            }
            assertEquals(world, space.world(new Vec3(words.get(0),words.get(1),words.get(2))));
            assertEquals(0xffa12345, Float.floatToRawIntBits(words.get(EmitCommandWriter.WORDS+7)));
        }
    }

    @Test void cameraAndStormCommitIndependently() {
        var anchor = new Vec3(29_999_950.25, 72, -29_999_950.5);
        ParticleSpace.beginStorm(anchor);
        ParticleSpace.begin(anchor, true);
        ParticleSpace.commit();
        var pinned = ParticleSpace.effects();
        ParticleSpace.begin(Vec3.ZERO, true);
        ParticleSpace.commit();
        assertEquals(ParticleSpace.ZERO, ParticleSpace.current());
        assertSame(pinned, ParticleSpace.effects());
        assertEquals(pinned, ParticleSpace.previous());
        ParticleSpace.begin(Vec3.ZERO, false);
        ParticleSpace.abort();
        assertSame(pinned, ParticleSpace.stagedEffects());
        ParticleSpace.begin(Vec3.ZERO, false);
        ParticleSpace.commit();
        assertSame(pinned, ParticleSpace.previousEffects());
        assertSame(ParticleSpace.current(), ParticleSpace.effects());
    }

    @Test void teleportDoesNotReinterpretAnAlreadyPublishedFrame() {
        ParticleSpace.beginStorm(new Vec3(10_000, 70, -10_000));
        ParticleSpace.begin(new Vec3(256, 0, 0), true);
        ParticleSpace.commit();
        assertFalse(ParticleSpace.discontinuousHistory());
        var frame = new ModelRenderPublication.Frame(1, 0, 0, 0, 0, .5f, 0,
                ParticleSpace.current(), ParticleSpace.effects());
        ParticleSpace.select(frame);
        ParticleSpace.begin(new Vec3(-29_999_984, 0, 0), false);
        ParticleSpace.commit();
        assertTrue(ParticleSpace.discontinuousHistory());
        assertSame(frame.origin(), ParticleSpace.display());
        assertSame(frame.effectsOrigin(), ParticleSpace.displayEffects());
        ParticleSpace.release(frame);
        assertSame(ParticleSpace.current(), ParticleSpace.display());
        assertSame(ParticleSpace.effects(), ParticleSpace.displayEffects());
        ParticleSpace.begin(new Vec3(-29_999_984, 0, 0), false);
        ParticleSpace.commit();
        assertFalse(ParticleSpace.discontinuousHistory());
    }

    @Test void swapAndAbortKeepHistoryInItsOwnSpace() {
        var start = new Vec3(-29_999_872, 256, 29_999_872);
        ParticleSpace.begin(start,false);
        ParticleSpace.commit();
        var original = ParticleSpace.current();
        assertSame(original, original.follow(start.add(192,0,0)));
        var moved = start.add(193,0,-193);
        ParticleSpace.begin(moved,false);
        assertNotEquals(original, ParticleSpace.staged());
        ParticleSpace.abort();
        assertSame(original, ParticleSpace.staged());
        ParticleSpace.begin(moved,false);
        ParticleSpace.commit();
        var now = ParticleSpace.current();
        assertSame(original, ParticleSpace.previous());
        var point = moved.add(-.125,.25,.75);
        assertEquals(now.local(point),original.local(point).add(original.x()-now.x(),
                original.y()-now.y(),original.z()-now.z()));
        assertEquals(Math.floor(point.x), Math.floor(now.localX(point.x))+now.x());
    }
}
