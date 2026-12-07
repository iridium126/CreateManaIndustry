package com.iridium126.createmanaindustry.compat.trickster.partition;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Inclusive block coordinates. Geometry deliberately uses doubles rather than packed BlockPos. */
public record PartitionBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    public PartitionBounds {
        if (minX > maxX || minY > maxY || minZ > maxZ) throw new IllegalArgumentException("Reversed partition");
    }
    public static PartitionBounds between(double ax,double ay,double az,double bx,double by,double bz) {
        int x=floor(ax),y=floor(ay),z=floor(az),u=floor(bx),v=floor(by),w=floor(bz);
        return new PartitionBounds(Math.min(x,u),Math.min(y,v),Math.min(z,w),Math.max(x,u),Math.max(y,v),Math.max(z,w));
    }
    private static int floor(double value) {
        double f=Math.floor(value);
        if (!Double.isFinite(f) || f<Integer.MIN_VALUE || f>Integer.MAX_VALUE) throw new IllegalArgumentException("Invalid coordinate");
        return (int)f;
    }
    public long blocks() { return Math.multiplyExact(Math.multiplyExact((long)maxX-minX+1,(long)maxY-minY+1),(long)maxZ-minZ+1); }
    public long cost() { return Math.multiplyExact(blocks(),1000); }
    public double low(int axis) { return axis==0?minX:axis==1?minY:minZ; }
    public double high(int axis) { return (axis==0?(double)maxX:axis==1?(double)maxY:maxZ)+1; }
    public boolean contains(double x,double y,double z) {
        return x>=minX&&x<high(0)&&y>=minY&&y<high(1)&&z>=minZ&&z<high(2);
    }
    public boolean crosses(double ax,double ay,double az,double bx,double by,double bz) { return contains(ax,ay,az)!=contains(bx,by,bz); }
    /** Encodes first contact as twice the face index plus the segment fraction. */
    double rayContact(Vec3 from, Vec3 to) {
        double entry = Double.NEGATIVE_INFINITY, exit = Double.POSITIVE_INFINITY;
        int entryFace = 0, exitFace = 0;
        for (int axis = 0; axis < 3; axis++) {
            double start = PartitionHit.component(from, axis);
            double delta = PartitionHit.component(to, axis) - start;
            double lo = low(axis), hi = high(axis);
            if (delta == 0) {
                if (start <= lo || start >= hi) return Double.POSITIVE_INFINITY;
                continue;
            }
            double near = ((delta > 0 ? lo : hi) - start) / delta;
            double far = ((delta > 0 ? hi : lo) - start) / delta;
            if (near > entry) {
                entry = near;
                entryFace = axis * 2 + (delta > 0 ? 0 : 1);
            }
            if (far < exit) {
                exit = far;
                exitFace = axis * 2 + (delta > 0 ? 1 : 0);
            }
            if (entry >= exit || entry > 1 || exit < 0) return Double.POSITIVE_INFINITY;
        }
        if (!(entry < exit)) return Double.POSITIVE_INFINITY;
        double time = entry >= 0 ? entry : exit;
        return time >= 0 && time <= 1 ? (entry >= 0 ? entryFace : exitFace) * 2 + time : Double.POSITIVE_INFINITY;
    }

    AABB box() {
        return new AABB(minX, minY, minZ, high(0), high(1), high(2));
    }

    boolean overlaps(AABB box) {
        return box.maxX >= minX && box.minX <= high(0) && box.maxY >= minY && box.minY <= high(1)
                && box.maxZ >= minZ && box.minZ <= high(2);
    }

    double sweepContact(AABB box, Vec3 from, Vec3 to) {
        double earliest = Double.POSITIVE_INFINITY;
        int hit = 0;
        for (int axis = 0; axis < 3; axis++) {
            double delta = PartitionHit.component(to, axis) - PartitionHit.component(from, axis);
            if (delta == 0) continue;
            double leading = delta > 0 ? box.max(PartitionHit.AXES[axis]) : box.min(PartitionHit.AXES[axis]);
            for (int side = 0; side < 2; side++) {
                double time = ((side == 0 ? low(axis) : high(axis)) - leading) / delta;
                if (time < -1e-7 || time > 1 || time >= earliest) continue;
                time = Math.max(0, time);
                if (sweepOverlap(box, from, to, (axis + 1) % 3, time)
                        && sweepOverlap(box, from, to, (axis + 2) % 3, time)) {
                    earliest = time;
                    hit = axis * 2 + side;
                }
            }
        }
        return hit * 2 + earliest;
    }

    private boolean sweepOverlap(AABB box, Vec3 from, Vec3 to, int axis, double time) {
        double delta = PartitionHit.component(to, axis) - PartitionHit.component(from, axis);
        double lower = box.min(PartitionHit.AXES[axis]) + delta * time;
        double upper = box.max(PartitionHit.AXES[axis]) + delta * time;
        double lo = low(axis), hi = high(axis);
        return (upper > lo || upper == lo && delta > 0) && (lower < hi || lower == hi && delta < 0);
    }

    public boolean conflicts(PartitionBounds b) {
        boolean disjoint=false,inside=true,outside=true;
        for(int i=0;i<3;i++) {
            disjoint|=high(i)<b.low(i)||b.high(i)<low(i);
            inside&=low(i)>b.low(i)&&high(i)<b.high(i);
            outside&=b.low(i)>low(i)&&b.high(i)<high(i);
        }
        return !disjoint&&!inside&&!outside;
    }
    /** Whether a body intersects a surface, excluding mere touching. */
    public boolean straddles(double[] lo,double[] hi) {
        for(int axis=0;axis<3;axis++) for(double face:new double[]{low(axis),high(axis)}) {
            int j=(axis+1)%3,k=(axis+2)%3;
            if(lo[axis]<face-1e-7&&hi[axis]>face+1e-7&&hi[j]>low(j)&&lo[j]<high(j)&&hi[k]>low(k)&&lo[k]<high(k))return true;
        }
        return false;
    }
    /** Earliest continuous contact with a finite face; catches diagonal traversal with both endpoints outside. */
    public double contact(int axis,double[] move,double[] lo,double[] hi) {
        if(move[axis]==0)return Double.POSITIVE_INFINITY;
        double earliest=Double.POSITIVE_INFINITY;
        int j=(axis+1)%3,k=(axis+2)%3;
        for(double face:new double[]{low(axis),high(axis)}) {
            double t;
            if(move[axis]>0&&hi[axis]<=face+1e-7)t=(face-hi[axis])/move[axis];
            else if(move[axis]<0&&lo[axis]>=face-1e-7)t=(face-lo[axis])/move[axis];
            else continue;
            if(t< -1e-7||t>1)continue;t=Math.max(0,t);
            if(overlapsAt(j,t,move,lo,hi)&&overlapsAt(k,t,move,lo,hi))earliest=Math.min(earliest,t);
        }
        return earliest;
    }
    private boolean overlapsAt(int axis,double t,double[] move,double[] lo,double[] hi) {
        double l=lo[axis]+move[axis]*t,h=hi[axis]+move[axis]*t;
        if(h<low(axis)-1e-7||l>high(axis)+1e-7)return false;
        // Entering an edge/corner counts; tangential touching and movement away do not.
        return !(h<=low(axis)+1e-7&&move[axis]<=0)&&!(l>=high(axis)-1e-7&&move[axis]>=0);
    }
    public String encode() { return minX+","+minY+","+minZ+","+maxX+","+maxY+","+maxZ; }
    public static PartitionBounds decode(String value) {
        String[] f=value.split(",",-1);if(f.length!=6)throw new IllegalArgumentException("Invalid partition bounds");
        return new PartitionBounds(Integer.parseInt(f[0]),Integer.parseInt(f[1]),Integer.parseInt(f[2]),Integer.parseInt(f[3]),Integer.parseInt(f[4]),Integer.parseInt(f[5]));
    }
}
