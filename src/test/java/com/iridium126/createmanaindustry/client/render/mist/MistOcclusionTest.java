package com.iridium126.createmanaindustry.client.render.mist;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaterniond;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MistOcclusionTest {
    @Test void rebuildKeepsCommittedSlotUntilUploadButNeverSharesBetweenOwners() {
        var entry=new MistFields.Entry();
        var pos=net.minecraft.core.BlockPos.ZERO;
        entry.active=new MistFields.Key(pos,null,6,1);
        entry.field=new MistDiffusion(6).march(null);
        entry.start=24;
        var next=new MistFields.Key(pos,null,6,2);
        assertTrue(MistFields.update(entry,next,java.util.List.of(),false,30,0,0));
        entry.target=next;
        entry.pending=new java.util.concurrent.FutureTask<>(() -> null);
        assertTrue(MistFields.update(entry,next,java.util.List.of(),true,30,0,0));
        assertEquals(24,entry.start);
        assertEquals(1,entry.active.geometry());
        entry.pending=null;
        assertFalse(MistFields.update(entry,new MistFields.Key(pos,UUID.randomUUID(),6,2),
                java.util.List.of(),false,30,0,0));
        assertNull(entry.field);
    }

    @Test void resizingOrAddingFirstObstacleDoesNotRestartVisibleMist() {
        var pos=net.minecraft.core.BlockPos.ZERO;
        var old=new MistDiffusion(4).march(null);
        var resized=MistDiffusion.solve(pos,7,java.util.List.of(),old);
        assertEquals(0,sample(resized,2,0,0,2));
        assertEquals(255,sample(resized,5,0,0,2));
        var open=MistDiffusion.solve(pos,6,java.util.List.of(),null,true);
        assertEquals(0,sample(open,2,0,0,2));
    }

    @Test void sweptDiskBlocksInsideButMistReachesBehindOnAllAxes() {
        for (int axis=0;axis<3;axis++) {
            var sweep=new MistSweep(net.minecraft.core.Direction.Axis.Y);
            sweep.box(0,0,0,2.5f,1,1);
            float x=axis==0?2:0,y=axis==1?2:0,z=axis==2?2:0;
            var disk=sweep.place(axis,1,x,y,z);
            var field=MistDiffusion.solve(net.minecraft.core.BlockPos.ZERO,10,
                    java.util.List.of(disk),null,false);
            assertEquals(0,sample(field,x,y,z,0));
            assertEquals(255,sample(field,2*x,2*y,2*z,0));
            assertTrue(sample(field,2*x,2*y,2*z,1)>0);
        }
    }

    @Test void thinSweepCutsEdgesAndPreservesBore() {
        var grid=new MistDiffusion(7);
        grid.ring(0,1,0,0,-.01f,.01f,0,12);
        assertEquals(0,sample(grid.march(null),3,0,0,0));
        var hollow=new MistDiffusion(7);
        hollow.ring(0,1,0,0,-.01f,.01f,1,12);
        assertEquals(255,sample(hollow.march(null),3,0,0,0));
    }

    static int sample(MistDiffusion.Field field,float x,float y,float z,int channel) {
        int n=field.side();
        float mid=(n-1)*.5f;
        int i=Math.round(mid+x*field.scale())+n*(Math.round(mid+y*field.scale())+n*Math.round(mid+z*field.scale()));
        return field.rgba()[4*i+channel]&255;
    }

    @Test void thinWallOpeningAnimatesOnlyNewCellsAndClosesImmediately() {
        var closed=new MistDiffusion(6);
        closed.box(.99f,-8,-8,1.01f,8,8);
        var before=closed.march(null);
        assertEquals(0,sample(before,2,0,0,0));
        var opened=new MistDiffusion(6);
        opened.box(.99f,-8,-8,1.01f,0,8);
        var after=opened.march(before);
        assertEquals(255,sample(after,2,0,0,0));
        assertEquals(255,sample(after,2,0,0,2));
        assertEquals(0,sample(after,-2,0,0,2));
        assertTrue(sample(after,3,0,0,3)>sample(after,2,0,0,3));
        var again=new MistDiffusion(6);
        again.box(.99f,-8,-8,1.01f,8,8);
        assertEquals(0,sample(again.march(after),2,0,0,0));
    }

    @Test void uTurnAddsPathLengthAndCannotCrossSealedShell() {
        var grid=new MistDiffusion(8);
        grid.box(.5f,-10,-10,1.5f,10,2);
        var around=grid.march(null);
        assertEquals(255,sample(around,2,0,0,0));
        assertTrue(sample(around,2,0,0,1)>30);
        assertEquals(0,sample(around,-2,0,0,1));
        var shell=new MistDiffusion(8);
        for (int i:new int[]{-2,1}) {
            shell.box(i,-2,-2,i+1,2,2);
            shell.box(-2,i,-2,2,i+1,2);
            shell.box(-2,-2,i,2,2,i+1);
        }
        var sealed=shell.march(null);
        assertEquals(255,sample(sealed,0,0,0,0));
        assertEquals(0,sample(sealed,3,0,0,0));
    }

    @Test void maxRadiusAndNegativeCoordinatesExcludeOnlyEmitter() {
        var pos=new net.minecraft.core.BlockPos(-17,-17,-17);
        var section=new MistDiffusion.Section(new net.minecraft.core.BlockPos(-32,-32,-32),
                new float[]{4095,15,15,15,16,16,16});
        var field=MistDiffusion.solve(pos,32,java.util.List.of(section),null);
        assertEquals(255,sample(field,30,0,0,0));
        assertEquals(0,sample(field,31,31,31,0));
    }

    @Test void sweptArmPreservesBoreAndCoversFullCircle() {
        var sweep=new MistSweep(net.minecraft.core.Direction.Axis.Y);
        sweep.box(2,0,0,3,1,1);
        var mesh=sweep.mesh();
        float min=10,max=-10;
        for (int i=0;i<mesh.size();i+=4) {
            float x=mesh.getFloat(i)-.5f,z=mesh.getFloat(i+2)-.5f;
            assertTrue(x*x+z*z>=2.249f);
            min=Math.min(min,x);
            max=Math.max(max,x);
        }
        assertTrue(min<-2.5f && max>2.5f);
    }

    @Test void speedThresholdIncludesBothDirectionsAndWrappedAngles() {
        for (float sign : new float[]{1,-1}) {
            for (int speed : new int[]{0,16,32,33,64,256}) {
                assertEquals(speed <= 32,MistRotors.animate(speed*sign));
                assertEquals(speed <= 32,MistContraptions.animateDelta((speed*.3f-360)*sign));
            }
        }
    }

    @Test void plotCoordinatesKeepSubBlockPrecision() {
        var anchor = new Vec3(28_000_000.5,80.5,-24_000_000.5);
        var world = new Vec3(100.25,12.125,20.5);
        var space = new MistSpaces.Space(UUID.randomUUID(),new Quaterniond().rotateZ(Math.PI/2),
                anchor,world,null,0,0,0,0,0,0);
        var source = space.localCenter(world.add(-.125,2.25,-.0625));
        assertEquals(0,source.distanceTo(anchor.add(2.25,.125,-.0625)),1e-8);
    }

    @Test void sectionCellsWorkAtNegativePlotPositions() {
        for (int i = 0; i < 4096; i++)
            assertEquals(i,MistGeometry.cell((i&15)-16, (i>>8)-32, ((i>>4)&15)-48));
    }

    @Test void faceCullingKeepsBothSidesOfCubeSeams() {
        assertEquals(63,MistOcclusion.faceMask(new Matrix4f().translate(-8,-8,-8),8,9));
        assertEquals(1,MistOcclusion.faceMask(new Matrix4f().translate(32,0,0),.5f,1.5f));
        assertEquals(1|8,MistOcclusion.faceMask(new Matrix4f().translate(32,-32,0),.5f,1.5f));
        assertEquals(2|4|32,MistOcclusion.faceMask(new Matrix4f().translate(-32,32,-32),.5f,1.5f));
    }
}
