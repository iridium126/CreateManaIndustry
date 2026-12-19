package com.iridium126.createmanaindustry.client.render.mist;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.lwjgl.opengl.GL45;

import java.util.ArrayList;
import java.util.List;

/** Shared section-local triangles. The fourth component identifies the emitting cell to omit. */
final class MistGeometry {
    private static final Direction[] FACES = Direction.values();
    final List<BlockPos> rotors = new ArrayList<>();
    final LevelChunkSection section;
    final BlockPos origin;
    private Mesh mesh;
    final MistDiffusion.Section snapshot;
    final long generation, signature;
    long used;

    static boolean sealed(ClientLevel level, BlockPos pos) {
        if (level == null) return false;
        for (var face : FACES) {
            var p = pos.relative(face);
            BlockState state = level.getBlockState(p);
            if (state.isAir() || MistRotors.supports(state)
                    || !Block.isFaceFull(state.getCollisionShape(level, p), face.getOpposite())) return false;
        }
        return true;
    }

    static int cell(int x, int y, int z) {
        return (x & 15) | ((z & 15) << 4) | ((y & 15) << 8);
    }

    MistGeometry(ClientLevel level, BlockPos origin, LevelChunkSection section, long generation) {
        this.origin = origin;
        this.section = section;
        this.generation = generation;
        var boxes = new FloatArrayList();
        var cursor = new BlockPos.MutableBlockPos();
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, y = i >> 8, z = (i >> 4) & 15;
            BlockState state = section.getBlockState(x, y, z);
            if (state.isAir()) continue;
            cursor.setWithOffset(origin, x, y, z);
            if (MistRotors.supports(state)) {
                rotors.add(cursor.immutable());
                continue;
            }
            var shape = state.getCollisionShape(level, cursor);
            if (shape.isEmpty()) continue;
            int id = i;
            shape.forAllBoxes((a,b,c,u,v,w) -> {
                boxes.add(id);
                boxes.add((float)(x+a)); boxes.add((float)(y+b)); boxes.add((float)(z+c));
                boxes.add((float)(x+u)); boxes.add((float)(y+v)); boxes.add((float)(z+w));
            });
        }
        snapshot = new MistDiffusion.Section(origin,boxes.toFloatArray());
        // A machine state update or a rotor speed change need not restart static diffusion.
        long hash = origin.asLong();
        for (float value:snapshot.boxes()) hash = (hash ^ Float.floatToIntBits(value))*1099511628211L;
        signature = hash;
    }

    // Most sections only need a CPU collision snapshot. Upload faces lazily
    // when this section moves relative to a source in another space.
    Mesh mesh() {
        if (mesh!=null) return mesh;
        var vertices=new FloatArrayList();
        float[] b=snapshot.boxes();
        boolean[] full=new boolean[4096];
        for (int i=0;i<b.length;i+=7) {
            int id=(int)b[i];
            int x=id&15, y=id>>8, z=(id>>4)&15;
            full[id]=b[i+1]==x && b[i+2]==y && b[i+3]==z && b[i+4]==x+1 && b[i+5]==y+1 && b[i+6]==z+1;
        }
        for (int i=0;i<b.length;i+=7) {
            int id=(int)b[i];
            for (var d:FACES) {
                if (full[id]) {
                    int x=(id&15)+d.getStepX(), y=(id>>8)+d.getStepY(), z=((id>>4)&15)+d.getStepZ();
                    if ((x|y|z)>>>4==0 && full[cell(x,y,z)]) continue;
                }
                face(vertices,d,b[i+1],b[i+2],b[i+3],b[i+4],b[i+5],b[i+6],id);
            }
        }
        return mesh=new Mesh(vertices);
    }

    void close() {
        if (mesh!=null) mesh.close();
    }

    static void append(FloatArrayList vertices, VoxelShape shape, int x, int y, int z, int id) {
        shape.forAllBoxes((a,b,c,u,v,w) -> {
            for (Direction d : FACES)
                face(vertices, d, (float)(x+a),(float)(y+b),(float)(z+c),
                        (float)(x+u),(float)(y+v),(float)(z+w), id);
        });
    }

    private static final int[] ORDER = {0,1,3,0,3,2};
    private static void face(FloatArrayList out, Direction face, float x,float y,float z,
                             float u,float v,float w,int id) {
        for (int corner : ORDER) {
            boolean a = (corner & 1) != 0, b = (corner & 2) != 0;
            float dx = a ? u : x, dy = b ? v : y, dz = b ? w : z;
            switch (face) {
                case EAST, WEST -> { dx = face == Direction.EAST ? u : x; dy = a ? v : y; }
                case UP, DOWN -> dy = face == Direction.UP ? v : y;
                case SOUTH, NORTH -> dz = face == Direction.SOUTH ? w : z;
            }
            out.add(dx); out.add(dy); out.add(dz); out.add(id);
        }
    }

    static final class Mesh implements AutoCloseable {
        final int buffer, count;
        Mesh(FloatArrayList data) {
            count = data.size() / 4;
            buffer = count == 0 ? 0 : GL45.glCreateBuffers();
            if (buffer != 0) GL45.glNamedBufferData(buffer, data.toFloatArray(), GL45.GL_STATIC_DRAW);
        }
        public void close() {
            if (buffer != 0) GL45.glDeleteBuffers(buffer);
        }
    }
}
