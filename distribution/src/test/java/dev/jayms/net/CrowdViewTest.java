package dev.jayms.net;

import dev.jayms.net.model.ModelLibrary;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CrowdViewTest {
    final Protocol.Pose eye=new Protocol.Pose(0,0,0,0,0,0);

    @Test void compareEveryRank(){
        var random=new Random(236);
        var roster=new ArrayList<Protocol.Pose>();
        for(int i=1;i<=255;i++)roster.add(new Protocol.Pose(i,random.nextInt(31)-15,
                random.nextInt(31)-15,random.nextInt(31)-15,0,0));
        Collections.shuffle(roster,random);
        var view=CrowdView.select(eye,roster,true);
        for(var p:roster){
            long rank=roster.stream().filter(q->length(q)<length(p)
                    || length(q)==length(p) && q.id()<p.id()).count();
            assertEquals(rank<24,view.full().contains(p));
            assertEquals(rank>=24 && rank<64,view.simple().contains(p));
        }
        assertEquals(roster,CrowdView.select(eye,roster,false).full());
    }
    static double length(Protocol.Pose p){return Math.sqrt(p.x()*p.x()+p.y()*p.y()+p.z()*p.z());}

    @Test void reusedRankingMatchesFullOrderAcrossMotionAndChurn(){
        var ranking=new DetailBudget.Ranking();
        var actors=new LinkedHashMap<Integer,Protocol.Pose>();
        var random=new Random(236);
        int id=5000;
        for(int tick=0;tick<1400;tick++){
            if(tick%350==0)actors.clear();
            if(tick%5==4 && actors.size()>0)actors.remove(actors.keySet().iterator().next());
            for(int j=0;j<3 && actors.size()<255;j++){
                id+=17;
                actors.put(id,new Protocol.Pose(id,16,0,0,0,0));
            }
            if(tick%4==0)actors.replaceAll((key,old)->new Protocol.Pose(key,
                    random.nextInt(81)-40,random.nextInt(17)-8,random.nextInt(81)-40,0,0));
            var observer=tick%6==0?new Protocol.Pose(0,-20,8,3,0,0):eye;
            var reference=DetailBudget.rank(observer,actors.keySet(),actors::get);
            ranking.update(observer,actors.keySet(),actors::get);
            assertEquals(reference.size(),ranking.size());
            assertEquals(Collections.frequency(reference.values(),false),ranking.near());
            int pos=0;
            for(Integer selected:reference.keySet())assertEquals(selected,ranking.id(pos++));
            for(Integer key:actors.keySet())assertEquals(reference.containsKey(key),ranking.contains(key));
        }
    }

    @Test void reliableAdmissionMatchesFullRankAtTiesAndOverflow(){
        var roster=new HashMap<Integer,Protocol.Pose>();
        var work=new CrowdWork();
        var random=new Random(236);
        for(int count=1;count<=255;count++){
            int x=count%4==0?16:random.nextInt(48);
            roster.put(count,new Protocol.Pose(count,x,0,0,0,0));
            var selected=DetailBudget.rank(eye,roster.keySet(),roster::get);
            for(var actor:roster.values()){
                assertEquals(selected.containsKey(actor.id()),
                        DetailBudget.includes(eye,actor,roster.keySet(),roster::get,work));
            }
        }
        assertTrue(work.probed>0);
        var gone=roster.remove(1);
        assertFalse(DetailBudget.includes(eye,gone,roster.keySet(),roster::get,work));
    }

    @Test void overflowStillInteracts(){
        var roster=new HashMap<Integer,Protocol.Pose>();
        var index=new SpatialIndex(roster::get);
        for(int i=65;i>0;i--){
            var p=new Protocol.Pose(i,i==65?5:1,0,0,0,0);
            roster.put(i,p);index.track(p);
        }
        var view=CrowdView.select(eye,roster.values(),true);
        assertEquals(1,view.hiddenNear());
        assertEquals(64,view.simple().get(39).id());
        assertEquals(65,DetailBudget.rank(eye,roster.keySet(),roster::get).size());
        var edit=new Protocol.Edit(5,0,0,Blocks.STONE);
        var models=new ModelLibrary();
        assertTrue(index.occupied(edit,models));
        var d=new ItemDrop(1,Blocks.STONE,1,5,0,0);
        index.track(d);
        var winner=index.new Pickups().transfer(d,id->new Inventory());
        assertEquals(65,winner.player());
        assertEquals(65,index.work.take().pickups());
        assertEquals(0,index.work.take().pickups());
        index.leave(65);roster.remove(65);
        assertFalse(index.occupied(edit,models));
        roster.put(65,new Protocol.Pose(65,0,0,0,0,0));
        assertEquals(65,CrowdView.select(eye,roster.values(),true).full().get(0).id());
    }
}
