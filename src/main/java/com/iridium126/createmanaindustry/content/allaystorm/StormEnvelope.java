package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.*;
import net.minecraft.core.BlockPos;

/** Original shell spans survive excavation. Two enclosed axes tolerate a cracked geode. */
final class StormEnvelope {
    private final int x0,y0,z0,nx,ny,nz;
    private final byte[] spans;
    final BlockPos center;

    StormEnvelope(Collection<BlockPos> shell) {
        var a = shell.isEmpty() ? BlockPos.ZERO : shell.iterator().next();
        int x=a.getX(), y=a.getY(), z=a.getZ(), maxX=x, maxY=y, maxZ=z;
        for (var p : shell) {
            x=Math.min(x,p.getX()); y=Math.min(y,p.getY()); z=Math.min(z,p.getZ());
            maxX=Math.max(maxX,p.getX()); maxY=Math.max(maxY,p.getY()); maxZ=Math.max(maxZ,p.getZ());
        }
        x0=x; y0=y; z0=z;
        nx=maxX-x+1; ny=maxY-y+1; nz=maxZ-z+1;
        center = new BlockPos(x+nx/2,y+ny/2,z+nz/2);
        if ((long)nx*ny*nz>65536) { spans=new byte[0]; return; }
        spans = new byte[nx*ny*nz];
        for (var p : shell) spans[index(p)] = 4;
        for (int i=0;i<spans.length;i++) {
            if (i%nx==0) fill(i,1,nx);
            if (i/nx%ny==0) fill(i,nx,ny);
            if (i<nx*ny) fill(i,nx*ny,nz);
        }
    }

    private void fill(int start,int stride,int size) {
        int end=start+stride*(size-1);
        while (start<=end && spans[start]<4) start+=stride;
        while (end>start && spans[end]<4) end-=stride;
        for (int i=start;i<=end;i+=stride) spans[i]++;
    }

    private int index(BlockPos p) {
        int x=p.getX()-x0, y=p.getY()-y0, z=p.getZ()-z0;
        if (x<0 || x>=nx || y<0 || y>=ny || z<0 || z>=nz) return -1;
        return x+nx*(y+ny*z);
    }

    boolean inside(BlockPos p) {
        int i=index(p);
        return i>=0 && i<spans.length && spans[i]>=2;
    }
}
