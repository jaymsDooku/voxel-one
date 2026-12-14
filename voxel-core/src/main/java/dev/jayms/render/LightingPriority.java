package dev.jayms.render;

/**
 * Chooses which upload starts first when sky and global illumination can progress independently.
 */
final class LightingPriority {
    enum First {
        SKY,
        GI,
        URGENT_GI
    }

    private int turn;
    private boolean giFirst;

    First next(boolean missingGi, boolean missingSky) {
        turn++;
        if (urgentGi(missingGi, missingSky, turn)) return First.URGENT_GI;
        if (missingSky || missingGi) return First.SKY;

        // Only ordinary turns advance the alternating order.
        giFirst = !giFirst;
        return giFirst ? First.GI : First.SKY;
    }

    static boolean urgentGi(boolean missingGi, boolean missingSky, int turn) {
        // Give sky every fourth turn even if nearby GI remains incomplete.
        return missingGi && !missingSky && turn % 4 != 0;
    }
}
