import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The agent CLIs Pointbridge can run, with the model presets and effort levels each one accepts. Efforts are exactly
 * the values the CLI documents (checked against claude --help, codex debug models, opencode models --verbose); a blank
 * model or effort leaves the CLI's own default. Qwen Code has no effort flag, so it only offers the default. opencode's
 * own free models ({@code opencode/*}) are read from {@code opencode models} once per launch and join its presets.
 */
final class Providers {
    record Choice(String label, String value) {}

    /** {@code icon} is the providers/ icon name; {@code modelHint} is the model field's placeholder. */
    record Provider(String id, String label, String shortLabel, String icon, String modelHint, List<Choice> models, List<Choice> efforts) {
        /** The presets, with the models the CLI reported joined after the built-in ones (opencode). */
        @Override public List<Choice> models() { return "opencode".equals(id) ? withDiscovered(models, opencodeModels) : models; }

        boolean hasEffort(String effort) {
            if (effort == null || effort.isEmpty()) return true;
            for (Choice c : efforts) if (c.value().equals(effort)) return true;
            return false;
        }
    }

    private static final Choice DEFAULT = new Choice("Default", "");

    static final List<Provider> ALL = List.of(
            new Provider("claude", "Claude Code", "Claude", "claude", "Default (e.g. opus, sonnet)",
                    List.of(DEFAULT, new Choice("Fable", "fable"), new Choice("Opus", "opus"), new Choice("Sonnet", "sonnet"), new Choice("Haiku", "haiku")),
                    // "ultracode" isn't in claude --help but --effort accepts it: xhigh plus workflows that fan out to many agents.
                    List.of(DEFAULT, new Choice("Low", "low"), new Choice("Medium", "medium"), new Choice("High", "high"), new Choice("XHigh", "xhigh"), new Choice("Max", "max"), new Choice("Ultracode", "ultracode"))),
            new Provider("codex", "Codex", "Codex", "openai", "Default model",
                    List.of(DEFAULT, new Choice("GPT-6 Astra", "gpt-6-astra"), new Choice("GPT-5.6 Sol", "gpt-5.6-sol"), new Choice("GPT-5.6 Terra", "gpt-5.6-terra"),
                            new Choice("GPT-5.6 Luna", "gpt-5.6-luna"), new Choice("GPT-5.5", "gpt-5.5")),
                    List.of(DEFAULT, new Choice("Low", "low"), new Choice("Medium", "medium"), new Choice("High", "high"), new Choice("XHigh", "xhigh"), new Choice("Max", "max"))),
            new Provider("opencode", "opencode", "opencode", "opencode", "Default (provider/model)",
                    List.of(DEFAULT, new Choice("Big Pickle", "opencode/big-pickle"), new Choice("MiMo V2.5 Free", "opencode/mimo-v2.5-free")),
                    List.of(DEFAULT, new Choice("Low", "low"), new Choice("Medium", "medium"), new Choice("High", "high"), new Choice("Max", "max"))),
            new Provider("qwen", "Qwen Code", "Qwen", "qwen", "Default (from Qwen settings)",
                    List.of(DEFAULT, new Choice("Qwen3.6 Plus", "qwen3.6-plus"), new Choice("Qwen3.7 Plus", "qwen3.7-plus"), new Choice("Qwen3.7 Max", "qwen3.7-max")),
                    List.of(DEFAULT)));

    private Providers() {}

    /** Model ids {@code opencode models} reported under its own opencode/ provider (empty until read). */
    private static volatile List<String> opencodeModels = List.of();
    private static volatile boolean discovering;
    private static final Pattern OPENCODE_MODEL = Pattern.compile("^opencode/[A-Za-z0-9._-]+$");

    /** Built-in presets first (Default, Big Pickle, …), then reported models not already among them, in the CLI's order. */
    static List<Choice> withDiscovered(List<Choice> presets, List<String> ids) {
        if (ids.isEmpty()) return presets;
        List<Choice> out = new ArrayList<>(presets);
        Set<String> known = new LinkedHashSet<>();
        for (Choice c : presets) known.add(c.value());
        for (String id : ids) if (known.add(id)) out.add(new Choice(modelLabel(id), id));
        return List.copyOf(out);
    }

    /** The opencode/* model ids in {@code opencode models} output. */
    static List<String> parseOpencodeModels(String output) {
        List<String> out = new ArrayList<>();
        if (output == null) return out;
        for (String line : output.split("\\R")) {
            String id = line.strip();
            if (OPENCODE_MODEL.matcher(id).matches() && !out.contains(id)) out.add(id);
        }
        return out;
    }

    /** "opencode/nemotron-3.5-lightning-free" → "Nemotron 3.5 Lightning Free". */
    static String modelLabel(String id) {
        String name = id.substring(id.indexOf('/') + 1);
        StringBuilder b = new StringBuilder();
        for (String word : name.split("[-_]+")) {
            if (word.isEmpty()) continue;
            if (!b.isEmpty()) b.append(' ');
            b.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1).toLowerCase(Locale.ROOT));
        }
        return b.toString();
    }

    static void setOpencodeModels(List<String> ids) { opencodeModels = List.copyOf(ids); }

    /**
     * Reads {@code opencode models} in the background, once per launch, and calls {@code changed} when presets were added.
     * Stdin is closed (opencode waits on it otherwise) and the command gets 20 s; a missing CLI or a failure leaves the
     * built-in presets.
     */
    static void discover(Runnable changed) {
        if (discovering) return;
        discovering = true;
        Thread.ofVirtual().name("pointbridge-opencode-models").start(() -> {
            Process p = null;
            try {
                p = new ProcessBuilder("opencode", "models").redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null")))
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                Process running = p;
                StringBuilder out = new StringBuilder();
                Thread reader = Thread.ofVirtual().start(() -> {
                    try { out.append(new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8)); } catch (IOException ignored) { }
                });
                if (!p.waitFor(20, TimeUnit.SECONDS)) return;
                reader.join(2000);
                List<String> ids = parseOpencodeModels(out.toString());
                if (ids.isEmpty()) return;
                setOpencodeModels(ids);
                changed.run();
            } catch (IOException e) {
                // opencode isn't installed: its built-in presets stay
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                if (p != null && p.isAlive()) p.destroyForcibly();
            }
        });
    }

    static Provider byId(String id) {
        for (Provider p : ALL) if (p.id().equals(id)) return p;
        return null;
    }

    static boolean known(String id) { return byId(id) != null; }

    /** "Claude Code", "Codex", …; unknown ids as given. */
    static String label(String id) {
        Provider p = byId(id);
        return p == null ? id : p.label();
    }
}
