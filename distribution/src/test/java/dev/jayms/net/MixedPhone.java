package dev.jayms.net;

import dev.jayms.net.mobile.Json;
import java.io.*;
import java.net.*;
import java.util.*;
import static dev.jayms.net.AdmissionStage.check;
import static dev.jayms.net.BaselineHost.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Loopback HTTP/1.1, persistent connection and one request at a time per phone. */
final class MixedPhone implements AutoCloseable {
    Socket socket;
    BufferedInputStream input;
    final int index;
    private String token="";
    Map<String,Object> previous;
    long sequence,bytes;
    int lastBytes;
    volatile int minCells=Integer.MAX_VALUE,minBaseline=Integer.MAX_VALUE;

    MixedPhone(int port,int i)throws IOException{
        index=i;
        open(port);
    }

    void open(int port)throws IOException{
        if(socket!=null)socket.close();
        socket=new Socket();
        socket.bind(new InetSocketAddress("127.0.0."+(120+(index/16)),0));
        socket.connect(new InetSocketAddress(HOST,port));
        socket.setSoTimeout(60_000);
        socket.setTcpNoDelay(true);
        input=new BufferedInputStream(socket.getInputStream());
    }

    String line()throws IOException{
        var buf=new StringBuilder();
        while(buf.length()<1024){
            int b=input.read();
            if(b<0)throw new EOFException();
            if(b=='\n')return buf.toString().strip();
            buf.append((char)b);
        }
        throw new IOException("header limit");
    }

    // Classify only the exact fixed gateway envelopes. Never forward a
    // response body, proxy text or arbitrary error field to the trial log.
    static String reason503(byte[] data){
        return switch(new String(data,UTF_8)){
            case "{\"error\":\"Snapshot busy\"}" -> "SNAPSHOT_BUSY";
            case "{\"error\":\"Snapshot too large\"}" -> "SNAPSHOT_TOO_LARGE";
            case "{\"error\":\"Game service unavailable\"}" -> "SERVICE_UNAVAILABLE";
            case "{\"error\":\"Sign-in busy\"}" -> "SIGN_IN_BUSY";
            case "{\"error\":\"Server full\"}" -> "SERVER_FULL";
            case "{\"error\":\"Game server connection failed. Try again.\"}" -> "CONNECTION_FAILED";
            case "{\"error\":\"Game profile mismatch\"}" -> "PROFILE_MISMATCH";
            default -> "UNKNOWN";
        };
    }

    static final class BusyRead extends IOException {
        final int status;
        BusyRead(int status){super("Snapshot busy "+status);this.status=status;}
    }

    Map<String,Object> post(String path,Map<String,Object> body,int expected)throws IOException{
        var request=new LinkedHashMap<>(body);
        if(!path.equals("move")){
            request.putIfAbsent("terrainCache",true);
            if(previous!=null)request.put("terrainRevision",previous.get("terrainRevision"));
        }
        String payload=Json.write(request);
        String head="POST /mobile/v1/"+path+" HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                +(token.isEmpty()?"":"Authorization: Bearer "+token+"\r\n")
                +"Content-Length: "+payload.getBytes(UTF_8).length+"\r\n\r\n";
        socket.getOutputStream().write((head+payload).getBytes(UTF_8));
        int status=Integer.parseInt(line().split(" ")[1]);
        int size=-1;
        for(String s;!(s=line()).isEmpty();)if(s.toLowerCase(Locale.ROOT).startsWith("content-length:"))
            size=Integer.parseInt(s.substring(15).trim());
        check(size>0 && size<=8_000_000,"response length");
        var data=input.readNBytes(size);
        lastBytes=data.length;bytes+=data.length;
        check(data.length==size,"truncated");
        if(path.equals("state") && expected==200 && (status==503 && reason503(data).equals("SNAPSHOT_BUSY")
                || status==409 && new String(data,UTF_8).equals("{\"error\":\"Terrain unavailable here. Return to your player.\"}")
                || status==429 && new String(data,UTF_8).equals("{\"error\":\"Terrain busy\"}")))throw new BusyRead(status);
        if(status!=expected)throw new AssertionError("phone "+index+" "+path+" status "+status
                +(status==503?" "+reason503(data):""));
        return Json.response(new String(data,UTF_8));
    }

    @SuppressWarnings("unchecked")
    void login(String game,String password,boolean register,int n)throws IOException{
        var result=post("login",Map.of("register",register,"game",game,"username","mixed"+index,"password",password),200);
        token=Json.text(result,"token");
        accept((Map<String,Object>)result.get("state"));
        check(Json.integer(previous,"sessionLimit")==n && Json.integer(previous,"gatewayLimit")==n
                && game.equals(previous.get("game")),"profile");
    }

    void accept(Map<String,Object> view){
        String revision=Json.text(view,"terrainRevision");
        boolean full=view.containsKey("cells");
        if(!full){
            check(previous!=null && revision.equals(previous.get("terrainRevision"))
                    && view.get("bounds").equals(previous.get("bounds"))
                    && Boolean.TRUE.equals(view.get("terrainOmitted")) && !Boolean.TRUE.equals(view.get("resetPose")),"baseline");
            view.put("cells",previous.get("cells"));
        }
        var b=(List<?>)view.get("bounds");
        var cells=(List<?>)view.get("cells");
        check(b.size()==6 && (double)b.get(2)>=-32 && (double)b.get(3)<=95 && !cells.isEmpty()
                && cells.size()<=120000 && ((List<?>)view.get("inventory")).size()==36,"view");
        if(previous!=null){
            check(cells.size()>=1089,"sparse view");
            minCells=Math.min(minCells,cells.size());
            if(full)minBaseline=Math.min(minBaseline,lastBytes);
        }
        previous=view;
    }
    void move(Protocol.Pose p)throws IOException{
        var reply=post("move",Map.of("x",p.x(),"y",p.y(),"z",p.z(),"yaw",sequence*.001,
                "pitch",0,"sequence",++sequence),200);
        check("moved".equals(reply.get("status")),"move");
    }
    void state()throws IOException{accept(post("state",Map.of(),200));}
    int cell(){
        for(var item:(List<?>)previous.get("cells")){
            var row=(List<?>)item;
            if((double)row.get(0)==MixedTrial.base(index) && (double)row.get(1)==HEIGHT && (double)row.get(2)==100)
                return ((Number)row.get(3)).intValue();
        }
        return 0;
    }
    int count(){
        var slot=(List<?>)((List<?>)previous.get("inventory")).get(0);
        int n=((Number)slot.get(1)).intValue();
        check((double)slot.get(0)==(n==0?0:Blocks.STONE),"slot");
        return n;
    }
    void edit(int type)throws IOException{
        accept(post("action",Map.of("kind","edit","blockX",MixedTrial.base(index),"blockY",HEIGHT,
                "blockZ",100,"type",type,"slot",0),200));
        check(Boolean.TRUE.equals(previous.get("editAccepted")) && cell()==type,"mobile confirmation i="+index+" requested="+type+" seen="+cell()+" accepted="+previous.get("editAccepted"));
    }
    void logout(boolean verify)throws IOException{
        post("logout",Map.of(),200);
        if(verify)post("state",Map.of(),401);
        close();
    }
    public void close()throws IOException{socket.close();}
}
