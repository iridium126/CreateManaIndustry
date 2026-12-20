package com.iridium126.createmanaindustry.content.allaystorm;

import com.iridium126.createmanaindustry.infrastructure.config.ServerConfig;
import java.util.*;
import java.util.function.IntPredicate;

/** Server admission only. Positions, flight and arrival are GPU-owned. */
public final class StormOuterLoop {
    public record Flight(int member,int cycle,double x,double y,double z) {}
    private final ArrayDeque<Integer> queue=new ArrayDeque<>();
    private final BitSet queued=new BitSet();
    private final LinkedHashMap<Integer,Flight> flights=new LinkedHashMap<>();
    private double rate,credit;
    private int limit,serial;
    public void configure(int generated,int maximum,int alive,double growth) {
        rate=generated>=maximum?Math.clamp(growth,0,ServerConfig.MAX_STORM_GROWTH_PER_SECOND):0;
        limit=(int)Math.min(Math.max(0,alive),Math.ceil(rate*5));
    }
    public boolean offer(int member,StormMemberRegistry reserved) {
        if(rate<=0||queue.size()>=limit||reserved.get(member)||queued.get(member)||flights.containsKey(member))return false;
        queue.addLast(member);queued.set(member);reserved.claim(StormMemberRegistry.OUTER, member);return true;
    }
    public List<Flight> tick(IntPredicate living,StormMemberRegistry reserved,double x,double y,double z,float radius) {
        if(queue.isEmpty()){credit=0;return List.of();}
        credit=Math.min(Math.max(1,rate),credit+rate/20.);
        var out=new ArrayList<Flight>();
        while(credit>=1&&!queue.isEmpty()){
            int member=queue.removeFirst();queued.clear(member);
            if(!living.test(member)){reserved.release(StormMemberRegistry.OUTER, member);continue;}
            credit-=1;
            if(serial==Integer.MAX_VALUE){reserved.release(StormMemberRegistry.OUTER, member);continue;}
            int cycle=++serial;
            float angle=member*2.399963f,r=120+radius;
            var flight=new Flight(member,cycle,x+(float)Math.cos(angle)*r,y,z+(float)Math.sin(angle)*r);
            flights.put(member,flight);out.add(flight);
        }
        if(queue.isEmpty())credit=0;
        return out;
    }
    public Flight arrived(int member,int cycle,StormMemberRegistry reserved) {
        var flight=flights.get(member);
        if(flight==null||flight.cycle()!=cycle)return null;
        flights.remove(member);reserved.release(StormMemberRegistry.OUTER, member);return flight;
    }
    public Flight dead(int member,StormMemberRegistry reserved) {
        if(queued.get(member)){queued.clear(member);queue.remove(member);reserved.release(StormMemberRegistry.OUTER, member);}
        var old=flights.remove(member);if(old!=null)reserved.release(StormMemberRegistry.OUTER, member);return old;
    }
    public Collection<Flight> flights(){return Collections.unmodifiableCollection(flights.values());}
    public int waiting(){return queue.size();}
    public void clear(){queue.clear();queued.clear();flights.clear();rate=credit=0;limit=0;}
}
