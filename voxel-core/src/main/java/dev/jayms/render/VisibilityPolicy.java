package dev.jayms.render;

/** One sample per main-view detail list. No previous frame's depth or timings enter the decision. */
final class VisibilityPolicy {
    enum Mode { OFF, AUTO, FORCE }
    private final Mode mode;
    private int streak;
    private boolean active;

    VisibilityPolicy(String option, boolean compute, boolean gl33) {
        mode = !compute || gl33 ? Mode.OFF : switch (option) {
            case "force" -> Mode.FORCE;
            case "auto" -> Mode.AUTO;
            default -> Mode.OFF;
        };
    }

    boolean available() { return mode != Mode.OFF; }

    boolean select(boolean compatible, long quads, int pages) {
        if (!available() || !compatible) {
            streak = 0;
            return active = false;
        }
        if (mode == Mode.FORCE) return true;
        boolean change = active ? quads < 32768 || pages < 2 : quads >= 65536 && pages >= 2;
        if (!change) streak = 0;
        else if (++streak >= (active ? 6 : 3)) {
            active = !active;
            streak = 0;
        }
        return active;
    }
}
