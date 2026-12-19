package com.iridium126.createmanaindustry.client.particles.engine;

/** Logical 20 Hz playback. A slot is reused only after four more sealed samples. */
public final class NativeStormDisplayClock {
    public static final int SLOTS=5;
    private static final double MIN_DELAY=2, MAX_DELAY=SLOTS-1;
    /** Physical ring slots, interpolation fraction and optional recovery weight. */
    public record Weights(int older,int newer,float fraction,float anchor) {}
    public record Transition(boolean continuous,boolean newAnchor,Weights source) {}
    public record View(int texture,int stamp,int slot,Weights weights) {}

    private final long[] ticks=new long[SLOTS];
    private int head=SLOTS-1,count;
    private long sequence,lastNanos;
    private double cursor,lastLogical=Double.NaN,delay=MIN_DELAY,quietTicks;
    private double recovery=1;
    private boolean held,paused,anchorPending;
    private Weights drawn=new Weights(0,0,1,0);

    public Transition transition(long nextSequence,long nextTick,boolean sameIdentity){
        long span=nextTick-latestTick();
        // A missing display slot does not interrupt simulation. Bridge short gaps by timestamp.
        boolean continuous=sameIdentity&&nextSequence>sequence&&span>0&&span<=3;
        return new Transition(continuous,sameIdentity&&!continuous&&!anchorPending,drawn);
    }

    public void commit(long nextSequence,long nextTick,boolean sameIdentity,Transition transition){
        if(!transition.continuous()){
            count=0;
            lastLogical=Double.NaN;
            delay=MIN_DELAY;
            quietTicks=0;
            recovery=sameIdentity?0:1;
            anchorPending=sameIdentity;
        }
        head=(head+1)%SLOTS;
        ticks[head]=nextTick;
        count=Math.min(count+1,SLOTS);
        sequence=nextSequence;
        held=false;
        if(!sameIdentity)drawn=new Weights(head,head,1,0);
    }

    public Weights sample(double logical,long nanos,boolean paused){
        double elapsed=lastNanos==0||paused||this.paused?0:Math.clamp((nanos-lastNanos)/50_000_000.0,0,2);
        lastNanos=nanos;
        this.paused=paused;
        boolean first=Double.isNaN(lastLogical);
        if(!first)logical=paused?lastLogical:Math.max(logical,lastLogical);
        double step=first?0:logical-lastLogical;
        lastLogical=logical;
        double age=logical-latestTick();
        // Grow in half-tick increments near starvation. Require a quiet second per reduction.
        if(!paused){
            if(age>delay-.125){
                delay=Math.min(MAX_DELAY,Math.ceil((age+.125)*2)*.5);
                quietTicks=0;
            }else if(age>delay-.625)quietTicks=0;
            else if(delay>MIN_DELAY&&(quietTicks+=step)>=20){
                delay-=.5;
                quietTicks=0;
            }
        }
        double target=logical-delay;
        if(first)cursor=target;
        else {
            // Slew the delay without rewinding or jumping to a late receipt.
            // A sudden late frame may consume even the normal 20% slowdown.
            // Allow one stronger brake near the edge, but still report true exhaustion.
            double minimum=latestTick()-cursor<step?.65:.8;
            // When even a fresh receipt is late, accelerating drains the same
            // sample every tick. Stay at source speed until there is headroom.
            double maximum=age>=MAX_DELAY-1?1:1.1;
            cursor+=Math.clamp(target-cursor,minimum*step,maximum*step);
        }
        held=cursor>latestTick()+.001;
        cursor=Math.min(cursor,latestTick());
        if(anchorPending)anchorPending=false;
        else recovery=Math.min(1,recovery+elapsed*.5);

        int newer=head;
        for(int i=1;i<count;i++){
            int older=(newer+SLOTS-1)%SLOTS;
            if(cursor>=ticks[older]){
                float fraction=(float)((cursor-ticks[older])/(ticks[newer]-ticks[older]));
                return drawn=new Weights(older,newer,fraction,(float)(1-recovery));
            }
            newer=older;
        }
        return drawn=new Weights(newer,newer,1,(float)(1-recovery));
    }
    int slot(){return head;}
    int nextSlot(){return (head+1)%SLOTS;}
    long latestTick(){return ticks[head];}
    boolean held(){return held;}
    double delay(){return delay;}
}
