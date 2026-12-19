package com.iridium126.createmanaindustry.client.render.mist;

import it.unimi.dsi.fastutil.ints.IntHeapPriorityQueue;
import net.minecraft.core.BlockPos;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Local fast marching on six face connections. Workers only see immutable section snapshots. */
final class MistDiffusion {
    interface Obstacle { void clip(MistDiffusion grid, BlockPos source); }
    record Section(BlockPos origin, float[] boxes) implements Obstacle {
        public void clip(MistDiffusion grid, BlockPos source) {
            int self = (source.getX() >> 4) == (origin.getX() >> 4)
                    && (source.getY() >> 4) == (origin.getY() >> 4)
                    && (source.getZ() >> 4) == (origin.getZ() >> 4)
                    ? MistGeometry.cell(source.getX(),source.getY(),source.getZ()) : -1;
            float x = origin.getX()-source.getX()-.5f;
            float y = origin.getY()-source.getY()-.5f;
            float z = origin.getZ()-source.getZ()-.5f;
            var b = boxes;
            for (int i=0; i<b.length; i+=7) if (b[i]!=self)
                grid.box(x+b[i+1],y+b[i+2],z+b[i+3],x+b[i+4],y+b[i+5],z+b[i+6]);
        }
    }
    record Field(int side, int scale, byte[] rgba) {}
    private final int n, plane, scale;
    private final byte[] cuts;
    private final int[] steps;
    private final float[] distance;
    private final IntHeapPriorityQueue queue = new IntHeapPriorityQueue();
    private static final int DONE = 64, SOLID = 63;

    MistDiffusion(int radius) {
        scale = radius <= 16 ? 2 : 1;
        n = scale == 2 ? radius*4+2 : radius*2+1;
        plane = n*n;
        steps = new int[]{-1,1,-n,n,-plane,plane};
        cuts = new byte[n*plane];
        distance = new float[cuts.length];
        Arrays.fill(distance,Float.POSITIVE_INFINITY);
    }

    static Field solve(BlockPos source, int radius, List<Section> sections, Field previous) {
        return solve(source,radius,sections,previous,false);
    }

    static Field solve(BlockPos source, int radius, List<? extends Obstacle> obstacles, Field previous, boolean open) {
        var grid = new MistDiffusion(radius);
        for (var obstacle : obstacles) obstacle.clip(grid,source);
        return grid.march(previous,open);
    }

    // Slice an annulus along both transverse grid directions. Each strip cuts
    // transverse edges and axial edges (even when the slab lies between nodes).
    void ring(int axis,float x,float y,float z,float low,float high,float inner,float outer) {
        float[] center={x,y,z}, min=new float[3], max=new float[3];
        min[axis]=center[axis]+low;
        max[axis]=center[axis]+high;
        float mid=(n-1)*.5f;
        if (min[axis]*scale>mid || max[axis]*scale < -mid) return;
        for (int d=1;d<=2;d++) {
            int u=(axis+d)%3, v=3-axis-u;
            int start=Math.max(0,(int)Math.ceil(mid+(center[u]-outer)*scale));
            int end=Math.min(n-1,(int)Math.floor(mid+(center[u]+outer)*scale));
            for (int i=start;i<=end;i++) {
                float p=(i-mid)/scale;
                float sq=(p-center[u])*(p-center[u]);
                float a=(float)Math.sqrt(Math.max(0,inner*inner-sq));
                float b=(float)Math.sqrt(Math.max(0,outer*outer-sq));
                min[u]=max[u]=p;
                min[v]=center[v]-b;
                max[v]=center[v]+(a==0 ? b : -a);
                box(min[0],min[1],min[2],max[0],max[1],max[2]);
                if (a>0) {
                    min[v]=center[v]+a;
                    max[v]=center[v]+b;
                    box(min[0],min[1],min[2],max[0],max[1],max[2]);
                }
            }
        }
    }

    // Clip each of the three families of grid edges against the actual collision
    // boxes. Even a pane thinner than one cell severs the edges it crosses.
    void box(float x,float y,float z,float u,float v,float w) {
        float half = (n-1)*.5f;
        x=x*scale+half; y=y*scale+half; z=z*scale+half;
        u=u*scale+half; v=v*scale+half; w=w*scale+half;
        int x0=Math.max(0,(int)Math.floor(x)), y0=Math.max(0,(int)Math.floor(y)), z0=Math.max(0,(int)Math.floor(z));
        int x1=Math.min(n-1,(int)Math.ceil(u)), y1=Math.min(n-1,(int)Math.ceil(v)), z1=Math.min(n-1,(int)Math.ceil(w));
        for (int k=z0;k<=z1;k++) for (int j=y0;j<=y1;j++) for (int i=x0;i<=x1;i++) {
            int index = k*plane+j*n+i;
            boolean a=i>=x && i<=u, b=j>=y && j<=v, c=k>=z && k<=w;
            if (a && b && c) cuts[index]=SOLID;
            else if (b && c) cuts[index]|=i<x ? 2 : 1;
            else if (a && c) cuts[index]|=j<y ? 8 : 4;
            else if (a && b) cuts[index]|=k<z ? 32 : 16;
        }
    }

    private int neighbor(int i, int face) {
        if ((cuts[i] & (1<<face))!=0) return -1;
        int coord = switch (face>>1) { case 0 -> i%n; case 1 -> i/n%n; default -> i/plane; };
        if (coord == ((face&1)==0 ? 0 : n-1)) return -1;
        return i+steps[face];
    }

    private float axis(int i, int face) {
        int a=neighbor(i,face), b=neighbor(i,face+1);
        return Math.min(a>=0 && (cuts[a]&DONE)!=0 ? distance[a] : Float.POSITIVE_INFINITY,
                b>=0 && (cuts[b]&DONE)!=0 ? distance[b] : Float.POSITIVE_INFINITY);
    }

    // Upwind Eikonal update avoids the diamond-shaped front of Manhattan flood fill.
    private float arrival(int i) {
        float a=axis(i,0), b=axis(i,2), c=axis(i,4);
        if (a>b) { float t=a; a=b; b=t; }
        if (b>c) { float t=b; b=c; c=t; }
        if (a>b) { float t=a; a=b; b=t; }
        if (a+1<=b) return a+1;
        float t=(a+b+(float)Math.sqrt(2-(a-b)*(a-b)))*.5f;
        if (t<=c) return t;
        return (a+b+c+(float)Math.sqrt(Math.max(0,3-(a-b)*(a-b)-(a-c)*(a-c)-(b-c)*(b-c))))/3;
    }

    private void offer(int i, float d) {
        if (d>=distance[i] || d>n*.5f+1) return;
        distance[i]=d;
        // 19 bits for up to 66^3 nodes, 12 bits of ordered travel time.
        queue.enqueue((Math.round(d*64)<<19)|i);
    }

    Field march(Field previous) {
        return march(previous,false);
    }

    private static boolean reached(Field old,float x,float y,float z) {
        if (old==null) return false;
        int s=old.side;
        float mid=(s-1)*.5f;
        int i=Math.round(mid+x*old.scale),j=Math.round(mid+y*old.scale),k=Math.round(mid+z*old.scale);
        return i>=0 && j>=0 && k>=0 && i<s && j<s && k<s && old.rgba[4*(i+s*(j+s*k))]!=0;
    }

    private Field march(Field previous,boolean open) {
        int lo=(n-1)/2, hi=n/2;
        for (int z=lo;z<=hi;z++) for (int y=lo;y<=hi;y++) for (int x=lo;x<=hi;x++) {
            int i=z*plane+y*n+x;
            if (cuts[i]!=SOLID) offer(i,lo==hi ? 0 : .8660254f);
        }
        byte[] data = new byte[cuts.length*4];

        float mid=(n-1)*.5f;
        while (!queue.isEmpty()) {
            if (Thread.currentThread().isInterrupted()) throw new CancellationException();
            int i=queue.dequeueInt() & 0x7ffff;
            if ((cuts[i]&DONE)!=0) continue;
            cuts[i]|=DONE;
            float x=i%n-mid, y=i/n%n-mid, z=i/plane-mid;
            float radial=(float)Math.sqrt(x*x+y*y+z*z);
            // Compensate for first-order grid error in free space.
            float detour=Math.max(0,distance[i]-radial-1f);
            int p=i*4;
            data[p]=(byte)255;
            data[p+1]=(byte)Math.min(255,Math.round(detour*255/mid));
            data[p+2]=(byte)(open || reached(previous,x/scale,y/scale,z/scale) ? 0 : 255);
            data[p+3]=(byte)Math.min(255,Math.round((radial+detour)*255/mid));
            for (int f=0;f<6;f++) {
                int j=neighbor(i,f);
                if (j<0 || (cuts[j]&DONE)!=0 || cuts[j]==SOLID || (cuts[j]&(1<<(f^1)))!=0) continue;
                offer(j,arrival(j));
            }
        }
        return new Field(n,scale,data);
    }
}
