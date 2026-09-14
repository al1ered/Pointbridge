import java.nio.file.Files;
import java.nio.file.Path;

/** Every interface sound decodes with stb_vorbis (no audio device needed) and is short, mono or stereo, at a normal rate. */
public class SoundTests {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) throws Exception {
        try (var files = Files.list(Assets.path("sounds"))) {
            long oggs = files.filter(f -> f.toString().endsWith(".ogg")).count();
            check(oggs == Sounds.NAMES.size(), "assets/sounds holds exactly the sounds Sounds.NAMES lists (" + oggs + " files)");
        }
        for (String name : Sounds.NAMES) {
            Path file = Assets.path("sounds", name + ".ogg");
            check(Files.isRegularFile(file), "sound file exists: " + name);
            Sounds.Pcm pcm = Sounds.decode(file);
            check(pcm != null, "decodes: " + name);
            check(pcm.channels() == 1 || pcm.channels() == 2, "mono or stereo: " + name);
            check(pcm.sampleRate() >= 22050 && pcm.sampleRate() <= 96000, "sample rate: " + name + " " + pcm.sampleRate());
            check(pcm.seconds() > .02 && pcm.seconds() < 3, "length: " + name + " " + pcm.seconds());
            int peak = 0;
            for (short v : pcm.samples()) peak = Math.max(peak, Math.abs(v));
            check(peak > 300, "not silent: " + name);
        }
        check(Sounds.decode(Path.of("no-such-sound.ogg")) == null, "a missing file decodes to null");
        // Clicks vary: always in range and never close to the previous pitch.
        java.util.Random random = new java.util.Random(7);
        float last = 1;
        for (int i = 0; i < 2000; i++) {
            float pitch = Sounds.clickPitch(random, last);
            check(pitch >= .86f && pitch <= 1.16f && Math.abs(pitch - last) >= .04f, "click pitch " + pitch + " after " + last);
            last = pitch;
        }
        for (int i = 0; i < 200; i++) {
            float pitch = Sounds.attachPitch(random);
            check(pitch >= .93f && pitch <= .97f, "attach is about 5% slower and lower: " + pitch);
        }
        // Attaching and toasts are quieter than any click (they are no longer filtered, only turned down).
        float quietestClick = Sounds.CLICK_VOLUME - Sounds.CLICK_SPREAD / 2;
        check(Sounds.ATTACH_VOLUME < quietestClick && Sounds.NOTIFICATION_VOLUME < Sounds.ATTACH_VOLUME, "attach and notification sit below the click");
        Sounds.play("type", 1, 1); // no device opened: must be a no-op, not an exception
        Sounds.setLevel(7);
        check(Sounds.level() == Sounds.NORMAL, "level is clamped");
        System.out.println("PASS: " + Sounds.NAMES.size() + " interface sounds decode, sane rates and lengths, click pitch variation, attach/notification levels, silent without a device");
    }
}
