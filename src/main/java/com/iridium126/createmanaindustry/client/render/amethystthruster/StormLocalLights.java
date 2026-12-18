package com.iridium126.createmanaindustry.client.render.amethystthruster;

import com.iridium126.createmanaindustry.content.allaystorm.StormConstruction;
import com.iridium126.createmanaindustry.infrastructure.config.ClientConfig;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;

/** Bounded local emitters share the plume spark pass. Never round plot coordinates to float. */
public final class StormLocalLights {
    private record Light(ClientSubLevel sub, Vec3 point, long start, int life, float seed, boolean build) {}
    private static final ArrayList<Light> builds = new ArrayList<>(), ambient = new ArrayList<>();
    public record Binding(ClientSubLevel body, Vec3 point) {}
    // Only active during the synchronous native provider call on the render thread.
    public static Binding nativeBinding;
    private StormLocalLights() {}

    static void clear() {
        builds.clear();
        ambient.clear();
    }

    public static void construction(StormConstruction packet) {
        var level = Minecraft.getInstance().level;
        if (level == null || !ClientConfig.particleEnabled) return;
        var container = SubLevelContainer.getContainer(level);
        if (container == null || !(container.getSubLevel(packet.body()) instanceof ClientSubLevel sub)) return;
        var anchor = sub.getPlot().getCenterBlock();
        for (var pos : packet.cells()) {
            if (builds.size() >= 96) break;
            builds.add(new Light(sub,Vec3.atCenterOf(anchor.offset(pos)),level.getGameTime(),14,
                    (pos.hashCode() & 1023) / 1024f,true));
        }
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
            ambient.add(new Light(sub,point,level.getGameTime(),64+level.random.nextInt(22),level.random.nextFloat(),false));
        return true;
    }

    static int capacity() { return builds.size()+ambient.size(); }

    static int append(FloatBuffer out, ClientLevel level, Vec3 camera, float partial, int sparks) {
        int start = out.position();
        append(builds,out,level,camera,partial,sparks);
        append(ambient,out,level,camera,partial,1);
        return (out.position()-start)/AmethystPlumeGpu.WORDS_PER_PLUME;
    }

    private static void append(ArrayList<Light> lights, FloatBuffer out, ClientLevel level, Vec3 camera,
                               float partial, int sparks) {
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
            if (d > (light.build ? 128*128 : 32*32)) continue;
            var up = pose.transformNormal(new Vec3(0,1,0));
            var right = pose.transformNormal(new Vec3(1,0,0));
            int count = d > 4096 ? (sparks+3)/4 : d > 1024 ? (sparks+1)/2 : sparks;
            put(out,center,light.build ? -1 : -2);
            put(out,up,count);
            put(out,right,light.seed);
            out.put(t).put(t*light.life).put(0).put(0);
        }
    }

    private static void put(FloatBuffer out, Vec3 p, float w) {
        out.put((float)p.x).put((float)p.y).put((float)p.z).put(w);
    }
}
