package dev.jayms.net;

import dev.jayms.net.TrialStats.Histogram;
import java.util.*;
import static dev.jayms.net.AdmissionStage.check;

/** Central observer, completion time on the generator clock. */
final class PlazaSight {
    final PlazaMetrics counts=new PlazaMetrics();
    final Histogram[] ages=tiers(),desktop=tiers(),gateway=tiers();
    static Histogram[] tiers(){return new Histogram[]{Plaza.longHistogram(),Plaza.longHistogram()};}
    final int[] updates=new int[2],last=new int[256];
    int unmatched,stale;

    void accept(Plaza trial,int tier,String name,float x,long end){
        int i=Integer.parseInt(name.substring(5));
        double seq=(x-Plaza.pose(i,0,0).x())*Plaza.SCALE;
        int lo=(int)Math.floor(seq),hi=(int)Math.ceil(seq);
        if(trial.phones[i]!=null && lo>0){
            if(lo%2==0)lo--;
            if(hi%2==0)hi++;
        }
        if(lo<0 || hi>Plaza.TOTAL){unmatched++;return;}
        long a=trial.times[i].get(lo),b=trial.times[i].get(hi);
        if(a==0 || b==0 || b>end){unmatched++;return;}
        long age=end-a-(long)((b-a)*(seq-lo)/Math.max(1,hi-lo));
        ages[tier].add(age);
        (trial.phones[i]==null?desktop:gateway)[tier].add(age);
        if(age>500_000_000L)stale++;
        if(lo>last[i])updates[tier]++;
        last[i]=lo;
    }
    void count(Plaza trial,int full,int simple,int overflow){
        counts.add("full",full);counts.add("simple",simple);
        counts.add("hiddenNear",overflow);
        counts.add("absent",trial.n-1-full-simple);
        counts.add("shortfall",Math.min(64,trial.n-1)-full-simple);
    }
    void phone(Plaza trial,MixedPhone phone,long end){
        int[] n=new int[2];
        for(Object value:(List<?>)phone.previous.get("players")){
            var row=(Map<?,?>)value;
            int tier=Boolean.TRUE.equals(row.get("simple"))?1:0;
            n[tier]++;
            accept(trial,tier,(String)row.get("name"),((Number)row.get("x")).floatValue(),end);
        }
        count(trial,n[0],n[1],((Number)phone.previous.get("hiddenNear")).intValue());
    }
    void desktop(Plaza trial,CrowdView view,long end){
        count(trial,view.full().size(),view.simple().size(),view.hiddenNear());
        for(int tier=0;tier<2;tier++)
            for(var p:tier==0?view.full():view.simple())
                accept(trial,tier,trial.desktop[Plaza.OBSERVER].remotePlayers.get(p.id()).name,p.x(),end);
    }
    Map<String,Object> report(){
        var result=counts.end();
        for(int i=0;i<2;i++){
            String key=i==0?"full":"simple";
            result.put(key+"AgeMs",ages[i].report());
            result.put(key+"DesktopSourceMs",desktop[i].report());
            result.put(key+"GatewaySourceMs",gateway[i].report());
            result.put(key+"Changes",updates[i]);
        }
        result.put("unmatched",unmatched);result.put("over500ms",stale);
        return result;
    }
}
