package dev.jayms.net;

import dev.jayms.net.city.*;
import dev.jayms.net.Outbox.Frame;
import dev.jayms.net.ServerMetrics.Family;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/** CITY v1. One shared overview and a spatially selected scene commit at the same revision.
 * No persistence reader ever consumes a partial entity registry. */
public final class CityStream {
    private CityStream() {}

    public static void writeLogin(DataOutput out, UUID identity, CityFrame frame, Protocol.Pose pose)
            throws IOException {
        var initial = new Publication(1,frame).update(null,pose);
        out.writeLong(identity.getMostSignificantBits());
        out.writeLong(identity.getLeastSignificantBits());
        out.write(initial.overview().bytes());
        out.write(initial.local().bytes());
    }

    static final int VERSION = 1, MAX = 3 << 20, RADIUS = 64;
    private static final int ENTITIES = 128 + 64 + 64 + 256;

    private record Motion(float x, float y, float z, float yaw, double phase) {
        void write(DataOutput out) throws IOException {
            out.writeFloat(x);
            out.writeFloat(y);
            out.writeFloat(z);
            out.writeFloat(yaw);
            out.writeDouble(phase);
        }

        void validate() throws IOException {
            // Mounted players supply accumulated angles and phases via Protocol.Pose.
            // Non-regional entities narrow the double wire phase back to a float.
            if (!(Math.abs(x) <= 1e7 && Math.abs(y) <= 1e7 && Math.abs(z) <= 1e7
                    && Float.isFinite(yaw) && Math.abs(phase) <= Float.MAX_VALUE))
                throw new IOException("Invalid city motion");
        }

        static Motion read(DataInput in) throws IOException {
            var motion = new Motion(in.readFloat(), in.readFloat(), in.readFloat(), in.readFloat(), in.readDouble());
            motion.validate();
            return motion;
        }
    }

    // Keep all IDs and non-spatial fields for ownership validation, charts and inspection.
    // Use stable anchors (including a valid cattle pen) in the shared wire image.
    private static CityFrame project(CityFrame f, Map<Integer,Motion> scene, CityFrame.Scene indicators) {
        var people = new ArrayList<CityFrame.Citizen>();
        for (var c : f.citizens()) {
            var m = scene.get(c.id());
            people.add(new CityFrame.Citizen(c.id(), c.name(), c.cohort(), m == null ? 0 : m.x,
                    m == null ? 0 : m.y, m == null ? 0 : m.z, m == null ? 0 : m.yaw,
                    m == null ? 0 : (float)m.phase, c.hunger(), c.money(), c.home(), c.job(), c.horse(),
                    c.activity(), c.age(), c.gender(), c.education(), c.study(), c.spouse(), c.mother(),
                    c.father(), c.school(), c.lastBirthAge()));
        }
        var horses = new ArrayList<CityFrame.Horse>();
        for (var h : f.horses()) {
            var m = scene.get(h.id());
            horses.add(new CityFrame.Horse(h.id(), m == null ? 0 : m.x, m == null ? 0 : m.y,
                    m == null ? 0 : m.z, m == null ? 0 : m.yaw, m == null ? 0 : (float)m.phase, h.rider()));
        }
        var p = f.population();
        var agents = new ArrayList<RegionalPopulation.Agent>();
        for (var a : p.agents()) {
            var m = scene.get(a.id());
            agents.add(new RegionalPopulation.Agent(a.id(), a.group(), a.housed(), a.employed(),
                    a.hunger(), a.savings(), m == null ? 0 : m.x, m == null ? 0 : m.z, m == null ? 0 : m.phase));
        }
        var farm = f.agriculture();
        var cows = new ArrayList<Agriculture.Cow>();
        for (var c : farm.cows()) {
            var b = f.buildings().stream().filter(v -> v.id() == c.building()).findFirst().orElseThrow();
            var m = scene.get(c.id());
            cows.add(new Agriculture.Cow(c.id(), c.building(), c.company(), c.female(),
                    m == null ? b.x()+6 : m.x, m == null ? b.y()+1.01f : m.y, m == null ? b.z() : m.z,
                    m == null ? 0 : m.yaw, m == null ? 0 : (float)m.phase, c.age(), c.fed()));
        }
        return new CityFrame(f.config(), f.elapsed(), f.roads(), f.zones(), f.buildings(), people, horses,
                f.economy(), f.addresses(), new Agriculture.State(farm.enabled(), farm.pending(), farm.families(),
                farm.fields(), cows, farm.farms()), new RegionalPopulation.State(p.elapsed(),p.focus(),p.groups(),agents),
                f.aviation(), f.railway(), f.stressGrid(), f.wear(), indicators);
    }

    private record Cell(int x, int z) {
        static Cell of(float x, float z) {
            return new Cell((int)Math.floor(x/RADIUS), (int)Math.floor(z/RADIUS));
        }
    }

    record Cursor(long revision, byte[] overview, Map<Integer, Motion> local) {}
    record Update(Frame overview, Frame local, Cursor next) {}

    static final class Publication {
        private final Map<Cell, Map<Integer,Motion>> cells = new HashMap<>();
        private final Map<Integer,Motion> all = new HashMap<>();
        private final Map<Integer,Integer> mounts = new HashMap<>();
        private final Map<Long,Frame> shared = new HashMap<>();
        private final long revision;
        private final byte[] overview;

        long revision() { return revision; }

        Publication(long revision, CityFrame frame) throws IOException {
            this.revision = revision;
            for (var c : frame.citizens()) add(c.id(), new Motion(c.x(),c.y(),c.z(),c.yaw(),c.phase()));
            for (var a : frame.population().agents()) add(a.id(), new Motion(a.x(),0,a.z(),0,a.phase()));
            for (var c : frame.agriculture().cows()) add(c.id(), new Motion(c.x(),c.y(),c.z(),c.yaw(),c.phase()));
            for (var h : frame.horses()) {
                add(h.id(), new Motion(h.x(),h.y(),h.z(),h.yaw(),h.phase()));
                if (h.rider() > 0) mounts.put(h.rider(), h.id());
            }
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            project(frame, Map.of(),null).write(out,17);
            out.writeBoolean(frame.exchangeAvailable());
            for (var b : frame.buildings()) if (b.type() == SpecialBuildings.RAIL_STATION)
                out.writeByte(frame.waitingAt(b));
            if (bytes.size() > MAX) throw new IOException("City overview too large");
            overview = bytes.toByteArray();
        }

        private void add(int id, Motion m) throws IOException {
            m.validate();
            if (id <= 0 || all.put(id,m) != null || all.size() > ENTITIES)
                throw new IOException("Invalid city entity registry");
            cells.computeIfAbsent(Cell.of(m.x,m.z), ignored -> new HashMap<>()).put(id,m);
        }

        private Map<Integer,Motion> nearby(Protocol.Pose pose) {
            var result = new HashMap<Integer,Motion>();
            var cell = Cell.of(pose.x(),pose.z());
            for (int x = cell.x-1; x <= cell.x+1; x++)
                for (int z = cell.z-1; z <= cell.z+1; z++)
                    cells.getOrDefault(new Cell(x,z), Map.of()).forEach((id,m) -> {
                        double dx = m.x - pose.x(), dz = m.z - pose.z();
                        if (dx*dx + dz*dz <= RADIUS*RADIUS) result.put(id,m);
                    });
            var mount = mounts.get(pose.id());
            if (mount != null) result.put(mount, all.get(mount));
            return result;
        }

        Update update(Cursor previous, Protocol.Pose pose) throws IOException {
            long base = previous == null ? 0 : previous.revision;
            var header = shared.get(base);
            if (header == null) {
                // XOR over zero-extended canonical images. Unchanged ranges compress to runs of
                // zeroes, including variable-length sections after their lengths stabilize.
                byte[] diff = overview.clone();
                if (previous != null)
                    for (int i=0; i<Math.min(diff.length, previous.overview.length); i++)
                        diff[i] ^= previous.overview[i];
                var bytes = new ByteArrayOutputStream();
                try (var zip = new DeflaterOutputStream(bytes)) { zip.write(diff); }
                header = frame(base == 0 ? Protocol.CITY_BASELINE : Protocol.CITY_OVERVIEW, base, out -> {
                    out.writeInt(diff.length);
                    out.writeInt(bytes.size());
                    bytes.writeTo(out);
                });
                shared.put(base,header);
            }
            var before = previous == null ? Map.<Integer,Motion>of() : previous.local;
            var current = nearby(pose);
            var local = frame(Protocol.CITY_LOCAL, base, out -> {
                for (int id : before.keySet()) if (!current.containsKey(id)) out.writeInt(-id);
                for (var e : current.entrySet()) if (!e.getValue().equals(before.get(e.getKey()))) {
                    out.writeInt(e.getKey());
                    e.getValue().write(out);
                }
                out.writeInt(0);
            });
            return new Update(header,local,new Cursor(revision,overview,current));
        }

        private interface Body { void write(DataOutputStream out) throws IOException; }
        private Frame frame(int type, long base, Body body) throws IOException {
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeByte(type);
            out.writeByte(VERSION);
            out.writeLong(base);
            out.writeLong(revision);
            body.write(out);
            return new Frame(Family.of(type),0,false,bytes.toByteArray());
        }
    }

    // A gateway has many independent authenticated readers of the same overview.
    // Cache only validated immutable registries. Never key by a remote revision,
    // share a scene, skip per-socket decompression or reuse different wire bytes.
    private record Decoded(byte[] image, CityFrame registry, boolean exchange, Map<Integer,Integer> waitingAt) {}
    private static final Deque<Decoded> recent = new ArrayDeque<>();

    private static synchronized Decoded shared(byte[] image) throws IOException {
        for (var d : recent) if (Arrays.equals(d.image,image)) return d;
        var d = decode(image);
        if (recent.size() == 2) recent.removeLast();
        recent.addFirst(d);
        return d;
    }

    private static Decoded decode(byte[] image) throws IOException {
        var data = new DataInputStream(new ByteArrayInputStream(image));
        var registry = CityFrame.read(data,17);
        boolean exchange = data.readBoolean();
        var waitingAt = new HashMap<Integer,Integer>();
        for (var b : registry.buildings()) if (b.type() == SpecialBuildings.RAIL_STATION) {
            int count = data.readUnsignedByte();
            if (count > registry.citizens().size()) throw new IOException("Invalid waiting count");
            waitingAt.put(b.id(),count);
        }
        if (data.available() != 0) throw new IOException("Trailing city registry");
        return new Decoded(image,registry,exchange,Map.copyOf(waitingAt));
    }

    static final class Receiver {
        private final boolean share;
        Receiver() { this(false); }
        Receiver(boolean share) { this.share = share; }
        private Cursor current;
        private byte[] pending;
        private long base, revision;
        private boolean waiting;

        long revision() { return current == null ? 0 : current.revision; }
        boolean waiting() { return waiting; }

        CityFrame read(int type, DataInput in) throws IOException {
            if (in.readUnsignedByte() != VERSION) throw new IOException("Invalid city stream version");
            long from = in.readLong(), to = in.readLong();
            if (from < 0 || to <= from || to <= revision()) throw new IOException("Invalid city revision");
            if (type != Protocol.CITY_LOCAL) {
                if ((type == Protocol.CITY_BASELINE) != (from == 0))
                    throw new IOException("Invalid city baseline");
                int length = in.readInt(), size = in.readInt();
                if (length < 1 || length > MAX || size < 1 || size > MAX + 4096)
                    throw new IOException("Invalid city overview length");
                byte[] compressed = new byte[size];
                in.readFully(compressed);
                if (from != 0 && (waiting || pending != null || from != revision())) {
                    gap();
                    return null;
                }
                var zip = new Inflater();
                try {
                    pending = new byte[length];
                    zip.setInput(compressed);
                    if (zip.inflate(pending) != length || !zip.finished() || zip.getRemaining() != 0)
                        throw new IOException("Incomplete city overview");
                } catch (DataFormatException bad) {
                    throw new IOException("Invalid city overview", bad);
                } finally { zip.end(); }
                if (from != 0)
                    for (int i=0; i<Math.min(length,current.overview.length); i++)
                        pending[i] ^= current.overview[i];
                base = from;
                revision = to;
                return null;
            }
            var local = from == 0 || current == null ? new HashMap<Integer,Motion>() : new HashMap<>(current.local);
            var seen = new HashSet<Integer>();
            boolean matches = pending != null && from == base && to == revision;
            for (int id; (id = in.readInt()) != 0;) {
                if (id == Integer.MIN_VALUE || !seen.add(Math.abs(id)) || seen.size() > ENTITIES*2)
                    throw new IOException("Invalid city entity delta");
                if (id > 0) local.put(id,Motion.read(in));
                else if (local.remove(-id) == null && matches) throw new IOException("Unknown city removal");
            }
            if (!matches) {
                gap();
                return null;
            }
            try {
                var decoded = share ? shared(pending) : decode(pending);
                var registry = decoded.registry;
                boolean exchange = decoded.exchange;
                var waitingAt = decoded.waitingAt;
                var f = project(registry,local,new CityFrame.Scene(local.keySet(),exchange,waitingAt));
                if (local.size() != f.visibleCitizens().size()
                        + f.visibleCows().size() + f.visibleHorses().size())
                    throw new IOException("Invalid city registry");
                current = new Cursor(to,pending,local);
                pending = null;
                waiting = false;
                return f;
            } catch (IllegalArgumentException bad) {
                throw new IOException("Invalid city projection",bad);
            }
        }

        private void gap() {
            pending = null;
            waiting = true;
        }
    }
}
