package dev.jayms.net;

import static dev.jayms.net.AdmissionStage.check;

/** One synthetic editor, one edit per original second. Catch up in order,
 * never issue another edit until the prior receipt and transfer converge. */
final class MixedReceipt {
    static final long DEADLINE=3_000_000_000L;
    final long first;
    final int total;
    int completed, reads;
    long sent, accepted, lastRead;
    boolean diagnosed;

    MixedReceipt(long first,int total){
        this.first=first;
        this.total=total;
    }

    long due(){return first+completed*1_000_000_000L;}
    boolean done(){return completed==total;}
    boolean pending(){return sent!=0;}
    boolean ready(long now){return !done() && !pending() && now>=due();}
    int type(){return completed%2==0?Blocks.AIR:Blocks.STONE;}

    void dispatch(long now){
        check(ready(now),"edit dispatch order");
        sent=now;
    }

    boolean observe(long now,int cell,int stones,boolean empty){
        check(pending() && accepted!=0,"missing edit response");
        check(stones==0 || stones==1,"duplicate inventory");
        check(now-due()<=DEADLINE,"edit convergence timeout");
        if(cell!=type() || !empty || stones!=(type()==Blocks.AIR?1:0))return false;
        completed++;
        reads=0;
        sent=accepted=lastRead=0;
        diagnosed=false;
        return true;
    }
}
