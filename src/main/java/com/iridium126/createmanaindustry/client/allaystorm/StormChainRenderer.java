package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Link;
import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.AllPartialModels;
import com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorRenderer;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.logistics.box.PackageStyles;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import java.util.*;
import net.createmod.catnip.render.CachedBuffers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Quaternionf;
import org.joml.Vector3d;

/** Draw only live links. No package entities, physics buffers or GPU readback. */
public final class StormChainRenderer {
    private static final Map<Edge,Link> links = new HashMap<>();

    private record Edge(UUID a, BlockPos from, UUID b, BlockPos to) {}
    public static void accept(Link link) {
        if (!link.identity().equals(AllayStormRuntime.INSTANCE.identity())) return;
        var key=new Edge(link.source(),link.from(),link.destination(),link.to());
        if (link.speed()==0) links.remove(key);
        else links.put(key,link);
    }

    static void clear() { links.clear(); }

    private record Wheel(Vec3 center, Vec3 axis) {
        Vec3 side(Vec3 direction) {
            var side = axis.cross(direction);
            if (side.lengthSqr()<1e-6) side = axis.cross(Math.abs(axis.x)<.8 ? new Vec3(1,0,0) : new Vec3(0,0,1));
            return side.normalize().scale(.875);
        }
    }

    // Keep optional Sable class references out of the event handler.
    private static final class Sable {
        static Wheel wheel(Minecraft mc,UUID body,BlockPos offset,float partial) {
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(mc.level);
            if (container==null || !(container.getSubLevel(body) instanceof dev.ryanhcode.sable.sublevel.ClientSubLevel sub))
                return null;
            var pose=sub.renderPose(partial);
            var p=sub.getPlot().getCenterBlock().offset(offset);
            var center=pose.transformPosition(new Vector3d(p.getX()+.5,p.getY()+.375,p.getZ()+.5));
            var axis=pose.orientation().transform(new Vector3d(0,1,0));
            return new Wheel(new Vec3(center.x,center.y,center.z),new Vec3(axis.x,axis.y,axis.z));
        }
    }

    public static void render(RenderLevelStageEvent event) {
        if (links.isEmpty()) return;
        var mc=Minecraft.getInstance();
        if (mc.level==null) return;
        var camera=event.getCamera().getPosition();
        float partial=event.getPartialTick().getGameTimeDeltaPartialTick(false);
        long tick=mc.level.getGameTime();
        var buffers=mc.renderBuffers().bufferSource();
        var ms=event.getPoseStack();
        boolean drawn=false;
        for (var link : links.values()) {
            if (!link.identity().equals(AllayStormRuntime.INSTANCE.identity())) continue;
            var a=Sable.wheel(mc,link.source(),link.from(),partial);
            var b=Sable.wheel(mc,link.destination(),link.to(),partial);
            if (a==null || b==null) continue;
            var travel=b.center.subtract(a.center);
            double length2=travel.lengthSqr();
            if (length2<.01) continue;
            double closest=Math.clamp(camera.subtract(a.center).dot(travel)/length2,0,1);
            double distance=camera.distanceToSqr(a.center.lerp(b.center,closest));
            if (distance>192*192 || !event.getFrustum().isVisible(new AABB(a.center,b.center).inflate(2))) continue;
            var x=a.side(travel).scale(Math.signum(link.speed()));
            var y=b.side(travel).scale(Math.signum(link.speed()));
            if (x.dot(y)<0) y=y.scale(-1);
            var from=a.center.add(x);
            var to=b.center.add(y);
            int l1=LevelRenderer.getLightColor(mc.level,BlockPos.containing(a.center));
            int l2=LevelRenderer.getLightColor(mc.level,BlockPos.containing(b.center));
            float phase=(float)(((tick%360+partial)*Math.abs(link.speed())/360.0)%1)-.5f;
            boolean far=distance>48*48;
            strand(ms,buffers,from.subtract(camera),to.subtract(camera),phase,l1,l2,far);
            strand(ms,buffers,b.center.subtract(y).subtract(camera),a.center.subtract(x).subtract(camera),phase,l2,l1,far);
            drawn=true;
            for (var box : link.parcels()) {
                if (box.duration()<=0) continue;
                var start=box.reverse() ? b.center.subtract(y) : from;
                var end=box.reverse() ? a.center.subtract(x) : to;
                double progress=Math.clamp((tick-box.start()+partial)/box.duration(),0,1);
                var hook=start.lerp(end,progress);
                if (hook.distanceToSqr(camera)>128*128) continue;
                var delta=end.subtract(start);
                float yaw=(float)Math.toDegrees(Math.atan2(delta.x,delta.z))-90;
                var at=hook.subtract(camera);
                ms.pushPose();
                ms.translate(at.x,at.y,at.z);
                ms.mulPose(new Quaternionf().rotationY((float)Math.toRadians(yaw)));
                var key=AllPartialModels.PACKAGES.containsKey(box.model()) ? box.model() : Box.KEY;
                float drop=Box.DROPS.computeIfAbsent(key,k ->
                        PackageItem.getHookDistance(BuiltInRegistries.ITEM.get(k).getDefaultInstance()));
                ms.translate(-.5,-drop,-.5);
                int light=LevelRenderer.getLightColor(mc.level,BlockPos.containing(hook));
                model(AllPartialModels.PACKAGES.get(key),ms,buffers,light);
                model(AllPartialModels.PACKAGE_RIGGING.get(key),ms,buffers,light);
                ms.popPose();
            }
        }
        if (drawn) {
            buffers.endLastBatch();
            buffers.endBatch(RenderType.cutoutMipped());
        }
    }

    private static final class Box {
        static final net.minecraft.world.item.ItemStack STACK=PackageStyles.getDefaultBox();
        static final net.minecraft.resources.ResourceLocation KEY=BuiltInRegistries.ITEM.getKey(STACK.getItem());
        static final Map<net.minecraft.resources.ResourceLocation,Float> DROPS=new HashMap<>();
    }

    private static void model(PartialModel model,PoseStack ms,MultiBufferSource buffers,int light) {
        if (model!=null) CachedBuffers.partial(model,Blocks.AIR.defaultBlockState()).light(light)
                .overlay(OverlayTexture.NO_OVERLAY).renderInto(ms,buffers.getBuffer(RenderType.cutoutMipped()));
    }

    private static void strand(PoseStack ms,MultiBufferSource buffers,Vec3 from,Vec3 to,float phase,int l1,int l2,boolean far) {
        var delta=to.subtract(from);
        float length=(float)delta.length();
        if (length<.01f) return;
        ms.pushPose();
        ms.translate(from.x,from.y,from.z);
        ms.mulPose(new Quaternionf().rotationTo(0,1,0,(float)delta.x/length,(float)delta.y/length,(float)delta.z/length));
        ms.translate(-.5,0,-.5);
        ChainConveyorRenderer.renderChain(ms,buffers,phase,length,l1,l2,far);
        ms.popPose();
    }
}
