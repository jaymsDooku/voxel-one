package dev.jayms.combat.client;

import dev.jayms.combat.practice.PracticeMatch.View;
import org.lwjgl.BufferUtils;
import org.lwjgl.openal.AL;
import org.lwjgl.openal.ALC;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.Random;

import static org.lwjgl.openal.AL10.*;
import static org.lwjgl.openal.ALC10.*;

/** Plays the local fighter's confirmed damage and bow cues on the render thread. */
final class PracticeAudio implements AutoCloseable {
    private static final int SAMPLE_RATE = 22050;
    private static final long MAX_CUE_AGE = 8;

    enum Cue { DAMAGE, BOW }

    private final int[] buffers = new int[Cue.values().length];
    private final int[] sources = new int[Cue.values().length];
    private long device, context;
    private long damagePlayed = -1, bowPlayed = -1;
    private boolean available, observing;

    PracticeAudio() {
        try {
            device = alcOpenDevice((ByteBuffer) null);
            if (device == 0) return;
            context = alcCreateContext(device, (IntBuffer) null);
            if (context == 0 || !alcMakeContextCurrent(context)) { close(); return; }
            AL.createCapabilities(ALC.createCapabilities(device));
            for (Cue cue : Cue.values()) {
                int index = cue.ordinal();
                buffers[index] = alGenBuffers();
                alBufferData(buffers[index], AL_FORMAT_MONO16, samples(cue), SAMPLE_RATE);
                sources[index] = alGenSources();
                alSourcei(sources[index], AL_BUFFER, buffers[index]);
                alSourcei(sources[index], AL_SOURCE_RELATIVE, AL_TRUE);
                alSourcef(sources[index], AL_GAIN, .55f);
            }
            available = alGetError() == AL_NO_ERROR;
            if (!available) close();
        } catch (RuntimeException | LinkageError unavailable) {
            close();
        }
    }

    void observe(View view) {
        var cues = view.sounds();
        if (observing) {
            if (newCue(cues.damageTick(), damagePlayed, view.tick())) play(Cue.DAMAGE);
            if (newCue(cues.bowTick(), bowPlayed, view.tick())) play(Cue.BOW);
        }
        observing = true;
        damagePlayed = Math.max(damagePlayed, cues.damageTick());
        bowPlayed = Math.max(bowPlayed, cues.bowTick());
    }

    static boolean newCue(long cue, long played, long current) {
        return cue > played && cue >= 0 && cue <= current && current - cue <= MAX_CUE_AGE;
    }

    private void play(Cue cue) {
        if (!available) return;
        int source = sources[cue.ordinal()];
        alSourceStop(source);
        alSourcePlay(source);
    }

    static ShortBuffer samples(Cue cue) {
        boolean bow = cue == Cue.BOW;
        double duration = bow ? .19 : .13;
        var samples = BufferUtils.createShortBuffer((int) (SAMPLE_RATE * duration));
        var random = new Random(bow ? 37 : 19);
        double low = 0;
        for (int i = 0; i < samples.capacity(); i++) {
            double time = i / (double) SAMPLE_RATE;
            double noise = 2 * random.nextDouble() - 1;
            low += .18 * (noise - low);
            double phase = 2 * Math.PI * (bow ? 440 - 460 * time : 105 - 190 * time) * time;
            double tone = bow ? .33 * Math.sin(phase) + .14 * Math.sin(2.6 * phase) + .28 * (noise - low)
                    * Math.exp(-45 * time) : .49 * Math.sin(phase) + .66 * low;
            double envelope = Math.min(1, time / .003) * Math.exp(-(bow ? 25 : 32) * time)
                    * Math.min(1, (duration - time) / .018);
            samples.put((short) Math.round(24_000 * tone * envelope));
        }
        return samples.flip();
    }

    @Override public void close() {
        available = false;
        if (context != 0) {
            for (int source : sources) if (source != 0) alDeleteSources(source);
            for (int buffer : buffers) if (buffer != 0) alDeleteBuffers(buffer);
            alcMakeContextCurrent(0);
            alcDestroyContext(context);
            context = 0;
        }
        if (device != 0) {
            alcCloseDevice(device);
            device = 0;
        }
    }
}
