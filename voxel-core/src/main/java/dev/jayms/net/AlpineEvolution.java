package dev.jayms.net;

import static dev.jayms.net.Geography.*;

/** V5 integrates a bounded number of seasons over immutable, world-coordinate ground. */
final class AlpineEvolution {
    private final Geography g;
    private final boolean detailed;
    private final int years, lastSeason;
    private final LongLruCache<Fields> cache = new LongLruCache<>(32768);
    private final LongLruCache<Site> sites = new LongLruCache<>(16384);
    private static final int[] DX = {1,0,-1,0}, DZ = {0,1,0,-1};
    private static final double[] PRECIP = {.62,.26,.04,.22};
    private static final double[] THAW = {0,.24,1.25,.09};

    AlpineEvolution(Geography g, int years, AlpineSettings.Season season, boolean detailed) {
        this.detailed = detailed;
        this.g = g;
        this.years = years;
        this.lastSeason = season.ordinal();
    }

    synchronized void clear() {
        cache.clear();
        sites.clear();
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static boolean dry(Fields f) {
        return f.waterLevel() < f.height() && !f.settlement() && f.height() >= 60;
    }

    // The equilibrium line is independent of the season selected for viewing.
    private static double cold(Fields f) {
        return (f.height() - 116) / 42. + .45 * (.8 - f.ecology().sunlight());
    }

    static double export(Fields from, Fields to) {
        if (!dry(from) || !dry(to)) return 0;
        double exposure = from.shape().landform() == Landform.RIDGE ? .35 : 0;
        double shelter = to.shape().landform() == Landform.HOLLOW ? .2 : 0;
        return .07 + exposure + shelter + .2 * clamp((from.height()-to.height()) / 3.);
    }

    private static double snowfall(Fields f) {
        return (.5 + .7 * f.moisture()) * curve((cold(f) + 1.1) / .85);
    }

    private Site site(int x, int z) {
        Site found = sites.get(key(x,z));
        if (found != null) return found;
        Site s = new Site(x,z);
        sites.put(key(x,z),s);
        return s;
    }

    private final class Site {
        final int x,z;
        final double fresh, incoming, outgoing, thaw;
        final double[] flux = new double[years+1];
        int tx,tz, nextYear;
        double snow, firn, ice, snowfall, windIn, windOut, melt, iceIn, iceOut;

        Site(int x, int z) {
            this.x = x;
            this.z = z;
            Fields f = g.fields(x,z), west = g.fields(x-1,z);
            fresh = snowfall(f);
            incoming = snowfall(west) * export(west,f);
            outgoing = fresh * export(f,g.fields(x+1,z));
            thaw = Math.max(0, .93 - cold(f)) * (.88 + .35 * f.ecology().sunlight());
            tx = x;
            tz = z;
            int lowest = f.height();
            for (int d = 0; d < 4; d++) {
                Fields neighbor = g.fields(x+DX[d],z+DZ[d]);
                if (dry(neighbor) && neighbor.height() < lowest) {
                    lowest = neighbor.height();
                    tx = x + DX[d];
                    tz = z + DZ[d];
                }
            }
        }

        // Advance only as far as the caller needs. Historical boundary fluxes are
        // retained even when a neighbor has already advanced to a later year.
        void advance(int year) {
            while (nextYear <= year) {
                int t = nextYear++;
                double sent = flux[t];
                iceOut += sent;
                ice -= sent;
                if (t >= 2) {
                    for (int d = 0; d < 4; d++) {
                        int u = x + DX[d], v = z + DZ[d];
                        Fields other = g.fields(u,v);
                        if (!dry(other) || other.height() <= g.fields(x,z).height()) continue;
                        Site source = site(u,v);
                        if (source.tx == x && source.tz == z) {
                            source.advance(t-1);
                            ice += source.flux[t];
                            iceIn += source.flux[t];
                        }
                    }
                }
                double storm = .78 + .44 * g.noise(x / 120., z / 120., 7001+t);
                double upwindStorm = .78 + .44 * g.noise((x-1) / 120., z / 120., 7001+t);
                for (int s = 0; s <= (t < years ? 3 : lastSeason); s++) {
                    double p = PRECIP[s] * storm;
                    snowfall += fresh * p;
                    double drift = incoming * PRECIP[s] * upwindStorm;
                    windIn += drift;
                    windOut += outgoing * p;
                    snow += (fresh - outgoing) * p + drift;
                    double energy = thaw * THAW[s];
                    double a = Math.min(snow, energy);
                    double b = Math.min(firn, energy-a);
                    double c = Math.min(ice, Math.max(0,energy-a-b));
                    snow -= a;
                    firn -= b;
                    ice -= c;
                    melt += a+b+c;
                    if (s == 3) {
                        double compact = Math.max(0, firn - .3) * .8;
                        ice += compact;
                        firn += snow - compact;
                        snow = 0;
                    }
                }
                // Subgrid drainage removes basal water in overdeepened ice traps.
                // Bound the resolved ice thickness to the local model depth.
                double runoff = Math.max(0, ice - 8);
                ice -= runoff;
                melt += runoff;
                if (t < years && (tx != x || tz != z))
                    flux[t+1] = Math.max(0, ice - .6) * .38;
            }
        }

        double thickness() {
            return ice/.92 + firn/.6 + snow/.25;
        }

        double creep(double difference) {
            return Math.min(.245 * ice, .21 * Math.max(0,difference-.5));
        }

        AlpineSnow pack(int h) {
            advance(years);
            // One simultaneous relaxation of the final free surface. Each edge
            // reads only pre-relaxation storage, independent of traversal order.
            double received = 0, sent = 0;
            for (int d = 0; d < 4; d++) {
                int u = x + DX[d], v = z + DZ[d];
                Fields f = g.fields(u,v);
                if (!dry(f)) continue;
                Site neighbor = site(u,v);
                neighbor.advance(years);
                double difference = (h + thickness()) - (f.height() + neighbor.thickness());
                sent += creep(difference);
                received += neighbor.creep(-difference);
            }
            double finalIce = ice + received - sent;
            int room = Terrain.MAX_Y - h;
            int i = Math.min(room, (int) Math.round(finalIce/.92));
            int f = Math.min(room-i, (int) Math.round(firn/.6));
            int n = Math.min(room-i-f, (int) Math.round(snow/.25));
            return new AlpineSnow(h,snowfall,windIn,windOut,melt,iceIn,iceOut,received,sent,snow,firn,finalIce,n,f,i);
        }
    }

    synchronized Fields fields(int x, int z) {
        long key = key(x,z);
        Fields result = cache.get(key);
        if (result != null) return result;
        Fields b = g.fields(x,z);
        AlpineSnow pack = dry(b) ? site(x,z).pack(b.height())
                : new AlpineSnow(b.height(),0,0,0,0,0,0,0,0,0,0,0,0,0,0);
        int depth = detailed ? (pack.quarters() + 3) / 4 : pack.depth();
        Ecology e = b.ecology();
        if (depth > 0 || e.zone() == Zone.NIVAL)
            e = new Ecology(depth > 0 ? Zone.NIVAL : Zone.BARREN, e.sunlight(),
                    e.rainShadow(),e.snowline(),e.treeline(),0);
        AlpineStand stand = depth > 0 ? AlpineStand.EMPTY : AlpineStand.develop(g,x,z,b,years);
        e = new Ecology(e.zone(),e.sunlight(),e.rainShadow(),e.snowline(),e.treeline(),stand.density());
        result = new Fields(b.height()+depth,b.waterLevel(),b.temperature(),b.moisture(),
                b.fertility(),b.geology(),b.rockExposure(),b.settlement(),b.shape(),e,b.water(),pack,stand);
        cache.put(key,result);
        return result;
    }
}
