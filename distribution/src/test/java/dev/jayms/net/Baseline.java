package dev.jayms.net;

import static dev.jayms.net.BaselineHost.*;
import static java.lang.System.nanoTime;
import dev.jayms.net.mobile.Json;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;

/** Opt-in short capacity probe. No remote targets, real accounts or live profiles. */
public final class Baseline {
    static final int SECONDS = 10, HZ = 20;
    final List<MultiplayerClient> clients = new ArrayList<>();
    final List<HeadlessBuilder> peers = new ArrayList<>();
    final Map<String,Object> result = new TreeMap<>();
    final List<Long> joins = new ArrayList<>(), lag = new ArrayList<>(), moves = new ArrayList<>(),
            receipts = new ArrayList<>();
    final String scenario;
    final int n;
    int dispatched, edits;
    final long[][] sent;
    final int[] seen;
    record Request(HeadlessBuilder peer, Protocol.Edit cell, long start) {}
    final List<Request> pending = new ArrayList<>();

    Baseline(String scenario, int n) {
        boolean valid = switch (scenario) {
            case "spread", "market" -> Set.of(1, 8, 16, 32).contains(n);
            case "old", "render" -> n == 8;
            case "gateway" -> n == 1;
            default -> false;
        };
        if (!valid) throw new IllegalArgumentException("Unsupported trial");
        this.scenario = scenario;
        this.n = n;
        sent = new long[n][SECONDS * HZ];
        seen = new int[n];
    }

    static void stats(Map<String,Object> result, String name, List<Long> values) {
        values.sort(null);
        result.put(name + "N", values.size());
        if (!values.isEmpty()) for (int p : List.of(50, 95, 99))
            result.put(name + p, values.get((p * values.size() - 1) / 100) / 1e6);
    }

    void keepAlive() throws IOException {
        for (var peer : peers) {
            peer.poll();
            var p = peer.pose();
            peer.execute(new HeadlessBuilder.Move(p.x(), p.y(), p.z(), p.yaw()));
        }
    }

    void admit(int count, String[] ready) throws Exception {
        while (peers.size() < count) {
            keepAlive();
            long start = nanoTime();
            peers.add(new HeadlessBuilder("bench" + peers.size(), (name, register) -> {
                var c = new MultiplayerClient(HOST, Integer.parseInt(ready[1]), name,
                        ("synthetic-only-" + name).toCharArray(), register, ready[2]);
                clients.add(c);
                return c;
            }, true));
            joins.add(nanoTime() - start);
        }
    }

    static Protocol.Edit cell(int i, int second) {
        return new Protocol.Edit(x(i) + second % 6, HEIGHT, z(i) + second / 6, Blocks.AIR);
    }

    HeadlessBuilder.Move position(int i, int tick) {
        int offset = scenario.equals("spread") ? (i / 16) * 2048 : 0;
        var target = cell(i, tick / HZ);
        float side = i % 2 == 0 ? 1 : -1;
        float dx = i % 4 < 2 ? (tick % HZ < 4 ? 3 : .35f) : 4;
        return new HeadlessBuilder.Move(offset + target.x() + .5f + dx * side,
                HEIGHT + .01f, target.z() + .5f + i % 4 * .25f, tick);
    }

    void send(int tick, long due) throws IOException {
        for (int i = 0; i < n; i++) {
            var peer = peers.get(i);
            long now = nanoTime();
            lag.add(now - due);
            sent[i][tick] = now;
            peer.execute(position(i, tick));
            dispatched++;
            if (scenario.equals("market") && i % 4 == 0 && tick % HZ == 0) {
                var target = cell(i, tick / HZ);
                pending.add(new Request(peer, target, nanoTime()));
                peer.execute(new HeadlessBuilder.Edit(target, 0));
                edits++;
            }
        }
    }

    BaselineRender render;

    void poll() throws IOException {
        for (int i = 0; i < n; i++) {
            var peer = peers.get(i);
            peer.poll();
            if (n == 1) continue;
            // Read the other member's view. The client ignores its own MOVE echoes.
            // Yaw is a sequence number, so a superseded update never gets a latency.
            var pose = clients.get(i ^ 1).players.get(peer.pose().id());
            if (pose == null) continue;
            int tick = (int) pose.yaw();
            if (tick >= seen[i] && tick < sent[i].length && sent[i][tick] != 0) {
                seen[i] = tick + 1;
                moves.add(nanoTime() - sent[i][tick]);
            }
        }
        if (render != null) render.render(this, true);
        pending.removeIf(r -> {
            if (r.peer.pending(r.cell)) return false;
            if (r.peer.type(r.cell.x(), r.cell.y(), r.cell.z()) != Blocks.AIR)
                throw new AssertionError("Unconfirmed break");
            receipts.add(nanoTime() - r.start);
            return true;
        });
    }

    void runDesktop() throws Exception {
        long start = nanoTime();
        for (int tick = 0; tick < HZ * SECONDS; tick++) {
            long due = start + tick * 1_000_000_000L / HZ;
            while (nanoTime() < due) {
                poll();
                Thread.sleep(1);
            }
            send(tick, due);
        }
        while (nanoTime() - start < SECONDS * 1_000_000_000L) {
            poll();
            Thread.sleep(1);
        }
        result.put("scheduled", n * HZ * SECONDS);
        result.put("dispatched", dispatched);
        result.put("edits", edits);
        int items = peers.stream().flatMap(p -> p.observe().inventory().stream())
                .mapToInt(HeadlessBuilder.Slot::count).sum();
        result.put("pickedUp", items);
        if (items != edits || !pending.isEmpty()) throw new IOException("Incomplete pickup or edit");
        stats(result, "lag", lag);
        stats(result, "pose", moves);
        stats(result, "edit", receipts);
    }

    void warmUp() throws Exception {
        for (int t = 0; t < 40; t++) {
            for (int i = 0; i < n; i++) {
                peers.get(i).poll();
                var p = position(i, t);
                peers.get(i).execute(new HeadlessBuilder.Move(p.x(), p.y(), p.z(), -1));
            }
            if (render != null && t >= 5) render.render(this, false);
            Thread.sleep(50);
        }
    }

    void trial(Path lock, int repeat) throws Exception {
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx512m", "-cp", System.getProperty("java.class.path"), BaselineHost.class.getName(), scenario)
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var output = process.inputReader(); var input = new PrintWriter(process.getOutputStream(), true);
                var channel = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            String[] ready = output.readLine().split(" ");
            if (!ready[0].equals("READY")) throw new IOException("Host unavailable");
            // Respect 20 attempts per five minutes. Keep polling the first wave.
            if (n == 32) {
                admit(16, ready);
                long start = nanoTime();
                while (nanoTime() - start < 301_000_000_000L) {
                    keepAlive();
                    Thread.sleep(2000);
                }
            }
            FileLock acquired;
            while ((acquired = channel.tryLock()) == null) {
                keepAlive();
                Thread.sleep(1000);
            }
            try (var exclusive = acquired) {
                boolean mobile = scenario.equals("gateway");
                if (!mobile) admit(n, ready);
                render = scenario.equals("render") ? new BaselineRender(this) : null;
                try (var view = render;
                        var gateway = mobile ? new BaselineGateway(this, Integer.parseInt(ready[3])) : null) {
                    if (!mobile) warmUp();
                    input.println("START");
                    if (!"GO".equals(output.readLine())) throw new IOException("Host failed");
                    long start = nanoTime(), cpu = OS.getProcessCpuTime();
                    if (mobile) gateway.run(this); else runDesktop();
                    result.put("generatorCores", (OS.getProcessCpuTime() - cpu) / (double)(nanoTime() - start));
                    input.println("STOP");
                    result.putAll(Json.object(output.readLine()));
                    stats(result, "join", joins);
                    result.put("fixture", scenario);
                    result.put("n", n);
                    result.put("repeat", repeat);
                    if (render != null) render.report(this);
                }
                System.out.println(Json.write(result));
            }
        } finally {
            clients.forEach(MultiplayerClient::close);
            if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
        }
    }

    public static void main(String[] args) throws Exception {
        new Baseline(args[0], Integer.parseInt(args[1])).trial(Path.of(args[2]), Integer.parseInt(args[3]));
    }
}
