import java.util.List;

/**
 * The agent CLIs Pointbridge can run, with the model presets and effort levels each one accepts. Efforts are exactly
 * the values the CLI documents (checked against claude --help, codex debug models, opencode models --verbose); a blank
 * model or effort leaves the CLI's own default. Qwen Code has no effort flag, so it only offers the default.
 */
final class Providers {
    record Choice(String label, String value) {}

    /** {@code icon} is the providers/ icon name; {@code modelHint} is the model field's placeholder. */
    record Provider(String id, String label, String shortLabel, String icon, String modelHint, List<Choice> models, List<Choice> efforts) {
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
