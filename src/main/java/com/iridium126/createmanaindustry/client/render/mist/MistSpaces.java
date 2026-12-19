package com.iridium126.createmanaindustry.client.render.mist;

import com.iridium126.createmanaindustry.CreateManaIndustry;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One snapshot per view. Transform absolute plot coordinates in double precision. */
final class MistSpaces {
    interface Chunks { LevelChunk get(int x, int z); }
    record Space(UUID id, Quaterniond rotation, Vec3 local, Vec3 world, Chunks chunks,
                 int x0, int y0, int z0, int x1, int y1, int z1) {
        Vec3 localCenter(Vec3 source) {
            if (id == null) return source;
            var p = rotation.transformInverse(new Vector3d(source.x-world.x, source.y-world.y, source.z-world.z));
            return local.add(p.x,p.y,p.z);
        }
    }

    static List<Space> snapshot(ClientLevel level) {
        var spaces = new ArrayList<Space>();
        spaces.add(new Space(null,new Quaterniond(),Vec3.ZERO,Vec3.ZERO,
                (x,z) -> level.getChunkSource().getChunkNow(x,z),
                Integer.MIN_VALUE,level.getMinSection(),Integer.MIN_VALUE,
                Integer.MAX_VALUE,level.getMaxSection()-1,Integer.MAX_VALUE));
        if (CreateManaIndustry.SABLE_ACTIVE) SableBridge.append(level,spaces);
        return spaces;
    }

    static Space containing(net.minecraft.world.entity.Entity entity, List<Space> spaces) {
        if (spaces.size() > 1) {
            var parent = SableBridge.parent(entity);
            if (parent != null) for (var space : spaces) if (parent.equals(space.id())) return space;
        }
        return spaces.getFirst();
    }

    private static final class SableBridge {
        static UUID parent(net.minecraft.world.entity.Entity entity) {
            var parent = dev.ryanhcode.sable.Sable.HELPER.getContaining(entity);
            return parent == null ? null : parent.getUniqueId();
        }

        static void append(ClientLevel level, List<Space> spaces) {
            var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level);
            if (container == null) return;
            for (dev.ryanhcode.sable.sublevel.ClientSubLevel sub : container.getAllSubLevels()) {
                if (sub.isRemoved() || sub.getPlot() == null) continue;
                var plot = sub.getPlot();
                var box = plot.getBoundingBox();
                var pose = sub.renderPose();
                var anchor = Vec3.atCenterOf(plot.getCenterBlock());
                spaces.add(new Space(sub.getUniqueId(), new Quaterniond(pose.orientation()).normalize(),
                        anchor, pose.transformPosition(anchor), (x,z) -> {
                            var pos = new ChunkPos(x,z);
                            return plot.contains(pos) ? plot.getChunk(plot.toLocal(pos)) : null;
                        }, box.minX()>>4, box.minY()>>4, box.minZ()>>4,
                        box.maxX()>>4, box.maxY()>>4, box.maxZ()>>4));
            }
        }
    }
}
