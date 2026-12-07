package com.iridium126.createmanaindustry.client.greattrick;

import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionPacket;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket;
import com.iridium126.createmanaindustry.compat.trickster.net.ClientboundPartitionImpactPacket.Kind;
import com.iridium126.createmanaindustry.compat.trickster.partition.*;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.*;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import java.util.*;

/** Logical barriers outlive neither their server removal nor a world change; visual tails are separate. */
public final class PartitionClient {
    public record Pulse(Vec3 point, Kind kind, float start) {}

    public static final class Field {
        public final UUID id;public final PartitionBounds bounds;public final float born;public float stopped=-1;public final boolean animate;
        private Pulse[] pulses;

        Field(ClientboundPartitionPacket p){id=p.id();bounds=p.bounds();born=now();animate=p.animate();}

        public Pulse pulse(int slot, float time) {
            if (pulses == null) return null;
            var pulse = pulses[slot];
            if (pulse == null || time < pulse.start) return null;
            if (time - pulse.start < pulse.kind.duration) return pulse;
            pulses[slot] = null;
            return null;
        }

        private void impact(int face, Vec3 point, Kind kind, float start, float time) {
            if (pulses == null) pulses = new Pulse[12];
            int first = face * 2, replacement = first;
            for (int slot = first; slot <= first + 1; slot++) {
                var old = pulses[slot];
                if (old == null || time - old.start >= old.kind.duration) {
                    replacement = slot;
                    continue;
                }
                if (Math.abs(start - old.start) < .15f && old.point.distanceToSqr(point) <= 1) {
                    if (kind.intensity > old.kind.intensity) pulses[slot] = new Pulse(point, kind, start);
                    return;
                }
                var selected = pulses[replacement];
                if (selected != null && time - selected.start < selected.kind.duration && old.start < selected.start)
                    replacement = slot;
            }
            pulses[replacement] = new Pulse(point, kind, start);
        }
    }
    private static Level level;
    private static final Map<UUID,Field> FIELDS=new LinkedHashMap<>();
    private static final List<ClientboundPartitionPacket> PENDING=new ArrayList<>();
    private PartitionClient(){}
    private static final com.iridium126.createmanaindustry.client.particles.engine.ParticleEffectClock CLOCK=new com.iridium126.createmanaindustry.client.particles.engine.ParticleEffectClock();
    public static float now(){return CLOCK.now();}
    public static void install(){ClientboundPartitionPacket.installClientHandler(PartitionClient::receive);
        ClientboundPartitionImpactPacket.installClientHandler(PartitionClient::receiveImpacts);net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(PartitionClient::tick);net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut e)->clear());}
    public static void clear(){if(level!=null)PartitionCollision.clear(level);level=null;FIELDS.clear();PENDING.clear();}
    private static void tick(ClientTickEvent.Post event) {
        Level current=Minecraft.getInstance().level;
        if(current!=level){if(level!=null)PartitionCollision.clear(level);FIELDS.clear();level=current;}
        if(level==null)return;
        if (!PENDING.isEmpty()) {
            var pending = PENDING.iterator();
            while (pending.hasNext()) {
                var entry = pending.next();
                if (!level.dimension().location().equals(entry.dimension())) continue;
                pending.remove();
                receive(entry);
            }
        }
        FIELDS.values().removeIf(f->f.stopped>=0&&now()-f.stopped>=.8f);
    }
    public static void receive(ClientboundPartitionPacket p) {
        Level current=Minecraft.getInstance().level;
        if(current==null){PENDING.add(p);return;}
        if(!current.dimension().location().equals(p.dimension())){
            // A removal can arrive while its destination world is still loading. Cancel queued adds too.
            if(p.remove())PENDING.removeIf(queued->queued.dimension().equals(p.dimension())&&queued.id().equals(p.id()));else PENDING.add(p);
            return;
        }
        if(current!=level){if(level!=null)PartitionCollision.clear(level);FIELDS.clear();level=current;}
        var field=FIELDS.get(p.id());
        if(p.remove()) {
            PartitionCollision.remove(level,p.id());if(field!=null&&field.stopped<0)field.stopped=now();
        }else {
            if(field==null)FIELDS.put(p.id(),new Field(p));
            var barrier = PartitionCollision.barrier(level, p.id());
            if (barrier == null || !barrier.bounds.equals(p.bounds()))
                PartitionCollision.put(level, new PartitionCollision.Barrier(p.id(), p.bounds(), p.escaping()));
            else barrier.updateEscaping(p.escaping(), p.append());
        }
    }
    private static void receiveImpacts(ClientboundPartitionImpactPacket packet) {
        if (level == null || Minecraft.getInstance().level != level || !level.dimension().location().equals(packet.dimension())) return;
        float time = now();
        float age = Math.max(0, level.getGameTime() - packet.tick()) * .05f;
        for (var impact : packet.impacts()) {
            var field = FIELDS.get(impact.field());
            if (field != null && field.stopped < 0 && age < impact.kind().duration)
                field.impact(impact.face(), impact.point(), impact.kind(), time - age, time);
        }
    }

    public static void previewImpact(PartitionHit hit, float delay) {
        var field = FIELDS.get(hit.field());
        if (field != null && field.stopped < 0 && Minecraft.getInstance().level == level) {
            float time = now();
            field.impact(hit.face(), hit.point(), Kind.BEAM, time + delay, time);
        }
    }

    public static List<Field> frames(Vec3 camera,double distance) {
        if(Minecraft.getInstance().level!=level)return List.of();
        return FIELDS.values().stream().filter(f->distanceSquared(f.bounds,camera)<distance*distance)
                .sorted(Comparator.comparingDouble(f->distanceSquared(f.bounds,camera))).toList();
    }
    private static double distanceSquared(PartitionBounds b,Vec3 p) {
        double x=Math.max(b.minX()-p.x,Math.max(0,p.x-b.high(0))),y=Math.max(b.minY()-p.y,Math.max(0,p.y-b.high(1))),z=Math.max(b.minZ()-p.z,Math.max(0,p.z-b.high(2)));
        return x*x+y*y+z*z;
    }
}
