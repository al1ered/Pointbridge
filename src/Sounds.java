import org.lwjgl.openal.*;
import org.lwjgl.stb.STBVorbis;
import org.lwjgl.system.MemoryUtil;

import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.lwjgl.openal.AL10.*;
import static org.lwjgl.openal.ALC10.*;

/**
 * Interface sounds (the files from nilmod, see assets/LICENSES.md) played through OpenAL Soft: one default device
 * and context opened on the UI thread, every .ogg decoded once with stb_vorbis, and a small pool of sources so
 * sounds overlap. Levels follow nilmod's NilSound where it sets them. Everything fails quietly: with no device
 * (or before {@link #init}) play does nothing.
 */
final class Sounds {
    /** Every sound in assets/sounds, without the extension. */
    static final List<String> NAMES = List.of("click", "open", "close", "notification");

    /** Settings levels: off, quiet and normal. */
    static final int OFF = 0, QUIET = 1, NORMAL = 2;

    private static final int POOL = 16;
    /** Event levels before the settings level: a click varies within CLICK_VOLUME ± CLICK_SPREAD / 2; attaching and toasts sit below it. */
    static final float CLICK_VOLUME = .5f, CLICK_SPREAD = .12f, ATTACH_VOLUME = .36f, NOTIFICATION_VOLUME = .17f;
    /** Shortest gap between two plays of the same sound, in seconds; rapid events are thinned rather than stacked. */
    private static final Map<String, Double> COOLDOWN = Map.of("click", .04, "open", .06, "close", .06, "notification", .25);

    private static long device, context;
    private static boolean ready, warned;
    private static int level = NORMAL;
    private static final Map<String, Integer> buffers = new HashMap<>();
    private static final int[] sources = new int[POOL];
    private static final long[] startedAt = new long[POOL];
    private static final Map<String, Long> lastPlayed = new HashMap<>();
    private static long lastAny;
    /** Increments whenever a window (menu or dialog) opening or closing makes a sound; see {@link Ui#release}. */
    private static long windowSounds;
    private static final Random random = new Random();
    /** The last click's pitch, so the next one is always audibly different. */
    private static float lastClickPitch = 1;
    private static long lastAttach;

    private Sounds() {}

    /** Decoded 16-bit PCM from an Ogg Vorbis file. */
    record Pcm(int channels, int sampleRate, short[] samples) {
        double seconds() { return samples.length / (double) Math.max(1, channels) / Math.max(1, sampleRate); }
    }

    /** Decodes an .ogg with stb_vorbis (no audio device needed); null when it cannot be read. */
    static Pcm decode(Path file) {
        if (file == null) return null;
        int channels, rate;
        ShortBuffer pcm;
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            IntBuffer c = stack.mallocInt(1), r = stack.mallocInt(1);
            pcm = STBVorbis.stb_vorbis_decode_filename(file.toString(), c, r);
            channels = c.get(0);
            rate = r.get(0);
        }
        if (pcm == null) return null;
        try {
            short[] samples = new short[pcm.remaining()];
            pcm.get(samples);
            return new Pcm(channels, rate, samples);
        } finally {
            MemoryUtil.memFree(pcm); // stb_vorbis allocates through LWJGL's allocator, not libc malloc
        }
    }

    /** Opens the default output device and loads every sound. Call once on the UI thread; safe to call when audio is missing. */
    static synchronized void init() {
        if (ready || device != 0) return;
        try {
            device = alcOpenDevice((java.nio.ByteBuffer) null);
            if (device == 0) { warn("no audio output device"); return; }
            ALCCapabilities deviceCaps = ALC.createCapabilities(device);
            context = alcCreateContext(device, (IntBuffer) null);
            if (context == 0 || !alcMakeContextCurrent(context)) { warn("could not create an audio context"); close(); return; }
            AL.createCapabilities(deviceCaps);
            for (String name : NAMES) {
                Path file = Assets.path("sounds", name + ".ogg");
                Pcm pcm = file == null || !Files.exists(file) ? null : decode(file);
                if (pcm == null) { warn("missing or unreadable sound " + name); continue; }
                int buffer = alGenBuffers();
                alBufferData(buffer, pcm.channels() == 1 ? AL_FORMAT_MONO16 : AL_FORMAT_STEREO16, pcm.samples(), pcm.sampleRate());
                buffers.put(name, buffer);
            }
            for (int i = 0; i < POOL; i++) {
                sources[i] = alGenSources();
                alSourcei(sources[i], AL_SOURCE_RELATIVE, AL_TRUE);
                alSource3f(sources[i], AL_POSITION, 0, 0, 0);
            }
            ready = alGetError() == AL_NO_ERROR;
            if (!ready) { warn("OpenAL reported an error while loading sounds"); close(); }
        } catch (Throwable e) {
            warn(e.toString());
            close();
        }
    }

    /** The output device OpenAL opened, or null when sound is unavailable. */
    static String deviceName() {
        if (device == 0) return null;
        try {
            String all = ALC.getCapabilities().ALC_ENUMERATE_ALL_EXT ? alcGetString(device, EnumerateAllExt.ALC_ALL_DEVICES_SPECIFIER) : null;
            return all != null && !all.isBlank() ? all : alcGetString(device, ALC_DEVICE_SPECIFIER);
        } catch (Throwable e) {
            return null;
        }
    }

    static boolean ready() { return ready; }

    static synchronized void setLevel(int value) { level = Math.max(OFF, Math.min(NORMAL, value)); }

    static int level() { return level; }

    /** Plays a sound as recorded (no filtering); volume 0..1 before the settings level, pitch 1 = as recorded. Never throws. */
    static synchronized void play(String name, float volume, float pitch) {
        if (!ready || level == OFF || volume <= 0) return;
        Integer buffer = buffers.get(name);
        if (buffer == null) return;
        long now = System.nanoTime();
        Double cooldown = COOLDOWN.get(name);
        Long last = lastPlayed.get(name);
        if (cooldown != null && last != null && now - last < cooldown * 1e9) return;
        lastPlayed.put(name, now);
        lastAny = now;
        try {
            int slot = -1;
            for (int i = 0; i < POOL; i++) {
                if (alGetSourcei(sources[i], AL_SOURCE_STATE) != AL_PLAYING) { slot = i; break; }
            }
            if (slot < 0) {
                slot = 0; // every source busy: take over the one that started first
                for (int i = 1; i < POOL; i++) if (startedAt[i] < startedAt[slot]) slot = i;
                alSourceStop(sources[slot]);
            }
            int source = sources[slot];
            alSourcei(source, AL_BUFFER, buffer);
            alSourcef(source, AL_GAIN, Math.min(1, volume * (level == QUIET ? .4f : 1)));
            alSourcef(source, AL_PITCH, Math.max(.5f, Math.min(2, pitch)));
            alSourcePlay(source);
            startedAt[slot] = now;
        } catch (Throwable e) {
            warn(e.toString());
        }
    }

    static void play(String name, float volume) { play(name, volume, 1); }

    // ── Events (one place for every level) ────────────────────────────────

    /**
     * Clicking something: nilmod's module-enable sound, never twice the same. OpenAL's pitch changes speed with it, so
     * each click is a little higher and quicker or lower and slower (0.86–1.16×), at least 4% away from the last one,
     * with a slightly varied level.
     */
    static synchronized void click() {
        lastClickPitch = clickPitch(random, lastClickPitch);
        play("click", CLICK_VOLUME + (random.nextFloat() - .5f) * CLICK_SPREAD, lastClickPitch);
    }

    /** A click pitch in 0.86–1.16, at least 0.04 away from {@code last}. */
    static float clickPitch(Random random, float last) {
        float pitch;
        do pitch = .86f + random.nextFloat() * .30f; while (Math.abs(pitch - last) < .04f);
        return pitch;
    }

    /** The attach pitch: 5% slower and lower than the click as recorded, ±2%. */
    static float attachPitch(Random random) { return .95f + (random.nextFloat() - .5f) * .04f; }

    /**
     * Agents attaching to a bubble (dropped in, a new bubble, grouping): the click sound 5% slower and lower (OpenAL
     * pitch changes both), quieter than a click.
     */
    static synchronized void attach() {
        lastAttach = System.nanoTime();
        play("click", ATTACH_VOLUME, attachPitch(random));
    }

    /** A toast: nilmod's notification, well below the click's level; skipped right after an attach, which already says it. */
    static synchronized void notification() {
        if (System.nanoTime() - lastAttach < 300_000_000L) return;
        play("notification", NOTIFICATION_VOLUME, 1);
    }

    /** A window opening or closing (menus, the bubble card, dialogs): nilmod's settings swipe in and out, at its levels. */
    static synchronized void window(boolean opening) {
        windowSounds++;
        play(opening ? "open" : "close", opening ? .55f : .37f);
    }

    /** Counter of window sounds, so a click that opens or closes a window can stay quiet and let that sound speak. */
    static synchronized long windowSounds() { return windowSounds; }

    /** Releases the sources, buffers, context and device. */
    static synchronized void close() {
        try {
            if (ready) {
                for (int s : sources) if (s != 0) { alSourceStop(s); alDeleteSources(s); }
                for (int b : buffers.values()) alDeleteBuffers(b);
            }
            if (context != 0) { alcMakeContextCurrent(0); alcDestroyContext(context); }
            if (device != 0) alcCloseDevice(device);
        } catch (Throwable ignored) {
            // Shutting down: nothing useful to do.
        }
        Arrays.fill(sources, 0);
        buffers.clear();
        ready = false;
        context = 0;
        device = 0;
    }

    private static void warn(String message) {
        if (warned) return;
        warned = true;
        System.err.println("Pointbridge: sound disabled (" + message + ")");
    }

    /** {@code java -cp 'out:lib/*' Sounds}: opens the audio device and plays every sound once. */
    public static void main(String[] args) throws InterruptedException {
        init();
        System.out.println(ready ? "Sound device: " + deviceName() : "Sound unavailable");
        for (String name : NAMES) {
            Pcm pcm = decode(Assets.path("sounds", name + ".ogg"));
            System.out.printf("%-13s %d ch, %d Hz, %.2f s%n", name, pcm == null ? 0 : pcm.channels(), pcm == null ? 0 : pcm.sampleRate(), pcm == null ? 0 : pcm.seconds());
            play(name, .6f, 1);
            Thread.sleep(pcm == null ? 200 : Math.min(1400, (long) (pcm.seconds() * 1000) + 250));
        }
        close();
    }
}
