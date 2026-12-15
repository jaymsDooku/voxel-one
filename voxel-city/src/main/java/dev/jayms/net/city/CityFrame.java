package dev.jayms.net.city;

import dev.jayms.net.city.parcel.ParcelGenerator.Parcel;
import dev.jayms.net.city.parcel.ParcelPortfolio;
import dev.jayms.net.city.parcel.ZoneParceling;

import java.io.*;
import java.util.*;

/** Immutable, bounded snapshot shared by persistence, network and the city HUD. */
public record CityFrame(
        GameConfig config,
        double elapsed,
        List<Road> roads,
        List<Zone> zones,
        List<Building> buildings,
        List<Citizen> citizens,
        List<Horse> horses,
        CityEconomy.State economy,
        CityAddresses.State addresses,
        Agriculture.State agriculture,
        RegionalPopulation.State population, Aviation.State aviation, Railway.State railway, StressGrid stressGrid,
        RoadWear.State wear, Scene scene) {
    /** Spatial dashboard indicators must use the entire city, even outside the local scene. */
    public record Scene(Set<Integer> ids, boolean exchangeAvailable, Map<Integer,Integer> waiting) {
        public Scene {
            ids = Set.copyOf(ids);
            waiting = Map.copyOf(waiting);
        }
    }

    public int waitingAt(Building station) {
        if (scene != null) return scene.waiting.getOrDefault(station.id(),0);
        return (int) citizens.stream().filter(c -> c.activity().equals("Waiting at rail station")
                && Math.hypot(c.x()-station.x()-2.5f,c.z()-station.z()-2.5f)<5).count();
    }

    public boolean exchangeAvailable() {
        if (scene != null) return scene.exchangeAvailable;
        if (economy.budget() <= 0 || config.time(elapsed).period() != CityTime.Period.WORKDAY)
            return false;
        for (var b : buildings) if (b.type() == SpecialBuildings.EXCHANGE) {
            int staff = 0, graduates = 0;
            for (var c : citizens) {
                if (c.job() != b.id() || !(c.activity().equals("Exchange analyst (graduate)")
                        || c.activity().equals("Exchange office support"))) continue;
                if (c.x() > b.x() && c.x() < b.x()+6 && c.z() > b.z() && c.z() < b.z()+7) {
                    staff++;
                    if (economy.capital().graduates().contains(c.id())) graduates++;
                }
            }
            if (graduates >= 2 && graduates * 2 > staff) return true;
        }
        return false;
    }

    // Null means a complete simulation frame. Scoped clients keep the registry for
    // dashboard accounting but only entities with a local pose belong in the scene.
    public CityFrame(
        GameConfig config,
        double elapsed,
        List<Road> roads,
        List<Zone> zones,
        List<Building> buildings,
        List<Citizen> citizens,
        List<Horse> horses,
        CityEconomy.State economy,
        CityAddresses.State addresses,
        Agriculture.State agriculture,
        RegionalPopulation.State population, Aviation.State aviation, Railway.State railway, StressGrid stressGrid,
        RoadWear.State wear) {
        this(config,elapsed,roads,zones,buildings,citizens,horses,economy,addresses,agriculture,
                population,aviation,railway,stressGrid,wear,null);
    }

    /** For an existing registry entry, a scoped view may have no position to inspect. */
    public boolean hasLocalPose(int id) {
        return scene == null || scene.ids.contains(id);
    }

    public List<Horse> visibleHorses() {
        return scene == null ? horses : horses.stream().filter(h -> scene.ids.contains(h.id())).toList();
    }

    public List<Agriculture.Cow> visibleCows() {
        return scene == null ? agriculture.cows()
                : agriculture.cows().stream().filter(c -> scene.ids.contains(c.id())).toList();
    }

    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones, List<Building> buildings,
            List<Citizen> citizens, List<Horse> horses, CityEconomy.State economy, CityAddresses.State addresses,
            Agriculture.State agriculture, RegionalPopulation.State population, Aviation.State aviation,
            Railway.State railway, StressGrid stressGrid) {
        this(config,elapsed,roads,zones,buildings,citizens,horses,economy,addresses,agriculture,population,
                aviation,railway,stressGrid,RoadWear.State.EMPTY);
    }
    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones, List<Building> buildings, List<Citizen> citizens, List<Horse> horses, CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture, RegionalPopulation.State population, Aviation.State aviation, Railway.State railway) {
        this(config,elapsed,roads,zones,buildings,citizens,horses,economy,addresses,agriculture,population,aviation,railway,null);
    }
    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones, List<Building> buildings, List<Citizen> citizens, List<Horse> horses, CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture, RegionalPopulation.State population, Aviation.State aviation) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, economy, addresses, agriculture, population, aviation, Railway.State.empty());
    }
    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones, List<Building> buildings, List<Citizen> citizens, List<Horse> horses, CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture, Railway.State railway) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, economy, addresses, agriculture, RegionalPopulation.State.empty(), Aviation.State.empty(), railway);
    }
    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones,
            List<Building> buildings, List<Citizen> citizens, List<Horse> horses,
            CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, economy, addresses,
                agriculture, RegionalPopulation.State.empty(), Aviation.State.empty());
    }

    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones,
            List<Building> buildings, List<Citizen> citizens, List<Horse> horses,
            CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture,
            RegionalPopulation.State population) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, economy, addresses,
                agriculture, population, Aviation.State.empty());
    }
    public CityFrame(GameConfig config, double elapsed, List<Road> roads, List<Zone> zones,
            List<Building> buildings, List<Citizen> citizens, List<Horse> horses,
            CityEconomy.State economy, CityAddresses.State addresses, Agriculture.State agriculture,
            Aviation.State aviation) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, economy, addresses,
                agriculture, RegionalPopulation.State.empty(), aviation);
    }

    public CityFrame(
            GameConfig config,
            double elapsed,
            List<Road> roads,
            List<Zone> zones,
            List<Building> buildings,
            List<Citizen> citizens,
            List<Horse> horses,
            CityEconomy.State economy,
            CityAddresses.State addresses) {
        this(
                config,
                elapsed,
                roads,
                zones,
                buildings,
                citizens,
                horses,
                economy,
                addresses,
                Agriculture.State.empty());
    }

    public CityFrame(
            GameConfig config,
            double elapsed,
            List<Road> roads,
            List<Zone> zones,
            List<Building> buildings,
            List<Citizen> citizens,
            List<Horse> horses,
            CityEconomy.State economy) {
        this(
                config,
                elapsed,
                roads,
                zones,
                buildings,
                citizens,
                horses,
                economy,
                CityAddresses.migrate(roads, buildings));
    }

    public CityFrame(
            GameConfig config,
            double elapsed,
            List<Road> roads,
            List<Zone> zones,
            List<Building> buildings,
            List<Citizen> citizens,
            List<Horse> horses) {
        this(config, elapsed, roads, zones, buildings, citizens, horses, CityEconomy.State.empty());
    }

    public record Road(int x, int z, int y, int type) {
        public Road(int x, int z, int y) { this(x, z, y, 0); }
        public Road { RoadTypes.validate(type); }
    }

    public record Zone(int id, int type, Polygon polygon, int algorithm,
                       List<Parcel> parcels) {
        public Zone(int id, int type, Polygon polygon) { this(id,type,polygon,2,List.of()); }
        public Zone {
            if (algorithm < 0 || algorithm >= ParcelPortfolio.Algorithm.values().length)
                throw new IllegalArgumentException("Invalid parcel algorithm");
            parcels=List.copyOf(parcels);
            ZoneParceling.validate(polygon,parcels);
        }
    }

    public record Building(
            int id, int zone, int type, int x, int y, int z, int capacity, int stock) {}

    public record Citizen(
            int id,
            String name,
            int cohort,
            float x,
            float y,
            float z,
            float yaw,
            float phase,
            float hunger,
            float money,
            int home,
            int job,
            int horse,
            String activity, double age, CitizenLife.Gender gender, CitizenLife.Education education,
            double study, int spouse, int mother, int father, int school, double lastBirthAge) {
        public Citizen(int id, String name, int cohort, float x, float y, float z, float yaw,
                float phase, float hunger, float money, int home, int job, int horse, String activity) {
            this(id, name, cohort, x, y, z, yaw, phase, hunger, money, home, job, horse, activity,
                    24 + (id - 1) % 8, id % 2 != 0 ? CitizenLife.Gender.FEMALE : CitizenLife.Gender.MALE,
                    cohort == 0 ? CitizenLife.Education.NONE : cohort == 1 ? CitizenLife.Education.TECHNICAL : CitizenLife.Education.UNIVERSITY,
                    0, 0, 0, 0, 0, -10);
        }
    }

    public record Horse(int id, float x, float y, float z, float yaw, float phase, int rider) {}

    public CityFrame {
        if (stressGrid != null) {
            if (!config.city() || !roads.isEmpty()) throw new IllegalArgumentException("Invalid stress grid layout");
            for (var b : buildings) validateGridSite(stressGrid,b.zone(),b.type(),b.x(),b.y(),b.z());
            for (var p : economy.plots()) validateGridSite(stressGrid,p.zone(),p.type(),p.x(),p.y(),p.z());
        }
        roads = List.copyOf(roads);
        zones = stressGrid == null ? List.copyOf(zones) : stressGrid.zones();
        buildings = List.copyOf(buildings);
        citizens = List.copyOf(citizens);
        horses = List.copyOf(horses);
        if(addresses.roadFootprints().isEmpty() && !roads.isEmpty() && !addresses.streets().isEmpty())
            addresses=new CityAddresses.State(addresses.streets(),addresses.addresses(),RoadOwnership.infer(roads,addresses));
    }

    private static void validateGridSite(StressGrid grid,int zone,int type,int x,int y,int z) {
        if (zone<1 || zone>StressGrid.COUNT || type<0 || type>3 || y!=grid.grade()+1)
            throw new IllegalArgumentException("Invalid developed grid site");
        var polygon=grid.zone(zone-1).polygon();
        if (grid.zone(zone-1).type()!=type) throw new IllegalArgumentException("Grid site zoning mismatch");
        int width=StructureBlueprint.width(type), depth=StructureBlueprint.depth(type);
        for(int dx=0;dx<width;dx++) for(int dz=-1;dz<=depth;dz++)
            if (!polygon.contains(x+dx+.5f,z+dz+.5f)) throw new IllegalArgumentException("Grid site outside its plot");
    }

    /** Local residents and the bounded, individually simulated nearby district pool. */
    public List<Citizen> visibleCitizens() {
        if (population.agents().isEmpty() && scene == null) return citizens;
        var result=new ArrayList<>(citizens);
        result.addAll(RegionalPopulation.citizens(population));
        if (scene != null) result.removeIf(c -> !scene.ids.contains(c.id()));
        return List.copyOf(result);
    }

    public static CityFrame empty(GameConfig config) {
        return new CityFrame(config, 0, List.of(), List.of(), List.of(), List.of(), List.of());
    }

    public void write(DataOutput out) throws IOException {
        // Untagged snapshots begin with the city boolean. Full snapshots with
        // subgrade data carry a distinct tag. Network writers explicitly use v17.
        if (wear.equals(RoadWear.State.EMPTY)) write(out, 17);
        else {
            out.writeByte(18);
            write(out, 18);
        }
    }

    public void write(DataOutput out, int version) throws IOException {
        if (version < 14 && (!railway.tracks().isEmpty() || !railway.trains().isEmpty() || buildings.stream().anyMatch(b -> b.type() == SpecialBuildings.RAIL_STATION || b.type() == SpecialBuildings.RAIL_DEPOT)))
            throw new IOException("Railways require city snapshot version 14");
        if (version < 11 && !population.groups().isEmpty())
            throw new IOException("Regional population requires city format 11");
        if (version < 12 && (!aviation.flights().isEmpty() || buildings.stream().anyMatch(b -> b.type() == SpecialBuildings.AIRPORT)))
            throw new IOException("Airports need snapshot version 12");
        if (stressGrid != null && version < 15) throw new IOException("Stress grids require snapshot version 15");
        if (version < 16 && stressGrid == null && zones.stream().anyMatch(z -> !z.parcels().isEmpty()))
            throw new IOException("Parcels require city snapshot version 16");
        config.write(out, version);
        out.writeDouble(elapsed);
        out.writeInt(roads.size());
        for (var r : roads) {
            out.writeInt(r.x);
            out.writeInt(r.z);
            out.writeInt(r.y);
            if (version >= 10) out.writeByte(r.type);
        }
        out.writeInt(stressGrid == null ? zones.size() : 0);
        for (var z : stressGrid == null ? zones : List.<Zone>of()) {
            out.writeInt(z.id);
            out.writeByte(z.type);
            z.polygon.write(out);
            if (version >= 16) {
                out.writeByte(z.algorithm());out.writeInt(z.parcels().size());
                for (var p : z.parcels()) {
                    out.writeInt(p.id());out.writeInt(p.cells().size());
                    for (var cell : p.cells()) { out.writeInt(cell.x());out.writeInt(cell.z()); }
                }
            }
        }
        out.writeInt(buildings.size());
        for (var b : buildings) {
            out.writeInt(b.id);
            out.writeInt(b.zone);
            out.writeByte(b.type);
            out.writeInt(b.x);
            out.writeInt(b.y);
            out.writeInt(b.z);
            out.writeInt(b.capacity);
            out.writeInt(b.stock);
        }
        out.writeInt(citizens.size());
        for (var c : citizens) {
            out.writeInt(c.id);
            out.writeUTF(c.name);
            out.writeByte(c.cohort);
            out.writeFloat(c.x);
            out.writeFloat(c.y);
            out.writeFloat(c.z);
            out.writeFloat(c.yaw);
            out.writeFloat(c.phase);
            out.writeFloat(c.hunger);
            out.writeFloat(c.money);
            out.writeInt(c.home);
            out.writeInt(c.job);
            out.writeInt(c.horse);
            out.writeUTF(c.activity);
            if (version >= 9) {
                out.writeDouble(c.age); out.writeByte(c.gender.ordinal());
                out.writeByte(c.education.ordinal()); out.writeDouble(c.study);
                out.writeInt(c.spouse); out.writeInt(c.mother); out.writeInt(c.father);
                out.writeInt(c.school); out.writeDouble(c.lastBirthAge);
            }
        }
        out.writeInt(horses.size());
        for (var h : horses) {
            out.writeInt(h.id);
            out.writeFloat(h.x);
            out.writeFloat(h.y);
            out.writeFloat(h.z);
            out.writeFloat(h.yaw);
            out.writeFloat(h.phase);
            out.writeInt(h.rider);
        }
        if (version >= 2) economy.write(out, version);
        if (version >= 5) CityAddresses.write(out, addresses);
        if (version >= 6) Agriculture.write(out, agriculture);
        if (version >= 11) RegionalPopulation.write(out, population);
        if (version >= 12) Aviation.write(out, aviation);
        if (version >= 13) RoadOwnership.write(out, RoadOwnership.forFrame(this));
        if (version >= 14) railway.write(out);
        if (version >= 15) { out.writeBoolean(stressGrid != null); if (stressGrid != null) stressGrid.write(out); }
        if (version >= 18) wear.write(out);
    }

    private static int count(DataInput in, int max) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > max) throw new IOException("Invalid city snapshot count");
        return n;
    }

    private static float number(DataInput in) throws IOException {
        float v = in.readFloat();
        if (!Float.isFinite(v) || Math.abs(v) > 1e7) throw new IOException("Invalid city number");
        return v;
    }

    public static CityFrame read(DataInput in) throws IOException {
        int tag = in.readUnsignedByte();
        if (tag == 18) return read(in, 18);
        if (tag > 1) throw new IOException("Invalid city snapshot tag");
        return read(in, 17, GameConfig.read(in, 17, tag == 1));
    }

    public static CityFrame read(DataInput in, boolean legacy) throws IOException {
        return legacy ? read(in, 1) : read(in);
    }

    public static CityFrame read(DataInput in, int version) throws IOException {
        return read(in, version, GameConfig.read(in, version));
    }

    private static CityFrame read(DataInput in, int version, GameConfig config) throws IOException {
        double elapsed = in.readDouble();
        if (!Double.isFinite(elapsed) || elapsed < 0) throw new IOException("Invalid clock");
        var roads = new ArrayList<Road>();
        for (int i = 0, n = count(in, 8192); i < n; i++) {
            int x = in.readInt(), z = in.readInt(), y = in.readInt();
            if (Math.abs((long) x - 8) > 256 || Math.abs((long) z - 24) > 256 || y < -31 || y > 89)
                throw new IOException("Invalid road");
            int type = version >= 10 ? in.readUnsignedByte() : 0;
            if (type > 3) throw new IOException("Invalid road type");
            roads.add(new Road(x, z, y, type));
        }
        var zones = new ArrayList<Zone>();
        for (int i = 0, n = count(in, 128); i < n; i++) {
            int id = in.readInt(), type = in.readUnsignedByte();
            if (id < 1 || type > 3) throw new IOException("Invalid zone");
            var polygon=Polygon.read(in);
            int algorithm=version>=16?in.readUnsignedByte():2;
            var parcels=new ArrayList<Parcel>();
            int total=0;
            if(version>=16)for(int j=0,m=count(in,4096);j<m;j++) {
                int parcelId=in.readInt(), size=count(in,4096);total+=size;
                if(total>4096)throw new IOException("Too many parcel cells");
                var cells=new LinkedHashSet<Polygon.Cell>();
                for(int k=0;k<size;k++)if(!cells.add(new Polygon.Cell(in.readInt(),in.readInt())))throw new IOException("Duplicate parcel cell");
                parcels.add(new Parcel(parcelId,cells));
            }
            try { zones.add(new Zone(id,type,polygon,algorithm,parcels)); }
            catch(IllegalArgumentException e) { throw new IOException("Invalid parcel layout",e); }
        }
        var buildings = new ArrayList<Building>();
        for (int i = 0, n = count(in, 512); i < n; i++) {
            int id = in.readInt(),
                    zone = in.readInt(),
                    type = in.readUnsignedByte(),
                    x = in.readInt(),
                    y = in.readInt(),
                    z = in.readInt(),
                    capacity = in.readInt(),
                    stock = in.readInt();
            if (id < 1
                    || (type > 3 && !SpecialBuildings.special(type))
                    || (type == SpecialBuildings.EXCHANGE && version < 8)
                    || (type >= 20 && version < 9)
                    || (type >= SpecialBuildings.RAIL_STATION && version < 14)
                    || (type == SpecialBuildings.AIRPORT && (version < 11 || zone != 0 || stock != 0 || capacity % 8 != 0 || capacity > 24
                            // All city frames use the same settlement grade limits, including V4.
                            || y > dev.jayms.net.Terrain.LEGACY_MAX_Y - 8
                            || (long)x + Aviation.WIDTH - 1 > 264
                            || (long)z - 1 < -232 || (long)z + Aviation.depth(capacity / 8) - 1 > 280))
                    || capacity < 1
                    || capacity > 32
                    || stock < 0
                    || (!SpecialBuildings.special(type) && stock > 1000)
                    || (SpecialBuildings.special(type) && (zone < -2 || zone > 0 || (zone == 0 ? stock != 0 : stock < 1)))
                    || y < -27
                    || y > 89
                    || Math.abs((long) x - 8) > (version >= 15 ? 10000 : 256)
                    || Math.abs((long) z - 24) > (version >= 15 ? 10000 : 256)) throw new IOException("Invalid building");
            buildings.add(new Building(id, zone, type, x, y, z, capacity, stock));
        }
        if (buildings.stream().filter(b -> b.type() == SpecialBuildings.AIRPORT).count() > Aviation.MAX_AIRPORTS)
            throw new IOException("Too many airports");
        var citizens = new ArrayList<Citizen>();
        for (int i = 0, n = count(in, 128); i < n; i++) {
            int id = in.readInt();
            String name = in.readUTF();
            int cohort = in.readUnsignedByte();
            float x = number(in),
                    y = number(in),
                    z = number(in),
                    yaw = number(in),
                    phase = number(in),
                    hunger = number(in),
                    money = number(in);
            int home = in.readInt(), job = in.readInt(), horse = in.readInt();
            String activity = in.readUTF();
            if (id < 1
                    || name.length() > 32
                    || cohort > 2
                    || hunger < 0
                    || hunger > 100
                    || money < 0
                    || activity.length() > 64) throw new IOException("Invalid citizen");
            var citizen = new Citizen(id, name, cohort, x, y, z, yaw, phase, hunger, money, home, job, horse, activity);
            if (version >= 9) {
                double age = in.readDouble(); int gender = in.readUnsignedByte(), education = in.readUnsignedByte();
                double study = in.readDouble();
                int spouse = in.readInt(), mother = in.readInt(), father = in.readInt(), school = in.readInt();
                double lastBirth = in.readDouble();
                if (!Double.isFinite(age) || age < 0 || age > 10000 || gender > 1 || education > 4
                        || !Double.isFinite(study) || study < 0 || study > 8
                        || spouse < 0 || mother < 0 || father < 0 || school < 0
                        || !Double.isFinite(lastBirth) || lastBirth > age)
                    throw new IOException("Invalid citizen life history");
                citizen = new Citizen(id, name, cohort, x, y, z, yaw, phase, hunger, money, home, job, horse, activity,
                        age, CitizenLife.Gender.values()[gender], CitizenLife.Education.values()[education],
                        study, spouse, mother, father, school, lastBirth);
            }
            citizens.add(citizen);
        }
        var horses = new ArrayList<Horse>();
        for (int i = 0, n = count(in, 64); i < n; i++)
            horses.add(
                    new Horse(
                            in.readInt(),
                            number(in),
                            number(in),
                            number(in),
                            number(in),
                            number(in),
                            in.readInt()));
        var economy = version < 2 ? CityEconomy.State.empty() : CityEconomy.State.read(in, version);
        var addresses =
                version < 5
                        ? CityAddresses.migrate(roads, buildings)
                        : CityAddresses.read(in, buildings);
        var agriculture =
                version >= 6
                        ? Agriculture.read(in, economy, buildings, citizens, horses)
                        : Agriculture.State.migration(economy.resources().catalog());
        if (version >= 8) {
            try {
                CityCapital.validate(economy.capital(), economy.firms(), citizens);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid capital ownership", e);
            }
        }
        if (version >= 9) {
            var people = new HashMap<Integer, Citizen>();
            for (var c : citizens)
                if (people.put(c.id(), c) != null) throw new IOException("Duplicate citizen");
            for (var c : citizens) {
                if (c.spouse() != 0 && (c.spouse() == c.id() || !people.containsKey(c.spouse())
                        || people.get(c.spouse()).spouse() != c.id() || c.age() <= 18
                        || people.get(c.spouse()).age() <= 18)) throw new IOException("Invalid spouse");
                if (c.mother() != 0 && (!people.containsKey(c.mother()) || c.mother() == c.id())
                        || c.father() != 0 && (!people.containsKey(c.father()) || c.father() == c.id()))
                    throw new IOException("Invalid parent");
                if (c.school() != 0 && buildings.stream().noneMatch(b -> b.id() == c.school()
                        && SpecialBuildings.special(b.type()) && b.type() != SpecialBuildings.EXCHANGE
                        && (SpecialBuildings.kind(b.type()) == 1 || SpecialBuildings.kind(b.type()) == 2
                            || SpecialBuildings.kind(b.type()) == 3 || SpecialBuildings.kind(b.type()) == 5)))
                    throw new IOException("Invalid school");
            }
        }
        var population = version >= 11 ? RegionalPopulation.read(in) : RegionalPopulation.State.empty();
        var aviation = version >= 12 ? Aviation.read(in, buildings, citizens) : Aviation.State.empty();
        if(version>=13) addresses=new CityAddresses.State(addresses.streets(),addresses.addresses(),
                RoadOwnership.read(in,addresses,roads));
        var railway = version >= 14 ? Railway.State.read(in, buildings, citizens) : Railway.State.empty();
        var grid = version >= 15 && in.readBoolean() ? StressGrid.read(in) : null;
        if (grid != null && (!config.city() || !zones.isEmpty() || !roads.isEmpty()))
            throw new IOException("Invalid stress grid snapshot");
        try {
            if (grid != null) {
                for (var b : buildings) validateGridSite(grid,b.zone(),b.type(),b.x(),b.y(),b.z());
                for (var p : economy.plots()) validateGridSite(grid,p.zone(),p.type(),p.x(),p.y(),p.z());
            } else {
                for (var b : buildings) if (Math.abs((long)b.x()-8)>256 || Math.abs((long)b.z()-24)>256)
                    throw new IllegalArgumentException("Building outside ordinary city limits");
                for (var p : economy.plots()) if (Math.abs((long)p.x()-8)>256 || Math.abs((long)p.z()-24)>256)
                    throw new IllegalArgumentException("Plot outside ordinary city limits");
            }
        } catch (IllegalArgumentException e) { throw new IOException("Invalid developed city snapshot",e); }
        return new CityFrame(
                config,
                elapsed,
                roads,
                zones,
                buildings,
                citizens,
                horses,
                economy,
                addresses,
                agriculture, population, aviation, railway, grid,
                version >= 18 ? RoadWear.State.read(in,roads) : RoadWear.State.EMPTY);
    }
}
