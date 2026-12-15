package dev.jayms.net;

import dev.jayms.net.mobile.Json;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;

import static java.lang.System.nanoTime;

/** One production HTTP session through the real loopback gateway to the pinned server. */
final class BaselineGateway implements AutoCloseable {
    final HttpClient http = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();
    final String base;
    String token;
    long responseBytes;

    String post(String route, Map<String,Object> body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + route)).timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException(route + " status " + response.statusCode());
        responseBytes += response.body().length;
        return new String(response.body(), java.nio.charset.StandardCharsets.UTF_8);
    }

    BaselineGateway(Baseline b, int port) throws Exception {
        this(b, port, "benchphone", "synthetic-only-phone");
    }

    BaselineGateway(Baseline b, int port, String username, String password) throws Exception {
        base = "http://127.0.0.1:" + port + "/mobile/v1/";
        long start = nanoTime();
        var login = post("login", Map.of("game","sandbox", "username",username,
                "password",password, "register",true));
        b.joins.add(nanoTime() - start);
        var key = Pattern.compile("\"token\":\"([A-Za-z0-9_-]+)\"").matcher(login);
        if (!key.find()) throw new IOException("Missing session");
        token = key.group(1);
        post("state", Map.of());
        responseBytes = 0;
    }

    void run(Baseline b) throws Exception {
        run(b, 0);
    }

    void run(Baseline b, int player) throws Exception {
        List<Long> states = new ArrayList<>();
        long start = nanoTime();
        int scheduled = Baseline.SECONDS * 4;
        for (int tick = 0; tick < scheduled; tick++) {
            long due = start + tick * 250_000_000L;
            while (nanoTime() < due) Thread.sleep(1);
            var cell = Baseline.cell(player, tick / 4);
            long move = nanoTime();
            b.lag.add(move - due);
            post("move", Map.of("sequence",tick, "x",cell.x()+.5, "y",cell.y()+.01,
                    "z",cell.z()+.5, "yaw",tick*.01, "pitch",0));
            b.moves.add(nanoTime() - move);
            if (tick % 4 == 0) {
                long edit = nanoTime();
                var body = post("action", Map.of("kind","edit", "blockX",cell.x(),
                        "blockY",cell.y(), "blockZ",cell.z(), "type",0, "slot",0));
                if (body.contains("Placement rejected") || !body.contains("\"cells\""))
                    throw new IOException("Unconfirmed action");
                b.receipts.add(nanoTime() - edit);
            }
            if (tick % 4 == 2) {
                long state = nanoTime();
                if (!post("state", Map.of()).contains("\"cells\"")) throw new IOException("Missing state");
                states.add(nanoTime() - state);
            }
        }
        while (nanoTime() - start < Baseline.SECONDS * 1_000_000_000L) Thread.sleep(1);
        b.result.put("scheduled", scheduled);
        b.result.put("dispatched", b.moves.size());
        b.result.put("edits", b.receipts.size());
        b.result.put("httpResponseBytes", responseBytes);
        Baseline.stats(b.result, "lag", b.lag);
        Baseline.stats(b.result, "httpMove", b.moves);
        Baseline.stats(b.result, "edit", b.receipts);
        Baseline.stats(b.result, "state", states);
    }

    public void close() throws Exception {
        if (!post("logout", Map.of()).contains("signed_out")) throw new IOException("Logout failed");
    }
}
