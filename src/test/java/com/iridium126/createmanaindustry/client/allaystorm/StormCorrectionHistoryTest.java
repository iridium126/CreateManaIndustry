package com.iridium126.createmanaindustry.client.allaystorm;

import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.iridium126.createmanaindustry.client.allaystorm.StormCorrectionHistory.Sample;

class StormCorrectionHistoryTest implements StormFeedbackPort {
    final StormCorrectionHistory history = new StormCorrectionHistory();
    private float x, trust, seconds;
    private int count;

    @Override public void correction(int member,float x,float y,float z,float time,float vx,float vy,float vz,float weight) {
        this.x=x;
        trust=weight;
        seconds=time;
        count++;
    }
    @Override public boolean capturePositions(int slot,Vec3 anchor,int players) { throw new AssertionError(); }
    @Override public boolean captureWaveContacts(int slot,int mask,Vec3 aim,Vec3 previous,float time,float dt,
                                                StormWaveContactTarget state) { throw new AssertionError(); }

    private void accept(long tick, double position, double speed, long now) {
        history.accept(1,new Sample(tick,new Vec3(position,0,0),new Vec3(speed,0,0)),now,false,this);
    }

    @Test void playbackCrossesClockWrapAndEndsOnAuthoritativePosition() {
        long wrap=1L<<21;
        accept(wrap-2,0,2,wrap-2);
        accept(wrap+2,.4,2,wrap);
        assertEquals(.2f,x,1e-5);
        assertEquals(0,seconds);
        history.advance(wrap+1,this);
        assertEquals(.3f,x,1e-5);
        history.advance(wrap+2,this);
        assertEquals(.4f,x,1e-5);
        history.advance(wrap+3,this);
        assertEquals(4,count);
    }

    @Test void rejectStaleAndOutOfOrderReduceTrustOnTurnAndHandoff() {
        accept(3,0,1,20);
        accept(26,0,1,20);
        assertEquals(0,count);
        accept(19,0,1,20);
        accept(18,1,1,20);
        assertEquals(1,count);
        accept(20,0,-1,20);
        assertEquals(.7f,trust);
        history.clear();
        history.accept(1,new Sample(18,Vec3.ZERO,Vec3.ZERO),20,true,this);
        assertEquals(.65f,trust);
    }

    @Test void motionAndGenerationCancelDeferredCorrections() {
        accept(1,0,0,1);
        accept(5,.2,0,3);
        history.invalidate(1);
        history.advance(5,this);
        assertEquals(2,count);
        accept(6,0,0,6);
        accept(9,.2,0,7);
        history.clear();
        history.advance(9,this);
        assertEquals(4,count);
    }
}
