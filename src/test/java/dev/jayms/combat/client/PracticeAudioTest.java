package dev.jayms.combat.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PracticeAudioTest {
    @Test void repeatedAndStaleSnapshotsCannotReplayCues() {
        assertFalse(PracticeAudio.newCue(-1, -1, 10));
        assertTrue(PracticeAudio.newCue(8, 5, 10));
        assertFalse(PracticeAudio.newCue(8, 8, 11));
        assertFalse(PracticeAudio.newCue(8, 9, 11));
        assertFalse(PracticeAudio.newCue(8, 5, 17));
        assertFalse(PracticeAudio.newCue(11, 5, 10));
    }

    @Test void bothOriginalSamplesHaveSignalsAndTaperToSilence() {
        for (var cue : PracticeAudio.Cue.values()) {
            var samples = PracticeAudio.samples(cue);
            int peak = 0;
            for (int i = 0; i < samples.limit(); i++) peak = Math.max(peak, Math.abs(samples.get(i)));
            assertTrue(peak > 4000 && peak < 28000);
            assertEquals(0, samples.get(0));
            assertTrue(Math.abs(samples.get(samples.limit() - 1)) <= 5);
        }
        assertNotEquals(PracticeAudio.samples(PracticeAudio.Cue.DAMAGE).remaining(),
                PracticeAudio.samples(PracticeAudio.Cue.BOW).remaining());
    }
}
