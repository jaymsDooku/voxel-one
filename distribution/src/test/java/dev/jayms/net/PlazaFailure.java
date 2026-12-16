package dev.jayms.net;

import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.ExecutionException;

/** Failure evidence uses fixed labels and aggregate counters. Never emit
 * exception text, account names, remote payloads or session identifiers. */
final class PlazaFailure {
    static String client(String status) {
        return switch(status) {
            case "Disconnected: Incoming queue full" -> "INCOMING_QUEUE";
            case "Disconnected: outgoing queue full" -> "OUTGOING_QUEUE";
            case "Disconnected: Invalid live player roster" -> "ROSTER";
            case "Disconnected: City repair queue full" -> "CITY_REPAIR_QUEUE";
            case "Disconnected: Invalid chunk delivery", "Disconnected: Invalid chunk address",
                    "Disconnected: Interrupted baseline", "Disconnected: Too many chunks",
                    "Disconnected: Invalid baseline page", "Disconnected: Wrong chunk",
                    "Disconnected: Invalid baseline revision", "Disconnected: Redundant baseline" -> "CHUNK";
            case "Disconnected: server closed" -> "EOF";
            case "Disconnected: Connection reset" -> "RESET";
            case "Disconnected: Broken pipe" -> "BROKEN_PIPE";
            case "Disconnected: Socket closed" -> "SOCKET_CLOSED";
            default -> "OTHER";
        };
    }

    static String reason(Throwable failure) {
        if(failure instanceof ExecutionException && failure.getCause()!=null)return reason(failure.getCause());
        if(failure instanceof MixedPhone.BusyRead)return "HTTP_REFUSAL";
        if(failure instanceof SocketTimeoutException)return "TIMEOUT";
        if(failure instanceof EOFException)return "EOF";
        if(failure instanceof IOException)return "IO";
        String message=Objects.toString(failure.getMessage(),"");
        if(message.startsWith("lost "))return "DESKTOP_LOST";
        if(message.startsWith("phone "))return "HTTP";
        return switch(message){
            case "send","heartbeat" -> "DESKTOP_SEND";
            case "unresolved receipts" -> "UNRESOLVED";
            case "Relay overflow" -> "RELAY_OVERFLOW";
            case "Relay write stalled" -> "RELAY_STALLED";
            case "relay" -> "RELAY";
            case "blocker still visible" -> "HIDDEN_FIXTURE";
            default -> failure instanceof AssertionError?"ASSERTION":"OTHER";
        };
    }

    static Map<String,Object> describe(Plaza trial,Throwable failure){
        var result=new TreeMap<String,Object>();
        result.put("stage",trial.stage);
        result.put("reason",reason(failure));
        result.put("observerTicks",trial.observerTicks);
        result.put("driverTicks",trial.driverTicks);
        if(trial.start!=0)result.put("elapsedMs",(System.nanoTime()-trial.start)/1e6);
        var disconnected=new TreeMap<String,Integer>();
        for(var c:trial.desktop)if(c!=null && !c.connected())
            disconnected.merge(client(c.status()),1,Integer::sum);
        result.put("disconnected",disconnected);
        var relay=trial.relay;
        result.put("relay",Map.of("reason",relay.failure==null?"NONE":reason(relay.failure),
                "readErrors",relay.readErrors,"writeErrors",relay.writeErrors,
                "forwarded",relay.forwarded,"maxLagMs",relay.maxLag/1e6));
        try{result.put("server",trial.server.command("backlog"));}
        catch(Exception ignored){result.put("server","UNAVAILABLE");}
        return result;
    }
}
