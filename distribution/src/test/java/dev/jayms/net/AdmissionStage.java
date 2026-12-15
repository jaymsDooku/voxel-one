package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.mobile.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** Opt-in loopback trial. No external targets, stored accounts or deployment settings. */
public final class AdmissionStage {
    static final String HOST = "127.0.0.1";
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final String SECRET = UUID.randomUUID().toString();
    final List<MultiplayerClient> clients = new ArrayList<>();
    final long start = System.nanoTime();
    String pin;
    URI endpoint;

    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    void log(String message) {
        System.out.printf("%d ms  %s%n", (System.nanoTime() - start) / 1_000_000, message);
    }

    static void background(Runnable task) {
        var t = new Thread(task);
        t.setDaemon(true);
        t.start();
    }

    // Four independent loopback sources, one per wave. Forward encrypted bytes unchanged.
    static ServerSocket wave(int index, int port) throws IOException {
        var listener = new ServerSocket(0, 8, InetAddress.getByName(HOST));
        var source = InetAddress.getByName("127.0.0." + (index + 2));
        background(() -> {
            try {
                while (!listener.isClosed()) {
                    var downstream = listener.accept();
                    var upstream = new Socket(HOST, port, source, 0);
                    downstream.setTcpNoDelay(true);
                    upstream.setTcpNoDelay(true);
                    background(() -> copy(upstream, downstream));
                    background(() -> copy(downstream, upstream));
                }
            } catch (IOException e) {
                if (!listener.isClosed()) throw new UncheckedIOException(e);
            }
        });
        return listener;
    }

    static void copy(Socket from, Socket to) {
        try (from; to) {
            from.getInputStream().transferTo(to.getOutputStream());
        } catch (IOException closed) {
            // Both directions close together. Clients verify every handshake and live session.
        }
    }

    MultiplayerClient join(int port, String name, boolean register) throws IOException {
        var c = new MultiplayerClient(HOST, port, name, SECRET.toCharArray(), register, pin);
        check(c.serverProtocol == 31 && c.sessionLimit == 64, "negotiation");
        return c;
    }

    void reject(int port, String name, String expected) throws IOException {
        try (var unexpected = join(port, name, false)) {
            throw new AssertionError("unexpected admission");
        } catch (MultiplayerClient.AuthenticationException e) {
            check(expected.equals(e.getMessage()), "wrong refusal");
            log(expected);
        }
    }

    void poll(boolean move) {
        for (var c : clients) {
            c.poll();
            check(c.connected(), "lost session");
            if (move) c.move(c.spawn);
        }
    }

    HttpResponse<String> post(String route, String token, Map<String,Object> body) throws Exception {
        var request = HttpRequest.newBuilder(endpoint.resolve(route)).timeout(Duration.ofSeconds(15))
                .header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)));
        if (token != null) request.header("Authorization", "Bearer " + token);
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> login(String name) throws Exception {
        return post("login", null, Map.of("game","sandbox","username",name,"password",SECRET));
    }

    static void await(MultiplayerServer server, int n) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (true) {
            var s = server.metricsSnapshot();
            if (s.activeSessions() == n && s.reservedSessions() == n) return;
            check(System.nanoTime() < deadline, "active/reserved sessions");
            Thread.sleep(25);
        }
    }

    void converge(MultiplayerServer server) throws Exception {
        await(server, 64);
        for (int i = 0; i < 100; i++) {
            poll(false);
            if (clients.stream().allMatch(c -> c.players.size() == 63 && c.names.size() == 63
                    && c.remotePlayers.size() == 63 && !c.players.containsKey(c.id))) return;
            Thread.sleep(50);
        }
        throw new AssertionError("rosters did not converge");
    }

    void trial(MultiplayerServer server, AccountStore accounts) throws Exception {
        long nextMove = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            try (var relay = wave(i, server.port())) {
                while (clients.size() < Math.min(63, (i + 1) * 16)) {
                    long now = System.nanoTime();
                    poll(now >= nextMove);
                    if (now >= nextMove) nextMove = now + 2_000_000_000L;
                    clients.add(join(relay.getLocalPort(), "stage" + clients.size(), true));
                }
            }
            await(server, clients.size());
            log("Desktop sessions " + clients.size());
        }
        reject(server.port(), "STAGE0", "This account is already playing.");
        for (String name : List.of("mobileA", "mobileB"))
            check(accounts.register(name, SECRET.toCharArray()), "create temporary account");

        var barrier = new CyclicBarrier(2);
        var results = new ArrayList<FutureTask<HttpResponse<String>>>();
        for (String name : List.of("mobileA", "mobileB")) {
            var task = new FutureTask<>(() -> { barrier.await(); return login(name); });
            results.add(task);
            background(task);
        }
        var a = results.get(0).get();
        var b = results.get(1).get();
        var success = a.statusCode() == 200 ? a : b;
        var full = a.statusCode() == 200 ? b : a;
        String replacement = a.statusCode() == 200 ? "mobileB" : "mobileA";
        check(success.statusCode() == 200 && full.statusCode() == 503
                && full.body().equals("{\"error\":\"Server full\"}"), "last slot race");
        log("Concurrent gateway contenders for slot 64 returned 200 and 503 Server full");
        var match = Pattern.compile("\"token\":\"([A-Za-z0-9_-]+)\"").matcher(success.body());
        check(match.find(), "token");
        String token = match.group(1);
        converge(server);
        var response = post("state", token, Map.of());
        String state = response.body();
        check(response.statusCode() == 200 && state.contains("\"sessionLimit\":64")
                && state.contains("\"serverProtocol\":31") && state.contains("\"gatewayLimit\":64"), "state");
        var players = Pattern.compile("\"players\":(\\[[^\\]]*\\])").matcher(state);
        check(players.find() && ((List<?>)Json.object("{\"p\":" + players.group(1) + "}").get("p")).size() == 63,
                "gateway roster");
        log("64 active, 63 remotes each including gateway state");
        reject(server.port(), replacement, "Server full or stopping.");
        reject(server.port(), "STAGE0", "Server full or stopping.");
        check(post("logout", token, Map.of()).statusCode() == 200, "logout");
        await(server, 63);
        clients.add(join(server.port(), replacement, false));
        converge(server);
        log("Logout and replacement succeeded, 64 active with 63 remotes each");
        clients.forEach(MultiplayerClient::close);
        await(server, 0);
        log("0 active, 0 reserved");
    }

    void run(Path root) throws Exception {
        var identity = SecureTransport.server(root);
        pin = identity.fingerprint();
        var accounts = new AccountStore(null);
        try (var server = new MultiplayerServer(HOST, 0, null, accounts, identity.context(),
                Terrain.DEFAULT_SEED, GameConfig.sandbox(), ProductionCatalog.cityGame(),
                Terrain.CURRENT_VERSION, SessionProfile.STAGING)) {
            background(() -> {
                try { server.run(); } catch (IOException e) { throw new UncheckedIOException(e); }
            });
            var target = new MobileGateway.Target(HOST, server.port(), pin);
            try (var gateway = new MobileGateway(0, target, target, SessionProfile.STAGING)) {
                gateway.start();
                endpoint = URI.create("http://" + HOST + ":" + gateway.port() + "/mobile/v1/");
                trial(server, accounts);
            } finally {
                clients.forEach(MultiplayerClient::close);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var root = Files.createTempDirectory("admission-stage");
        try {
            new AdmissionStage().run(root);
        } finally {
            try (var files = Files.walk(root)) {
                for (var path : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
