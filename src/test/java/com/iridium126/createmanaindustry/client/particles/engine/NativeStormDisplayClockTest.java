package com.iridium126.createmanaindustry.client.particles.engine;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class NativeStormDisplayClockTest {
    private static double position(NativeStormDisplayClock clock,int latest,NativeStormDisplayClock.Weights w){
        int older=latest-Math.floorMod(clock.slot()-w.older(),NativeStormDisplayClock.SLOTS);
        int newer=latest-Math.floorMod(clock.slot()-w.newer(),NativeStormDisplayClock.SLOTS);
        return older+(newer-older)*(double)w.fraction();
    }

    @Test void sustainedLagPlaysEveryFrameAndRecoversWithoutReanchoring(){
        for(int fps:new int[]{30,60,80,144,240}){
            var clock=new NativeStormDisplayClock();
            int accepted=99;
            double last=0,step=20.0/fps;
            for(int frame=0;frame<fps*10;frame++){
                double logical=100+step*frame;
                int available=(int)logical-(logical>=120&&logical<180?3:0);
                while(accepted<available){
                    accepted++;
                    var edge=clock.transition(accepted,accepted,accepted>100);
                    assertFalse(edge.newAnchor());
                    clock.commit(accepted,accepted,accepted>100,edge);
                }
                var w=clock.sample(logical,1+1_000_000_000L*frame/fps,false);
                double shown=position(clock,accepted,w);
                assertEquals(0,w.anchor());
                if(logical>105){
                    assertTrue(shown>=last-1e-5&&shown-last<=step*1.1+1e-5,"bounded advance at "+logical);
                    if(logical>140&&logical<180){
                        assertEquals(step,shown-last,1e-5);
                        assertFalse(clock.held());
                    }
                }
                last=shown;
            }
            assertEquals(2,clock.delay());
            assertEquals(300-step-2,last,1e-5);
        }
    }

    @Test void producerBeyondDelayBudgetDoesNotAccelerateIntoEveryReceipt(){
        for(int fps:new int[]{30,60,80,144,240}){
            var clock=new NativeStormDisplayClock();
            double last=0,step=20.0/fps;
            int accepted=0;
            for(int frame=0;frame<fps*3;frame++){
                double logical=105+frame*step;
                int tick=(int)logical-5;
                if(tick!=accepted){
                    clock.commit(tick,tick,accepted!=0,clock.transition(tick,tick,accepted!=0));
                    accepted=tick;
                }
                var w=clock.sample(logical,1+1_000_000_000L*frame/fps,false);
                double shown=position(clock,accepted,w);
                if(frame>fps)assertEquals(step,shown-last,1e-5);
                last=shown;
            }
            assertEquals(4,clock.delay());
        }
    }

    @Test void burstFollowedByMissedOutputBrakesBeforeTheLastSample(){
        var clock=new NativeStormDisplayClock();
        clock.commit(1334,1334,false,clock.transition(1334,1334,false));
        clock.sample(1336.24,1,false);
        for(int tick=1335;tick<=1336;tick++)
            clock.commit(tick,tick,true,clock.transition(tick,tick,true));
        clock.sample(1337.30,53_000_001,false);
        clock.sample(1337.76,76_000_001,false);
        var shown=clock.sample(1338.72,124_000_001,false);
        assertFalse(clock.held());
        assertTrue(position(clock,1336,shown)<1336);
        assertTrue(clock.transition(1338,1338,true).continuous());
    }

    @Test void missingOutputUsesSealedEndpointsEvenAcrossRingWrap(){
        var clock=new NativeStormDisplayClock();
        for(int tick=1;tick<=5;tick++)clock.commit(tick,tick,tick>1,clock.transition(tick,tick,tick>1));
        var edge=clock.transition(7,7,true);
        assertTrue(edge.continuous());
        assertFalse(edge.newAnchor());
        clock.commit(7,7,true,edge);
        assertEquals(new NativeStormDisplayClock.Weights(4,0,.5f,0),clock.sample(8,1,false));
    }

    @Test void actualSampleTimestampsDefineTheInterpolationIntervals(){
        var clock=new NativeStormDisplayClock();
        clock.commit(1,100,false,clock.transition(1,100,false));
        clock.commit(2,102,true,clock.transition(2,102,true));
        clock.commit(3,103,true,clock.transition(3,103,true));
        assertEquals(new NativeStormDisplayClock.Weights(0,1,.5f,0),clock.sample(103,1,false));
        assertEquals(new NativeStormDisplayClock.Weights(1,2,.5f,0),clock.sample(104.5,2,false));
    }
    @Test void frameRateAndVariableCompletionPhaseDoNotLoseIntermediateSamples(){
        for(int fps:new int[]{30,60,144,240}){
            var clock=new NativeStormDisplayClock();int accepted=99;
            for(int frame=0;frame<fps*8;frame++){
                double world=100+20.0*frame/fps;
                while(accepted+1+.15+.55*(1+Math.sin((accepted+1)*.37))*.5<=world){
                    accepted++;
                    clock.commit(accepted,accepted,accepted>100,clock.transition(accepted,accepted,accepted>100));
                }
                if(accepted<100)continue;
                var w=clock.sample(world,1+1_000_000_000L*frame/fps,false);
                if(world<104)continue;
                assertFalse(clock.held(),"healthy delayed producer at "+fps+" FPS");
                double position=position(clock,accepted,w);
                assertEquals(world-2,position,2e-5,"all completion samples retained at "+fps+" FPS");
            }
        }
    }
    @Test void consecutiveSamplesAndRepeatedPublicationsPlayAtTwoTicksOfDelay(){
        var clock=new NativeStormDisplayClock();
        for(int tick=10;tick<=12;tick++)
            clock.commit(tick,tick,tick>10,clock.transition(tick,tick,tick>10));
        assertEquals(new NativeStormDisplayClock.Weights(0,1,.5f,0),clock.sample(12.5,1,false));
        assertEquals(new NativeStormDisplayClock.Weights(0,1,.75f,0),clock.sample(12.75,12_500_001,false));
        clock.commit(13,13,true,clock.transition(13,13,true));
        assertEquals(new NativeStormDisplayClock.Weights(1,2,0,0),clock.sample(13,25_000_001,false));
    }

    @Test void gapAnchorsTheLastDrawAndPauseKeepsTheRecoveryWeight(){
        var clock=new NativeStormDisplayClock();
        clock.commit(10,10,false,clock.transition(10,10,false));
        var shown=clock.sample(13,1,false);
        assertEquals(new NativeStormDisplayClock.Weights(0,0,1,0),shown);
        var gap=clock.transition(14,14,true);
        assertTrue(gap.newAnchor());assertEquals(shown,gap.source());
        clock.commit(14,14,true,gap);
        assertEquals(1,clock.sample(14,50_000_001,false).anchor());
        assertEquals(.5f,clock.sample(15,100_000_001,false).anchor());
        var frozen=clock.sample(16,150_000_001,true);
        assertEquals(frozen,clock.sample(20,500_000_001,true));
        assertEquals(.5f,clock.sample(16,550_000_001,false).anchor());
        assertEquals(0,clock.sample(17,600_000_001,false).anchor());
    }

    @Test void backwardLogicalDiscontinuityUsesTheLastDrawAsRecoveryAnchor(){
        var clock=new NativeStormDisplayClock();
        clock.commit(10,100,false,clock.transition(10,100,false));
        var shown=clock.sample(101.25,1,false);
        assertEquals(shown,clock.sample(98.5,12_500_001,false));
        var correction=clock.transition(11,99,true);
        assertTrue(correction.newAnchor());assertEquals(shown,correction.source());
        clock.commit(11,99,true,correction);
        assertEquals(1,clock.sample(99,25_000_001,false).anchor());
        clock.commit(12,100,false,clock.transition(12,100,false));
        assertEquals(0,clock.sample(100,50_000_001,false).anchor());
    }

    @Test void playbackIsIndependentOfDisplayRate(){
        for(int fps:new int[]{30,60,144,240}){
            var clock=new NativeStormDisplayClock();
            int sequence=100;
            clock.commit(sequence,sequence,false,clock.transition(sequence,sequence,false));
            for(int frame=0;frame<3*fps;frame++){
                double world=100+20.0*frame/fps;
                while(sequence<(int)world){
                    sequence++;
                    clock.commit(sequence,sequence,true,clock.transition(sequence,sequence,true));
                }
                var weights=clock.sample(world,1+1_000_000_000L*frame/fps,false);
                if(world<102)continue;
                double rendered=position(clock,sequence,weights);
                assertEquals(world-2,rendered,2e-5,"render rate "+fps);
            }
        }
    }
}
