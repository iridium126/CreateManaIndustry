package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** Bounded local emitters share the plume spark pass. Never round plot coordinates to float. */
public final class StormLocalLights {
    private record Light(ClientSubLevel sub, Vec3 point, long start, int life, float seed) {}
    private static final ArrayList<Light> ambient = new ArrayList<>();
    public record Binding(ClientSubLevel body, Vec3 point) {}
    // Only active during the synchronous native provider call on the render thread.
    public static Binding nativeBinding;
    private StormLocalLights() {}

    static void clear() {
        ambient.clear();
    }

    public static boolean ambient(ClientLevel level, ClientSubLevel sub, Vec3 point) {
        if (!ClientConfig.particleEnabled || !ClientConfig.hexParticleRedirect) return false;
        var mc = Minecraft.getInstance();
        int stride = switch (mc.options.particles().get()) {
            case ALL -> 1;
            case DECREASED -> 2;
            case MINIMAL -> 8;
        };
        if (ambient.size() < 160 && (stride == 1 || level.random.nextInt(stride) == 0)
                && sub.logicalPose().transformPosition(point).distanceToSqr(mc.gameRenderer.getMainCamera().getPosition()) <= 1024)
            ambient.add(new Light(sub,point,level.getGameTime(),64+level.random.nextInt(22),level.random.nextFloat()));
        return true;
    }

    static int capacity() { return ambient.size(); }

    static int append(FloatBuffer out, ClientLevel level, Vec3 camera, float partial) {
        int start = out.position();
        append(ambient,out,level,camera,partial);
        return (out.position()-start)/AmethystPlumeGpu.WORDS_PER_PLUME;
    }

    private static void append(ArrayList<Light> lights, FloatBuffer out, ClientLevel level, Vec3 camera,
                               float partial) {
        for (int i = lights.size()-1; i >= 0; i--) {
            var light = lights.get(i);
            float t = (level.getGameTime()-light.start+partial)/light.life;
            if (t >= 1 || t < 0 || light.sub.isRemoved()) {
                lights.remove(i);
                continue;
            }
            var pose = light.sub.renderPose(partial);
            var center = pose.transformPosition(light.point).subtract(camera);
            double d = center.lengthSqr();
            if (d > 1024) continue;
            put(out,center,-2);
            out.put(0).put(1).put(0).put(1);
            out.put(1).put(0).put(0).put(light.seed);
            out.put(t).put(t*light.life).put(0).put(0);
        }
    }

    private static void put(FloatBuffer out, Vec3 p, float w) {
        out.put((float)p.x).put((float)p.y).put((float)p.z).put(w);
    }
}
