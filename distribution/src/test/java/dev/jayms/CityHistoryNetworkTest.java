package dev.jayms;

import dev.jayms.net.*;
import dev.jayms.net.city.*;
import dev.jayms.ui.MetricTrends;
import static org.lwjgl.glfw.GLFW.*;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CityHistoryNetworkTest {
    @TempDir Path temp;
    void until(BooleanSupplier test)throws Exception {long deadline=System.nanoTime()+10_000_000_000L;while(!test.getAsBoolean()){if(System.nanoTime()>deadline)fail("History network timeout");Thread.sleep(15);}}
    @Test void twoAuthenticatedClientsFixedRangeStaleReplyAndReconnect()throws Exception {
        var ground=new CityTestFixtures.Ground();var clock=new GameConfig(true,true,60,0);
        var simulation=new CitySimulation(clock,ground,ground.terrain,null);simulation.collectHistory();
        for(int i=0;i<60;i++)simulation.advance(1);
        Path save=temp.resolve("world.dat");simulation.save(save.resolveSibling("world.dat.city"));
        var tls=SecureTransport.server(temp.resolve("tls"));var accounts=new AccountStore(temp.resolve("accounts"));
        accounts.register("historya","synthetic-test-a".toCharArray());accounts.register("historyb","synthetic-test-b".toCharArray());
        try(var server=new MultiplayerServer("127.0.0.1",0,save,accounts,tls.context(),Terrain.DEFAULT_SEED,clock)) {
            Thread thread=new Thread(()->{try{server.run();}catch(Exception e){throw new RuntimeException(e);}});thread.start();
            Thread.sleep(700); // The server collects while no clients or dashboards are connected.
            UUID identity;
            try(var a=new MultiplayerClient("127.0.0.1",server.port(),"historya","synthetic-test-a".toCharArray(),false,tls.fingerprint());
                var b=new MultiplayerClient("127.0.0.1",server.port(),"historyb","synthetic-test-b".toCharArray(),false,tls.fingerprint())) {
                var request=new HistoryWire.Request(null,1,List.of("population.total"),0,30,1,1000);
                assertTrue(a.historyQuery(request));assertTrue(b.historyQuery(request));
                until(()->{a.poll();b.poll();return a.historyReply!=null&&b.historyReply!=null;});
                assertEquals(a.historyReply.series(),b.historyReply.series());assertEquals(a.historyReply.city(),b.historyReply.city());identity=a.historyReply.city();
                assertEquals(simulation.history.identity(),identity);
                Thread.sleep(300);
                assertTrue(a.historyQuery(new HistoryWire.Request(identity,2,List.of("finance.treasury","finance.spending"),0,30,1,1000)));
                until(()->{a.poll();return !a.historyError.isEmpty();});assertTrue(a.historyError.contains("Incompatible"));assertTrue(a.connected());
                until(() -> server.metricsSnapshot().sent().get(ServerMetrics.Family.HISTORY_REPLY).messages() == 3);
                var metrics = server.metricsSnapshot();
                assertEquals(3, metrics.received().get(ServerMetrics.Family.HISTORY_QUERY).messages());
                assertEquals(1, metrics.rejected().get(ServerMetrics.Rejection.HISTORY_DENIED));
                Thread.sleep(300);
                assertTrue(a.historyQuery(new HistoryWire.Request(identity,3,List.of("population.total"),0,30,1,1000)));
                Thread.sleep(350);
                assertTrue(a.historyQuery(new HistoryWire.Request(identity,4,List.of("population.total"),0,30,1,1000)));
                until(()->{a.poll();return a.historyReply!=null&&a.historyReply.request()==4;});
                assertEquals(4,a.historyResponseRequest);
                assertEquals(b.historyReply.series(),a.historyReply.series());
                // Change selection while an authenticated Overview query is outstanding.
                // Hold the writer beyond the UI's enqueue-time query interval.
                // The first reply must start the next interval, even after a selection change.
                var held=new CountDownLatch(1);var release=new CountDownLatch(1);
                var outgoingField=MultiplayerClient.class.getDeclaredField("outgoing");outgoingField.setAccessible(true);
                @SuppressWarnings("unchecked") var outgoing=(BlockingQueue<Runnable>)outgoingField.get(b);
                assertTrue(outgoing.offer(()->{held.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}}));
                assertTrue(held.await(5,TimeUnit.SECONDS));
                var ui=new MetricTrends();
                try {
                    ui.update(simulation.frame(),null,b);
                    ui.open=true;ui.key(GLFW_KEY_C,GLFW_PRESS);
                    for(int i=0;i<64;i++)ui.key(GLFW_KEY_BACKSPACE,GLFW_PRESS);
                    "12.5,25".chars().forEach(ui::character);ui.key(GLFW_KEY_ENTER,GLFW_PRESS);ui.open=false;
                    ui.update(simulation.frame(),null,b);
                    Thread.sleep(600); // Deliberate transport latency, not a readiness assumption.
                }finally{release.countDown();}
                until(()->{b.poll();assertTrue(b.connected(),"History client disconnected after delayed send");ui.update(simulation.frame(),null,b);return ui.overviewComparison(0).startsWith("Fixed 12.5-25s completed mean");});
                assertTrue(b.connected());assertTrue(b.historyError.isEmpty());
                assertEquals(12.5,ui.overviewRangeStart());assertEquals(25,ui.overviewRangeEnd());
                assertFalse(ui.live);

            }
            Thread.sleep(700);
            try(var again=new MultiplayerClient("127.0.0.1",server.port(),"historya","synthetic-test-a".toCharArray(),false,tls.fingerprint())) {
                assertTrue(again.historyQuery(new HistoryWire.Request(identity,5,List.of("population.total"),0,30,1,1000)));
                until(()->{again.poll();return again.historyReply!=null;});assertEquals(identity,again.historyReply.city());assertTrue(again.historyReply.latest()>60);
            }
        }
    }
}
