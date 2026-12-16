package dev.jayms.net;

import java.util.*;

final class PlazaMetrics {
    private final Map<String,List<Long>> samples=new TreeMap<>();
    private boolean active;

    synchronized void begin(){samples.clear();active=true;}

    synchronized void add(WorldOwner.Window window,CrowdWork.Sample sample){
        if(!active)return;
        add("busyNs",window.busy());
        add("lateNs",window.late());
        add("skips",window.skipped());
        add("planNs",sample.planNanos());
        add("samePlayers",sample.samePlayers());
        add("probed",sample.probed());
        add("probeNs",sample.probeNanos());
        add("queueAgeNs",window.age());
        add("ranked",sample.ranked());
        add("rankNs",sample.rankNanos());
        add("refreshNs",sample.refreshNanos());
        add("collisions",sample.collisions());
        add("pickups",sample.pickups());
        add("pickupNs",sample.pickupNanos());
        add("editCollisionNs",sample.collisionNanos());
    }

    void add(String key,long n){samples.computeIfAbsent(key,k->new ArrayList<>()).add(n);}

    static Map<String,Long> stats(List<Long> values){
        Collections.sort(values);
        int count=values.size();
        return Map.of("n",(long)count,"min",values.get(0),"max",values.get(count-1),
                "p50",values.get((count-1)/2),"p99",values.get((99*count-1)/100),
                "p95",values.get((95*count-1)/100),"sum",values.stream().mapToLong(Long::longValue).sum());
    }

    synchronized Map<String,Object> end(){
        active=false;
        var result=new TreeMap<String,Object>();
        samples.forEach((k,v)->result.put(k,stats(v)));
        return result;
    }
}
