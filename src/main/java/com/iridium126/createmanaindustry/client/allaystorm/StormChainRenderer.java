package com.iridium126.createmanaindustry.client.allaystorm;

import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Link;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Leg;
import com.iridium126.createmanaindustry.content.allaystorm.StormGeodePackets.Parcel;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.util.Mth;
import net.createmod.catnip.math.AngleHelper;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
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

    private static final Int2ObjectOpenHashMap<Swing> swings=new Int2ObjectOpenHashMap<>();

    static void clear() {
        links.clear();
        swings.clear();
        StormChainPorts.clear();
    }

    public static void tick() {
        if (links.isEmpty() && swings.isEmpty() && !StormChainPorts.active()) return;
        var mc=Minecraft.getInstance();
        if (mc.level==null) { clear(); return; }
        long now=mc.level.getGameTime();
        if (now%20==0) swings.values().removeIf(s -> now-s.tick>20);
        StormChainPorts.tick(mc,links.values(),now);
    }

    private record Wheel(Vec3 center, Vec3 east, Vec3 south) {
        float bearing(Vec3 direction) {
            return (float)Math.toDegrees(Math.atan2(direction.dot(east),direction.dot(south)));
        }
        Vec3 radial(float angle) {
            double r=Math.toRadians(angle);
            return east.scale(Math.sin(r)).add(south.scale(Math.cos(r)));
        }
        Vec3 branch(Vec3 direction,int sign) {
            return center.add(radial(bearing(direction)-35*sign).scale(1.25));
        }
    }

    // Same damped pendulum and yaw smoothing as Create, evaluated once per visible package per tick.
    private static final class Swing {
        long tick=Long.MIN_VALUE;
        Vec3 pos, motion=Vec3.ZERO, previous;
        float yaw, lastYaw;

        void update(long now,Vec3 hook,float facing) {
            if (now==tick) return;
            if (tick!=now-1 || pos==null) {
                previous=pos=hook.add(0,-1,0);
                lastYaw=yaw=facing;
                motion=Vec3.ZERO;
            } else {
                previous=pos;
                if (pos.distanceToSqr(hook)>2.25) pos=hook.add(pos.subtract(hook).normalize().scale(1.5));
                motion=motion.add(0,-.25,0).scale(.75).add(hook.subtract(pos).scale(.25));
                pos=pos.add(motion);
                lastYaw=yaw;
                yaw=AngleHelper.angleLerp(.25,yaw,facing);
            }
            tick=now;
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
            var x=pose.orientation().transform(new Vector3d(1,0,0));
            var z=pose.orientation().transform(new Vector3d(0,0,1));
            return new Wheel(new Vec3(center.x,center.y,center.z),new Vec3(x.x,x.y,x.z),new Vec3(z.x,z.y,z.z));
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
            int sign=Integer.signum(link.speed());
            var back=travel.scale(-1);
            var from=a.branch(travel,sign);
            var to=b.branch(back,-sign);
            var reverseFrom=b.branch(back,sign);
            var reverseTo=a.branch(travel,-sign);
            int l1=LevelRenderer.getLightColor(mc.level,BlockPos.containing(a.center));
            int l2=LevelRenderer.getLightColor(mc.level,BlockPos.containing(b.center));
            float phase=(float)(((tick%360+partial)*Math.abs(link.speed())/360.0)%1)-.5f;
            boolean far=distance>48*48;
            strand(ms,buffers,from.subtract(camera),to.subtract(camera),phase,l1,l2,far);
            strand(ms,buffers,reverseFrom.subtract(camera),reverseTo.subtract(camera),phase,l2,l1,far);
            drawn=true;
            if (distance>130*130) continue;
            for (var box : link.parcels()) {
                double age=tick-box.start()+partial;
                if (age<0 || box.leg()==Leg.CATCH) continue;
                var start=box.reverse() ? reverseFrom : from;
                var end=box.reverse() ? reverseTo : to;
                Vec3 hook;
                float facing;
                if (box.leg()==Leg.WAIT || age<box.turnTicks()) {
                    boolean wait=box.leg()==Leg.WAIT;
                    var wheel=box.reverse()!=wait ? b : a;
                    float angle;
                    if (age<box.turnTicks()) {
                        float sweep=box.sweep();
                        if (!wait) {
                            // Follow the moving exit without switching to a different revolution.
                            float exit=wheel.bearing(start.subtract(wheel.center));
                            sweep+=Mth.wrapDegrees(exit-box.angle()-sweep);
                        }
                        angle=box.angle()+sweep*(float)(age/box.turnTicks());
                    } else {
                        angle=box.angle()+box.sweep()+sign*360f*(float)(((age-box.turnTicks())%box.duration())/box.duration());
                    }
                    var radial=wheel.radial(angle);
                    hook=wheel.center.add(radial.scale(.875));
                    facing=(float)Math.toDegrees(Math.atan2(radial.x,radial.z))+(sign<0 ? 180 : 0);
                } else {
                    hook=start.lerp(end,Math.min(1,(age-box.turnTicks())/box.duration()));
                    var delta=end.subtract(start);
                    facing=(float)Math.toDegrees(Math.atan2(delta.x,delta.z))-90;
                }
                if (hook.distanceToSqr(camera)>128*128) continue;
                var swing=swings.computeIfAbsent(box.id(),k -> new Swing());
                swing.update(tick,hook,facing);
                float yaw=AngleHelper.angleLerp(partial,swing.lastYaw,swing.yaw);
                var d=hook.add(0,-1/16.,0).subtract(swing.previous.lerp(swing.pos,partial))
                        .yRot((float)Math.toRadians(-yaw));
                float z=(float)Math.clamp(Math.atan2(-d.x,d.y)*.5,-.43633,.43633);
                float x=(float)Math.clamp(Math.atan2(d.z,d.y)*.5,-.43633,.43633);
                var at=hook.subtract(camera);
                ms.pushPose();
                ms.translate(at.x,at.y+1/16.,at.z);
                ms.mulPose(new Quaternionf().rotationY((float)Math.toRadians(yaw)).rotateZ(z).rotateX(x));
                var key=AllPartialModels.PACKAGES.containsKey(box.model()) ? box.model() : Box.KEY;
                float drop=Box.DROPS.computeIfAbsent(key,k ->
                        PackageItem.getHookDistance(BuiltInRegistries.ITEM.get(k).getDefaultInstance()));
                ms.translate(-.5,-drop-1/16.,-.5);
                int light=LevelRenderer.getLightColor(mc.level,BlockPos.containing(hook));
                model(AllPartialModels.PACKAGES.get(key),ms,buffers,light);
                if (sign<0) {
                    ms.translate(.5,0,.5);
                    ms.mulPose(new Quaternionf().rotationY((float)Math.PI));
                    ms.translate(-.5,0,-.5);
                }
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
