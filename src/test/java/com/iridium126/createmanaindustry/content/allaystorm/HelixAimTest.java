package com.iridium126.createmanaindustry.content.allaystorm;

import java.util.BitSet;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class HelixAimTest {
    private static HelixAim straight(Vec3 v) {
        var aim = new HelixAim();
        for (int tick = 0; tick <= 10; tick++) {
            Vec3 p = v.scale(tick / 20.);
            aim.observe(tick, p.x, p.y, p.z);
        }
        return aim;
    }

    @Test void fastClimbingTargetIsInterceptedBeyondTheOldPlane() {
        Vec3 v = new Vec3(0, 14.4, 19.2), p = new Vec3(54, 0, 0);
        var motion = straight(v).motion(10);
        Vec3 intercept = motion.predict(Vec3.ZERO, p, HelixTemplate.SPEAR, 0);
        double t = intercept.subtract(p).length() / v.length();
        assertTrue(t > 1 && t < 2.5);
        assertEquals(0, intercept.distanceTo(p.add(v.scale(t))), 1e-6);
        assertEquals(24 + 28*(t-.075), intercept.length(), .06);
        Vec3 axis = intercept.normalize();
        assertTrue(p.dot(axis) + 12 < intercept.length());
        assertEquals(intercept.length()+12, HelixAim.exit(Vec3.ZERO, axis, p, intercept), 1e-6);
        Vec3 classic = motion.predict(Vec3.ZERO, p, HelixTemplate.VERSION, 0);
        assertTrue(classic.y > 0 && classic.z > 0 && classic.distanceTo(p) <= 24*2.5);
        assertEquals(66, HelixAim.exit(Vec3.ZERO, new Vec3(1,0,0), p, p.scale(.5)), 1e-6);
    }

    @Test void turnRateAndVerticalComponentArePredictedTogether() {
        HelixAim aim = new HelixAim();
        for (int i=0; i<=10; i++) {
            double t = (i-10)*.05;
            aim.observe(i, 40*Math.cos(.6*t), 100-4*t, 40*Math.sin(.6*t));
        }
        var motion=aim.motion(10);
        assertEquals(.6,motion.yawRate(),1e-6);
        Vec3 target = motion.at(new Vec3(40,100,0),1);
        assertEquals(0,target.distanceTo(new Vec3(40*Math.cos(.6),96,40*Math.sin(.6))),1e-6);
    }

    @Test void predictionAccountsForPlaybackBeforeThrustButNeverBeyondItsHorizon() {
        Vec3 position=new Vec3(54,0,0);
        var motion=straight(new Vec3(0,0,12)).motion(10);
        double delay=StormAttackScheduler.Wave.START_DELAY+HelixGatherFrame.DELAY+HelixGatherFrame.STEP*.5;
        Vec3 p=motion.predict(Vec3.ZERO,position,HelixTemplate.SPEAR,delay);
        assertEquals(p.length(),24+28*(p.z/12-delay-.075),.06);
        var evasive=new HelixAim.Motion(motion.velocity(),0,.5);
        assertEquals(new Vec3(54,0,6),evasive.predict(Vec3.ZERO,position,HelixTemplate.SPEAR,delay));
        assertEquals(motion.predict(Vec3.ZERO,position,HelixTemplate.SPEAR,0),
                motion.predict(Vec3.ZERO,position,HelixTemplate.SPEAR,-1));
    }

    @Test void teleportsPausesReversalsAndWireRangeAreBounded() {
        HelixAim aim = straight(new Vec3(20,0,0));
        assertEquals(HelixAim.Motion.STILL,aim.motion(11));
        for(int i=1;i<=5;i++)aim.observe(10+i,10-i,0,0);
        assertEquals(.5,aim.motion(15).limit());
        aim.observe(16,500,0,0);
        assertEquals(HelixAim.Motion.STILL,aim.motion(16));
        aim.observe(20,501,0,0);
        assertEquals(HelixAim.Motion.STILL,aim.motion(20));
        Vec3 x = new Vec3(1,0,0);
        assertEquals(928,HelixAim.exit(Vec3.ZERO,x,x.scale(910),x.scale(1100)));
        assertTrue(HelixAim.exit(Vec3.ZERO,x,x.scale(920),x.scale(910))>928);
        assertEquals(-20,HelixAim.exit(Vec3.ZERO,x,x.scale(-60),x.scale(-70)));
        var runaway = straight(new Vec3(40,0,0)).motion(10);
        assertEquals(x.scale(48),runaway.predict(Vec3.ZERO,x.scale(48),HelixTemplate.SPEAR,0));
    }

    @Test void airborneDrawFavoursSpearAndBothVariantsRemainReachable() {
        var m = straight(new Vec3(24,0,0)).motion(10);
        int air=0,ground=0;
        for(int i=0;i<1024;i++){
            if(m.template(i,true)==HelixTemplate.SPEAR)air++;
            if(m.template(i,false)==HelixTemplate.SPEAR)ground++;
        }
        assertTrue(air>680&&air<870);
        assertTrue(ground>160&&ground<350);
    }

    @Test void eightBalancedConesReuseBothStrandsAndStayInsideSpeedLimit() {
        assertTrue(HelixTemplate.available(HelixTemplate.SPEAR));
        int[][] arms=new int[8][2];
        for(int rank=0;rank<4096;rank++){
            int cone=HelixTemplate.squad(HelixTemplate.SPEAR,rank)-1;
            assertEquals(0,HelixTemplate.squad(HelixTemplate.VERSION,rank));
            arms[cone][rank/2048]++;
            double q=HelixTemplate.coordinate(2,rank,0);
            double r=Math.hypot(HelixTemplate.coordinate(2,rank,1),HelixTemplate.coordinate(2,rank,2));
            assertTrue(q>=0&&q<=30&&r<=9.25-8.35*q/30+.0001);
            assertTrue(Math.hypot(28,r*1.4)<32);
            assertTrue(r+21.5<32);
            if(rank<2048){
                assertEquals(q,HelixTemplate.coordinate(2,rank+2048,0));
                for(int i=1;i<3;i++)assertEquals(-HelixTemplate.coordinate(2,rank,i),HelixTemplate.coordinate(2,rank+2048,i));
            }
        }
        for(int[] pair:arms)assertArrayEquals(new int[]{256,256},pair);
        BitSet eligible=new BitSet();
        eligible.set(0,4096);
        BitSet ready=(BitSet)eligible.clone();
        ready.clear(0,52);
        assertFalse(HelixTemplate.conesReady(ready,eligible));
        ready.set(51);
        assertTrue(HelixTemplate.conesReady(ready,eligible));
        eligible.clear(0,51);
        assertTrue(HelixTemplate.conesReady(ready,eligible));
        ready.clear(2048+256,2048+512);
        assertFalse(HelixTemplate.conesReady(ready,eligible));
    }
}
