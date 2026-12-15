package dev.jayms.net;

import dev.jayms.net.city.CityCommand;
import dev.jayms.net.city.CityFrame;

import java.io.IOException;
import java.util.*;
import java.util.stream.IntStream;

/** Single-threaded test peer. A connection factory owns credentials and TLS settings. */
public final class HeadlessBuilder implements AutoCloseable {
    @FunctionalInterface
    public interface ConnectionFactory {
        MultiplayerClient open(String account, boolean register) throws IOException;
    }

    public sealed interface Action permits Move, Edit, Pickup, City, Control {}
    public record Move(float x, float y, float z, float yaw) implements Action {}
    public record Edit(Protocol.Edit change, int slot) implements Action {}
    /** Pickup is automatic on the server, so a pickup attempt is a movement. */
    public record Pickup(Move approach) implements Action {}
    public record City(CityCommand command) implements Action {}
    public enum Control implements Action { POLL, DISCONNECT, RECONNECT }
    public record Step(int tick, Action action) {}
    public record Slot(int type, int count) {}
    public record Observation(int session, List<Slot> inventory, Map<Integer, ItemDrop> drops,
                              Map<Integer, Protocol.Pose> players, CityFrame city, String notice) {}

    /** Logical ticks are barriers chosen by the runner, independent of socket or server timing. */
    public static List<Step> race(long masterSeed, int index, Protocol.Edit target) {
        var random = new SplittableRandom(masterSeed + 0x9e3779b97f4a7c15L * index);
        float x = target.x() + .5f, y = target.y() + 1.01f, z = target.z() + .5f;
        float side = (index & 1) == 0 ? 1 : -1;
        var start = new Move(x + side * (3 + random.nextFloat()), y,
                z + random.nextFloat() - .5f, random.nextFloat() * 360);
        var approach = new Move(x + side * random.nextFloat() * .4f, y, z, random.nextFloat() * 360);
        return List.of(new Step(0, start), new Step(1, Control.POLL),
                new Step(2, new Edit(target, 0)), new Step(3, Control.POLL),
                new Step(4, new Pickup(approach)), new Step(5, Control.POLL),
                new Step(6 + index * 2, Control.DISCONNECT),
                new Step(7 + index * 2, Control.RECONNECT));
    }

    private final String account;
    private final ConnectionFactory factory;
    private MultiplayerClient client;
    private WorldVoxels world;
    private Protocol.Pose pose;

    public HeadlessBuilder(String account, ConnectionFactory factory, boolean register) throws IOException {
        this.account = account;
        this.factory = factory;
        connect(register);
    }

    private void connect(boolean register) throws IOException {
        if (client != null) throw new IllegalStateException("Disconnect before reconnecting");
        client = factory.open(account, register);
        try {
            pose = client.spawn;
            world = new WorldVoxels(new Terrain(client.seed, client.generatorVersion));
            client.initialEdits.forEach(world::apply);
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    public Protocol.Pose pose() { return pose; }
    public int type(int x, int y, int z) { return world.type(x, y, z); }
    public boolean pending(Protocol.Edit edit) { return client.pending(edit); }

    public Observation observe() {
        Inventory bag = client.inventory;
        var slots = IntStream.range(0, Inventory.SIZE)
                .mapToObj(i -> new Slot(bag.type(i), bag.count(i))).toList();
        return new Observation(client.id, slots, Map.copyOf(client.drops),
                Map.copyOf(client.players), client.city, client.notice());
    }

    public List<Protocol.Edit> poll() throws IOException {
        var edits = client.poll();
        edits.forEach(world::apply);
        if (!client.connected()) throw new IOException(client.status());
        return edits;
    }

    /** Dispatch one logical tick without waiting for server acknowledgements. */
    public void executeTick(List<Step> schedule, int tick) throws IOException {
        for (var step : schedule) if (step.tick() == tick) execute(step.action());
    }

    public void execute(Action action) throws IOException {
        if (action == Control.DISCONNECT) close();
        else if (action == Control.RECONNECT) connect(false);
        else if (action == Control.POLL) poll();
        else if (action instanceof Move m) {
            pose = new Protocol.Pose(client.id, m.x(), m.y(), m.z(), m.yaw(), 0);
            client.move(pose);
            if (!client.connected()) throw new IOException(client.status());
        } else if (action instanceof Pickup p) execute(p.approach());
        else if (action instanceof Edit e) {
            if (!client.edit(e.change(), pose, e.slot())) throw new IOException("Edit not queued");
        } else if (action instanceof City c) {
            if (!client.cityCommand(c.command())) throw new IOException("City command not queued");
        } else throw new IllegalArgumentException("Unknown action");
    }

    @Override
    public void close() {
        if (client != null) client.close();
        client = null;
    }
}
