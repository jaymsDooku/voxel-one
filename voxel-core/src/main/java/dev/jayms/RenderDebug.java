package dev.jayms;

import java.util.List;

public enum RenderDebug {
    OFF, STATS, LOD;

    public RenderDebug next() {
        return switch (this) {
            case OFF -> STATS;
            case STATS -> LOD;
            case LOD -> OFF;
        };
    }

    public record Colour(String name, float r, float g, float b) {}

    // One entry per power-of-two sample step, from 1 to 64 blocks.
    public static final List<Colour> PALETTE = List.of(
            new Colour("Cyan", 0, .9f, 1),
            new Colour("Green", .08f, 1, .1f),
            new Colour("Yellow", 1, .95f, .03f),
            new Colour("Orange", 1, .33f, .02f),
            new Colour("Red", 1, .03f, .04f),
            new Colour("Pink", 1, .04f, .65f),
            new Colour("Blue", .12f, .25f, 1));
}
