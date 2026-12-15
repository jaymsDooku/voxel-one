package dev.jayms.physics;

import java.io.*;
import java.nio.charset.StandardCharsets;

/** Sparse change points, held until the next 120 Hz tick stamped row. */
final class CrossingInputs {
    static final int SEED = 209, TICKS = 840;
    record Input(float throttle, float brake, float rainM3s) {}
    static final Input[] RECORDING = read();

    private static Input[] read() {
        var stream = CrossingInputs.class.getResourceAsStream("crossing-v1.csv");
        if (stream == null) throw new IllegalStateException("Missing crossing recording");
        try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            if (!("crossing-v1," + SEED + ",120," + TICKS).equals(reader.readLine())
                    || !"tick,throttle,brake,rainM3s".equals(reader.readLine()))
                throw new IllegalArgumentException("Unknown crossing recording");
            var result = new Input[TICKS];
            int last = -1;
            for (String line; (line = reader.readLine()) != null;) {
                var f = line.split(",", -1);
                if (f.length != 4) throw new IllegalArgumentException("Invalid crossing row");
                int tick = Integer.parseInt(f[0]);
                var input = new Input(Float.parseFloat(f[1]), Float.parseFloat(f[2]), Float.parseFloat(f[3]));
                if (tick<=last || tick>=TICKS || (last==-1 && tick!=0) || !(Math.abs(input.throttle)<=1
                        && input.brake>=0 && input.brake<=1 && input.rainM3s>=0 && input.rainM3s<=22))
                    throw new IllegalArgumentException("Invalid crossing input");
                result[tick] = input;
                last = tick;
            }
            if (last<0) throw new IllegalArgumentException("Empty recording");
            for (int i=1; i<TICKS; i++) if (result[i]==null) result[i] = result[i-1];
            return result;
        } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
