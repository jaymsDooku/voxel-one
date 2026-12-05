package dev.jayms.net.atmosphere;

/** Time and atmosphere supplied by a game to the engine's sky renderer. */
public interface SkyEnvironment {
    double hour(double elapsed);
    boolean cycle();
    AtmosphereConfig atmosphere();
}
