package com.iridium126.createmanaindustry.client.xessfg;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

import static org.lwjgl.opengl.GL45.*;

/** Stable rigid-body reprojection for the meshes actually submitted by Sable. */
public final class SableMotion {
    private record Pose(Vector3d position, Vector3d pivot, Quaternionf orientation,
                        Matrix4f view, Matrix4f projection, Vector3d camera) {
        Matrix4f clipFromLocal(Vector3dc reference) {
            var q = new org.joml.Quaterniond(orientation);
            var offset = q.transform(reference.sub(pivot, new Vector3d())).add(position).sub(camera);
            return new Matrix4f(projection).mul(view).translate((float) offset.x, (float) offset.y, (float) offset.z)
                    .rotate(orientation);
        }
    }

    private static final class Entry {
        final Pose pose;
        final Map<Object, Long2ObjectOpenHashMap<Object>> versions = new IdentityHashMap<>();
        Capture capture;
        Entry(Pose pose) { this.pose = pose; }
    }

    public record SingleGeometry(Object state, Object model, Object layer, BlockPos pos) {}

    public record Capture(Object owner, Matrix4fc toPrevious) {}
    private record ProgramBinding(Capture capture, int pass) {}

    private static Map<Object,Entry> current = new IdentityHashMap<>();
    private static Map<Object,Entry> previous = new IdentityHashMap<>();
    private static final Int2ObjectOpenHashMap<ProgramBinding> active = new Int2ObjectOpenHashMap<>();
    private static Object level;

    private SableMotion() {}

    public static void begin(Object world) {
        if (level != world) {
            current.clear();
            previous.clear();
            level = world;
        }
    }

    public static void finish(boolean keep) {
        previous.clear();
        if (keep) {
            var empty = previous;
            previous = current;
            current = empty;
        } else current.clear();
        active.clear();
    }

    public static Capture capture(Object owner, Vector3dc position, Vector3dc pivot,
                                  Quaternionfc orientation, Matrix4fc view, Matrix4fc projection,
                                  double x, double y, double z) {
        if (!XessFgRuntime.acceptsSableMotion() || owner == null) return null;
        Entry next = current.computeIfAbsent(owner, key -> new Entry(new Pose(new Vector3d(position), new Vector3d(pivot),
                new Quaternionf(orientation), new Matrix4f(view), new Matrix4f(projection), new Vector3d(x, y, z))));
        if (next.capture != null) return next.capture;
        Entry prior = previous.get(owner);
        if (prior == null || next.pose.position.distanceSquared(prior.pose.position) > 64
                || next.pose.position.equals(prior.pose.position) && next.pose.orientation.equals(prior.pose.orientation)
                && next.pose.pivot.equals(prior.pose.pivot)) return next.capture = new Capture(owner, null);
        var reference = next.pose.pivot;
        var matrix = prior.pose.clipFromLocal(reference).mul(next.pose.clipFromLocal(reference).invert());
        return next.capture = new Capture(owner, matrix.isFinite() ? matrix : null);
    }

    public static void mesh(Capture capture, int program, BlockPos section, Object layer, Object version,
                            boolean translucent) {
        if (capture == null) return;
        long key = section.asLong();
        current.get(capture.owner).versions.computeIfAbsent(layer, ignored -> new Long2ObjectOpenHashMap<>())
                .put(key, version);
        var old = previous.get(capture.owner);
        var versions = old == null ? null : old.versions.get(layer);
        if (capture.toPrevious == null || versions == null || versions.get(key) != version) {
            disable(program);
            return;
        }
        int pass = translucent ? 2 : 1;
        var bound = active.get(program);
        if (bound != null && bound.capture() == capture && bound.pass() == pass) return;
        int enabled = com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program, "cmiSableEnabled");
        if (enabled < 0) return;
        glProgramUniform1i(program, enabled, pass);
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            int loc = com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program, "cmiSableToPrevious");
            glProgramUniformMatrix4fv(program, loc, false, capture.toPrevious.get(stack.mallocFloat(16)));
        }
        active.put(program, new ProgramBinding(capture, pass));
        XessFgRuntime.sableMotionWritten();
    }

    public static void disable(int program) {
        if (active.remove(program) == null) return;
        int loc = com.iridium126.createmanaindustry.client.gpu.shader.GpuUniforms.loc(program, "cmiSableEnabled");
        if (loc >= 0) glProgramUniform1i(program, loc, 0);
    }
}
