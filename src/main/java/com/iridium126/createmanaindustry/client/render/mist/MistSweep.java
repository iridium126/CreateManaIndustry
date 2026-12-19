package com.iridium126.createmanaindustry.client.render.mist;

import it.unimi.dsi.fastutil.floats.FloatArrayList;
import net.minecraft.core.Direction;

import java.util.*;

/** Revolution about a positive local axis through the block center. An annulus
 * preserves the bore of an eccentric rotor instead of filling its whole AABB. */
final class MistSweep {
    private record Slab(float low, float high) {}
    private record Band(float inner, float outer) {}
    private final Map<Slab,List<Band>> bands = new LinkedHashMap<>();
    private final int h, u, v;

    MistSweep(Direction.Axis axis) {
        h = axis.ordinal();
        u = (h+1)%3;
        v = (h+2)%3;
    }

    void box(float x,float y,float z,float a,float b,float c) {
        float[] lo={x,y,z}, hi={a,b,c};
        float inner = radius(nearest(lo[u],hi[u]),nearest(lo[v],hi[v]));
        float outer = radius(farthest(lo[u],hi[u]),farthest(lo[v],hi[v]));
        add(lo[h],hi[h],inner,outer);
    }

    private static float nearest(float a,float b) { return Math.max(0,Math.max(a-.5f,.5f-b)); }
    private static float farthest(float a,float b) { return Math.max(Math.abs(a-.5f),Math.abs(b-.5f)); }
    private static float radius(float a,float b) { return (float)Math.sqrt(a*a+b*b); }

    // Project baked triangles onto axial and radial intervals. Sloped faces
    // conservatively cover their complete interval, including between teeth.
    void triangles(FloatArrayList points) {
        for (int i=0;i<points.size();i+=12) {
            float low=Float.POSITIVE_INFINITY, high=Float.NEGATIVE_INFINITY;
            float inner=Float.POSITIVE_INFINITY, outer=0;
            boolean positive=true,negative=true;
            for (int j=0;j<3;j++) {
                int p=i+4*j, q=i+4*((j+1)%3);
                float height=points.getFloat(p+h);
                low=Math.min(low,height);
                high=Math.max(high,height);
                float x=points.getFloat(p+u)-.5f, y=points.getFloat(p+v)-.5f;
                float dx=points.getFloat(q+u)-.5f-x, dy=points.getFloat(q+v)-.5f-y;
                float cross=x*dy-y*dx;
                positive &= cross>0;
                negative &= cross<0;
                float t=Math.clamp(-(x*dx+y*dy)/Math.max(1e-15f,dx*dx+dy*dy),0f,1f);
                inner=Math.min(inner,radius(x+t*dx,y+t*dy));
                outer=Math.max(outer,radius(x,y));
            }
            add(low,high,positive || negative ? 0 : inner,outer);
        }
    }

    private void add(float low,float high,float inner,float outer) {
        if (outer<=0) return;
        bands.computeIfAbsent(new Slab(low,high),k -> new ArrayList<>()).add(new Band(inner,outer));
    }

    private record Ring(float low,float high,float inner,float outer) {}
    private final List<Ring> rings=new ArrayList<>();

    // Only shared-space, axis-aligned sweeps enter the diffusion cache.
    // These parameters are independent of instantaneous rotor angle.
    record Placed(MistSweep shape,int axis,int sign,float x,float y,float z) implements MistDiffusion.Obstacle {
        public void clip(MistDiffusion grid,net.minecraft.core.BlockPos source) {
            for (var ring:shape.rings) {
                float low=sign>0 ? ring.low-.5f : .5f-ring.high;
                float high=sign>0 ? ring.high-.5f : .5f-ring.low;
                grid.ring(axis,x,y,z,low,high,ring.inner,ring.outer);
            }
        }
    }

    private void finish() {
        if (!rings.isEmpty()) return;

        for (var entry:bands.entrySet()) {
            var list=entry.getValue();
            list.sort(Comparator.comparingDouble(Band::inner));
            float inner=list.getFirst().inner, outer=list.getFirst().outer;
            for (var band:list) {
                if (band.inner>outer+1e-5f) {
                    rings.add(new Ring(entry.getKey().low,entry.getKey().high,inner,outer));
                    inner=band.inner;
                }
                outer=Math.max(outer,band.outer);
            }
            rings.add(new Ring(entry.getKey().low,entry.getKey().high,inner,outer));
        }
        bands.clear();
    }

    Placed place(int axis,int sign,float x,float y,float z) {
        finish();
        return new Placed(this,axis,sign,x,y,z);
    }

    FloatArrayList mesh() {
        finish();
        var result=new FloatArrayList();
        for (var r:rings) ring(result,new Slab(r.low,r.high),r.inner,r.outer);
        return result;
    }

    private void ring(FloatArrayList out,Slab slab,float inner,float outer) {
        int sides=Math.clamp((int)Math.ceil(32*Math.sqrt(outer)),32,160);
        float r=outer/(float)Math.cos(Math.PI/sides);
        float[] a=new float[12], b=new float[12];
        for (int i=0;i<=sides;i++) {
            double angle=2*Math.PI*(i%sides)/sides;
            for (int j=0;j<4;j++) {
                float radius=(j&1)==0 ? inner : r;
                b[3*j+h]=j<2 ? slab.low : slab.high;
                b[3*j+u]=.5f+radius*(float)Math.cos(angle);
                b[3*j+v]=.5f+radius*(float)Math.sin(angle);
            }
            if (i>0) {
                quad(out,a,b,0,1);
                if (slab.high>slab.low) {
                    quad(out,a,b,2,3);
                    quad(out,a,b,1,3);
                    if (inner>0) quad(out,a,b,0,2);
                }
            }
            float[] tmp=a; a=b; b=tmp;
        }
    }

    private static void quad(FloatArrayList out,float[] a,float[] b,int i,int j) {
        point(out,a,i); point(out,a,j); point(out,b,j);
        point(out,a,i); point(out,b,j); point(out,b,i);
    }
    private static void point(FloatArrayList out,float[] pos,int i) {
        out.add(pos[3*i]); out.add(pos[3*i+1]); out.add(pos[3*i+2]); out.add(-2);
    }
}
