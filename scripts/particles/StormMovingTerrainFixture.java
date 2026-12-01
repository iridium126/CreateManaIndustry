package com.iridium126.createmanaindustry.client.allaystorm;

/** Graphics-driver fixtures use the same packed rows as a Sable scene. */
public final class StormMovingTerrainFixture {
    private StormMovingTerrainFixture() {}

    public static int[] box(float x, float y, float z, float x1, float y1, float z1, int kind) {
        return new int[]{bits(x),bits(y),bits(z),8,bits(x1),bits(y1),bits(z1),kind};
    }

    public static int[] scene(int geometryOffset, float x, float y, float z, float nextX, float angle, int stamp) {
        int[] pose = new int[32];
        pose[0]=8;pose[1]=12;
        var bounds=box(Math.min(x,nextX)-8,y-4,z-8,Math.max(x,nextX)+8,y+4,z+8,0);
        System.arraycopy(bounds,0,pose,4,bounds.length);
        pose[12]=bits(x);pose[13]=bits(y);pose[14]=bits(z);pose[15]=geometryOffset;
        pose[16]=bits(nextX);pose[17]=bits(y);pose[18]=bits(z);pose[19]=8;
        pose[23]=bits(1);pose[25]=bits((float)Math.sin(angle/2));pose[27]=bits((float)Math.cos(angle/2));
        pose[28]=bits(angle);pose[29]=stamp;
        return pose;
    }

    public static int[] pair(int offset, float x, float y, float z, float turn, int stamp) {
        var left=scene(offset,x,y,z,x+.1f,turn,stamp);
        var right=scene(offset,x+4,y,z-1,x+3.9f,turn,stamp+1);
        var poses=new int[68];
        poses[0]=24;poses[1]=28;
        var root=box(x-8,y-4,z-9,x+12,y+4,z+8,-1);
        System.arraycopy(root,0,poses,4,8);
        System.arraycopy(left,4,poses,12,8);
        System.arraycopy(right,4,poses,20,8);
        poses[7]=24;poses[15]=16;poses[23]=24;poses[27]=1;
        System.arraycopy(left,12,poses,28,20);
        System.arraycopy(right,12,poses,48,20);
        return poses;
    }

    private static int bits(float value) { return Float.floatToRawIntBits(value); }
}
