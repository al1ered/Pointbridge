import java.util.List;

/**
 * Colour themes. The UI is written in Pointbridge Dark colours; {@link #map} turns every grey
 * (by level) and each accent into the active theme's colour as geometry and tints are batched,
 * so panels, text, icons and syntax all follow the theme without per-widget colour code.
 *
 * <p>Greys map along a ramp through the theme's window background (level 0x00), panels (0x0e),
 * editor/canvas (0x16) and text (0xed): surfaces, borders and muted text in between are mixes of
 * canvas and text, exactly as they are in Pointbridge Dark.
 */
final class Palette {
    /**
     * A theme. {@code syntax} is keyword, type, function, string, number, comment, annotation, tag,
     * property, escape.
     */
    record Theme(String id, String name, boolean light, int bg, int panel, int canvas, int text, int selection,
                 int green, int amber, int red, int blue, int... syntax) {}

    static final List<Theme> THEMES = List.of(
            new Theme("pointbridge-dark", "Pointbridge Dark", false, 0x000000, 0x0e0e0e, 0x161616, 0xededed, 0x2f4a6e,
                    0x4ade80, 0xfbbf24, 0xf87171, 0x7ab8ff,
                    0xc0a3dc, 0xe3c28f, 0x8fb7e3, 0xa8c98f, 0xe0a37c, 0x6c7077, 0x86c1b9, 0xe39a9a, 0x8fc1d9, 0xd8b88a),
            new Theme("dark-plus", "Dark+", false, 0x111111, 0x181818, 0x1f1f1f, 0xcccccc, 0x264f78,
                    0x73c991, 0xe2c08d, 0xf14c4c, 0x3794ff,
                    0x569cd6, 0x4ec9b0, 0xdcdcaa, 0xce9178, 0xb5cea8, 0x6a9955, 0xdcdcaa, 0x569cd6, 0x9cdcfe, 0xd7ba7d),
            new Theme("light-plus", "Light+", true, 0xe4e4e4, 0xf8f8f8, 0xffffff, 0x3b3b3b, 0xadd6ff,
                    0x388a34, 0x895503, 0xe51400, 0x005fb8,
                    0x0000ff, 0x267f99, 0x795e26, 0xa31515, 0x098658, 0x008000, 0x795e26, 0x800000, 0x001080, 0xee0000),
            new Theme("one-dark", "One Dark Pro", false, 0x1b1f23, 0x21252b, 0x282c34, 0xabb2bf, 0x3e4451,
                    0x98c379, 0xe5c07b, 0xe06c75, 0x61afef,
                    0xc678dd, 0xe5c07b, 0x61afef, 0x98c379, 0xd19a66, 0x7f848e, 0x61afef, 0xe06c75, 0xe06c75, 0x56b6c2),
            new Theme("dracula", "Dracula", false, 0x191a21, 0x21222c, 0x282a36, 0xf8f8f2, 0x44475a,
                    0x50fa7b, 0xffb86c, 0xff5555, 0x8be9fd,
                    0xff79c6, 0x8be9fd, 0x50fa7b, 0xf1fa8c, 0xbd93f9, 0x6272a4, 0x50fa7b, 0xff79c6, 0x66d9ef, 0xff79c6),
            new Theme("catppuccin-mocha", "Catppuccin Mocha", false, 0x11111b, 0x181825, 0x1e1e2e, 0xcdd6f4, 0x45475a,
                    0xa6e3a1, 0xf9e2af, 0xf38ba8, 0x89b4fa,
                    0xcba6f7, 0xf9e2af, 0x89b4fa, 0xa6e3a1, 0xfab387, 0x9399b2, 0xf9e2af, 0x89b4fa, 0xb4befe, 0xf5c2e7),
            new Theme("catppuccin-macchiato", "Catppuccin Macchiato", false, 0x181926, 0x1e2030, 0x24273a, 0xcad3f5, 0x494d64,
                    0xa6da95, 0xeed49f, 0xed8796, 0x8aadf4,
                    0xc6a0f6, 0xeed49f, 0x8aadf4, 0xa6da95, 0xf5a97f, 0x939ab7, 0xeed49f, 0x8aadf4, 0xb7bdf8, 0xf5bde6),
            new Theme("catppuccin-frappe", "Catppuccin Frappé", false, 0x232634, 0x292c3c, 0x303446, 0xc6d0f5, 0x51576d,
                    0xa6d189, 0xe5c890, 0xe78284, 0x8caaee,
                    0xca9ee6, 0xe5c890, 0x8caaee, 0xa6d189, 0xef9f76, 0x949cbb, 0xe5c890, 0x8caaee, 0xbabbf1, 0xf4b8e4),
            new Theme("catppuccin-latte", "Catppuccin Latte", true, 0xdce0e8, 0xe6e9ef, 0xeff1f5, 0x4c4f69, 0xccd0da,
                    0x40a02b, 0xdf8e1d, 0xd20f39, 0x1e66f5,
                    0x8839ef, 0xdf8e1d, 0x1e66f5, 0x40a02b, 0xfe640b, 0x7c7f93, 0xdf8e1d, 0x1e66f5, 0x7287fd, 0xea76cb),
            new Theme("nord", "Nord", false, 0x242933, 0x292e39, 0x2e3440, 0xd8dee9, 0x434c5e,
                    0xa3be8c, 0xebcb8b, 0xbf616a, 0x88c0d0,
                    0x81a1c1, 0x8fbcbb, 0x88c0d0, 0xa3be8c, 0xb48ead, 0x616e88, 0xd08770, 0x81a1c1, 0x88c0d0, 0xebcb8b),
            new Theme("gruvbox-dark", "Gruvbox Dark", false, 0x161819, 0x1d2021, 0x282828, 0xebdbb2, 0x504945,
                    0xb8bb26, 0xfabd2f, 0xfb4934, 0x83a598,
                    0xfb4934, 0xfabd2f, 0x8ec07c, 0xb8bb26, 0xd3869b, 0x928374, 0xfe8019, 0x83a598, 0x83a598, 0xfe8019),
            new Theme("solarized-dark", "Solarized Dark", false, 0x001e26, 0x00252f, 0x002b36, 0x93a1a1, 0x274642,
                    0x859900, 0xb58900, 0xdc322f, 0x268bd2,
                    0x859900, 0xb58900, 0x268bd2, 0x2aa198, 0xd33682, 0x586e75, 0x6c71c4, 0x268bd2, 0x268bd2, 0xdc322f),
            new Theme("solarized-light", "Solarized Light", true, 0xe2dbc5, 0xeee8d5, 0xfdf6e3, 0x586e75, 0xe3dcc6,
                    0x859900, 0xb58900, 0xdc322f, 0x268bd2,
                    0x859900, 0xb58900, 0x268bd2, 0x2aa198, 0xd33682, 0x93a1a1, 0x6c71c4, 0x268bd2, 0x268bd2, 0xdc322f),
            new Theme("monokai", "Monokai", false, 0x171814, 0x1e1f1c, 0x272822, 0xf8f8f2, 0x49483e,
                    0xa6e22e, 0xe6db74, 0xf92672, 0x66d9ef,
                    0xf92672, 0x66d9ef, 0xa6e22e, 0xe6db74, 0xae81ff, 0x75715e, 0xa6e22e, 0xf92672, 0x66d9ef, 0xae81ff),
            new Theme("github-dark", "GitHub Dark", false, 0x000000, 0x010409, 0x0d1117, 0xe6edf3, 0x1f3a5f,
                    0x3fb950, 0xd29922, 0xf85149, 0x58a6ff,
                    0xff7b72, 0xffa657, 0xd2a8ff, 0xa5d6ff, 0x79c0ff, 0x8b949e, 0xd2a8ff, 0x7ee787, 0x79c0ff, 0xffa198),
            new Theme("github-light", "GitHub Light", true, 0xe7ebef, 0xf6f8fa, 0xffffff, 0x1f2328, 0xcfe4ff,
                    0x1a7f37, 0x9a6700, 0xcf222e, 0x0969da,
                    0xcf222e, 0x953800, 0x8250df, 0x0a3069, 0x0550ae, 0x6e7781, 0x8250df, 0x116329, 0x0550ae, 0x82071e),
            new Theme("tokyo-night", "Tokyo Night", false, 0x101014, 0x16161e, 0x1a1b26, 0xa9b1d6, 0x2f3549,
                    0x9ece6a, 0xe0af68, 0xf7768e, 0x7aa2f7,
                    0xbb9af7, 0x0db9d7, 0x7aa2f7, 0x9ece6a, 0xff9e64, 0x565f89, 0x7dcfff, 0xf7768e, 0x7dcfff, 0x89ddff),
            new Theme("rose-pine", "Rosé Pine", false, 0x110f19, 0x16141f, 0x191724, 0xe0def4, 0x403d52,
                    0x9ccfd8, 0xf6c177, 0xeb6f92, 0xc4a7e7,
                    0x31748f, 0x9ccfd8, 0xebbcba, 0xf6c177, 0xf6c177, 0x6e6a86, 0xc4a7e7, 0x9ccfd8, 0x9ccfd8, 0xeb6f92));

    /** Pointbridge Dark accents and syntax colours as the UI code writes them, in the theme record's order. */
    private static final int[] SOURCE = {
            0x2f4a6e, 0x2c3a4c, 0x282b30, 0x262b31,             // text selection, code selection, unfocused, find match
            0x4ade80, 0xfbbf24, 0xf87171, 0x7ab8ff,             // green, amber, red, blue
            0x4f9a66, 0x5a86b4, 0xb45c5c, 0x3b2020, 0xff9a9a,   // git added, modified, deleted, danger plate, danger text
            0xc0a3dc, 0xe3c28f, 0x8fb7e3, 0xa8c98f, 0xe0a37c, 0x6c7077, 0x86c1b9, 0xe39a9a, 0x8fc1d9, 0xd8b88a,
    };

    private static final int[] GREYS = new int[256];
    private static final int[] TARGET = new int[SOURCE.length];
    private static Theme current = THEMES.getFirst();
    private static boolean identity = true, raw;

    private Palette() {}

    static Theme current() { return current; }

    static Theme byId(String id) {
        for (Theme t : THEMES) if (t.id().equals(id)) return t;
        return THEMES.getFirst();
    }

    /** Makes {@code theme} active; takes effect from the next colour submitted. */
    static synchronized void apply(Theme theme) {
        current = theme;
        identity = theme == THEMES.getFirst();
        int strong = theme.light() ? mix(theme.text(), 0x000000, .55f) : mix(theme.text(), 0xffffff, .7f);
        for (int v = 0; v < 256; v++) {
            if (v <= 0x0e) GREYS[v] = mix(theme.bg(), theme.panel(), v / 14f);
            else if (v <= 0x16) GREYS[v] = mix(theme.panel(), theme.canvas(), (v - 0x0e) / 8f);
            else if (v <= 0xed) GREYS[v] = mix(theme.canvas(), theme.text(), (v - 0x16) / 215f);
            else GREYS[v] = mix(theme.text(), strong, (v - 0xed) / 18f);
        }
        int[] syntax = theme.syntax();
        int[] to = {
                theme.selection(), theme.selection(), mix(theme.selection(), theme.canvas(), .5f), mix(theme.selection(), theme.canvas(), .3f),
                theme.green(), theme.amber(), theme.red(), theme.blue(),
                mix(theme.green(), theme.canvas(), .25f), mix(theme.blue(), theme.canvas(), .25f), mix(theme.red(), theme.canvas(), .2f),
                mix(theme.red(), theme.panel(), .8f), mix(theme.red(), theme.text(), .3f),
        };
        System.arraycopy(to, 0, TARGET, 0, to.length);
        System.arraycopy(syntax, 0, TARGET, to.length, Math.min(syntax.length, TARGET.length - to.length));
    }

    /** While on, colours are drawn exactly as given (theme swatches). */
    static void raw(boolean on) { raw = on; }

    /** The active theme's version of a Pointbridge Dark colour (alpha kept); other colours pass through. */
    static int map(int argb) {
        if (identity || raw) return argb;
        int r = (argb >>> 16) & 255, g = (argb >>> 8) & 255, b = argb & 255;
        if (r == g && g == b) return (argb & 0xff000000) | GREYS[r];
        int rgb = argb & 0xffffff;
        for (int i = 0; i < SOURCE.length; i++) if (SOURCE[i] == rgb) return (argb & 0xff000000) | TARGET[i];
        return argb;
    }

    static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return Math.round(ar + (br - ar) * t) << 16 | Math.round(ag + (bg - ag) * t) << 8 | Math.round(ab + (bb - ab) * t);
    }

    // ── Terminal colours ──────────────────────────────────────────────────

    /**
     * The 16 ANSI colours (black, red, green, yellow, blue, magenta, cyan, white, then the bright ones) per theme: each
     * theme's own terminal palette where it publishes one, Pointbridge Dark's built from its accents. Light themes keep
     * white readable on their light ground.
     */
    private static final java.util.Map<String, int[]> TERMINAL = java.util.Map.ofEntries(
            java.util.Map.entry("pointbridge-dark", new int[]{0x2e2e2e, 0xf87171, 0x4ade80, 0xfbbf24, 0x7ab8ff, 0xc0a3dc, 0x86c1b9, 0xd4d4d4,
                    0x6f6f6f, 0xfca5a5, 0x86efac, 0xfcd34d, 0xa8d0ff, 0xd8c3ec, 0xa9d8d0, 0xffffff}),
            java.util.Map.entry("dark-plus", new int[]{0x000000, 0xcd3131, 0x0dbc79, 0xe5e510, 0x2472c8, 0xbc3fbc, 0x11a8cd, 0xe5e5e5,
                    0x666666, 0xf14c4c, 0x23d18b, 0xf5f543, 0x3b8eea, 0xd670d6, 0x29b8db, 0xe5e5e5}),
            java.util.Map.entry("light-plus", new int[]{0x000000, 0xcd3131, 0x107c10, 0x949800, 0x0451a5, 0xbc05bc, 0x0598bc, 0x555555,
                    0x666666, 0xcd3131, 0x14ce14, 0xb5ba00, 0x0451a5, 0xbc05bc, 0x0598bc, 0xa5a5a5}),
            java.util.Map.entry("one-dark", new int[]{0x3f4451, 0xe06c75, 0x98c379, 0xe5c07b, 0x61afef, 0xc678dd, 0x56b6c2, 0xd7dae0,
                    0x5c6370, 0xef7b84, 0xa8d38a, 0xf0ca8b, 0x74baf2, 0xd38ae6, 0x6cc4cf, 0xffffff}),
            java.util.Map.entry("dracula", new int[]{0x21222c, 0xff5555, 0x50fa7b, 0xf1fa8c, 0xbd93f9, 0xff79c6, 0x8be9fd, 0xf8f8f2,
                    0x6272a4, 0xff6e6e, 0x69ff94, 0xffffa5, 0xd6acff, 0xff92df, 0xa4ffff, 0xffffff}),
            java.util.Map.entry("catppuccin-mocha", new int[]{0x45475a, 0xf38ba8, 0xa6e3a1, 0xf9e2af, 0x89b4fa, 0xf5c2e7, 0x94e2d5, 0xbac2de,
                    0x585b70, 0xf38ba8, 0xa6e3a1, 0xf9e2af, 0x89b4fa, 0xf5c2e7, 0x94e2d5, 0xa6adc8}),
            java.util.Map.entry("catppuccin-macchiato", new int[]{0x494d64, 0xed8796, 0xa6da95, 0xeed49f, 0x8aadf4, 0xf5bde6, 0x8bd5ca, 0xb8c0e0,
                    0x5b6078, 0xed8796, 0xa6da95, 0xeed49f, 0x8aadf4, 0xf5bde6, 0x8bd5ca, 0xa5adcb}),
            java.util.Map.entry("catppuccin-frappe", new int[]{0x51576d, 0xe78284, 0xa6d189, 0xe5c890, 0x8caaee, 0xf4b8e4, 0x81c8be, 0xb5bfe2,
                    0x626880, 0xe78284, 0xa6d189, 0xe5c890, 0x8caaee, 0xf4b8e4, 0x81c8be, 0xa5adce}),
            java.util.Map.entry("catppuccin-latte", new int[]{0x5c5f77, 0xd20f39, 0x40a02b, 0xdf8e1d, 0x1e66f5, 0xea76cb, 0x179299, 0x9ca0b0,
                    0x6c6f85, 0xd20f39, 0x40a02b, 0xdf8e1d, 0x1e66f5, 0xea76cb, 0x179299, 0x7c7f93}),
            java.util.Map.entry("nord", new int[]{0x3b4252, 0xbf616a, 0xa3be8c, 0xebcb8b, 0x81a1c1, 0xb48ead, 0x88c0d0, 0xe5e9f0,
                    0x4c566a, 0xbf616a, 0xa3be8c, 0xebcb8b, 0x81a1c1, 0xb48ead, 0x8fbcbb, 0xeceff4}),
            java.util.Map.entry("gruvbox-dark", new int[]{0x282828, 0xcc241d, 0x98971a, 0xd79921, 0x458588, 0xb16286, 0x689d6a, 0xa89984,
                    0x928374, 0xfb4934, 0xb8bb26, 0xfabd2f, 0x83a598, 0xd3869b, 0x8ec07c, 0xebdbb2}),
            java.util.Map.entry("solarized-dark", new int[]{0x073642, 0xdc322f, 0x859900, 0xb58900, 0x268bd2, 0xd33682, 0x2aa198, 0xeee8d5,
                    0x586e75, 0xcb4b16, 0x859900, 0xb58900, 0x268bd2, 0x6c71c4, 0x2aa198, 0xfdf6e3}),
            java.util.Map.entry("solarized-light", new int[]{0x073642, 0xdc322f, 0x859900, 0xb58900, 0x268bd2, 0xd33682, 0x2aa198, 0x93a1a1,
                    0x586e75, 0xcb4b16, 0x859900, 0xb58900, 0x268bd2, 0x6c71c4, 0x2aa198, 0x839496}),
            java.util.Map.entry("monokai", new int[]{0x272822, 0xf92672, 0xa6e22e, 0xf4bf75, 0x66d9ef, 0xae81ff, 0xa1efe4, 0xf8f8f2,
                    0x75715e, 0xf92672, 0xa6e22e, 0xf4bf75, 0x66d9ef, 0xae81ff, 0xa1efe4, 0xf9f8f5}),
            java.util.Map.entry("github-dark", new int[]{0x484f58, 0xff7b72, 0x3fb950, 0xd29922, 0x58a6ff, 0xbc8cff, 0x39c5cf, 0xb1bac4,
                    0x6e7681, 0xffa198, 0x56d364, 0xe3b341, 0x79c0ff, 0xd2a8ff, 0x56d4dd, 0xffffff}),
            java.util.Map.entry("github-light", new int[]{0x24292f, 0xcf222e, 0x116329, 0x4d2d00, 0x0550ae, 0x8250df, 0x1b7c83, 0x6e7781,
                    0x57606a, 0xa40e26, 0x1a7f37, 0x633c01, 0x0969da, 0x8250df, 0x3192aa, 0x8c959f}),
            java.util.Map.entry("tokyo-night", new int[]{0x15161e, 0xf7768e, 0x9ece6a, 0xe0af68, 0x7aa2f7, 0xbb9af7, 0x7dcfff, 0xa9b1d6,
                    0x414868, 0xf7768e, 0x9ece6a, 0xe0af68, 0x7aa2f7, 0xbb9af7, 0x7dcfff, 0xc0caf5}),
            java.util.Map.entry("rose-pine", new int[]{0x26233a, 0xeb6f92, 0x31748f, 0xf6c177, 0x9ccfd8, 0xc4a7e7, 0xebbcba, 0xe0def4,
                    0x6e6a86, 0xeb6f92, 0x31748f, 0xf6c177, 0x9ccfd8, 0xc4a7e7, 0xebbcba, 0xe0def4}));

    /** {@code theme}'s 16 ANSI colours as 0xRRGGBB; a theme without its own palette gets one from its accents. */
    static int[] terminal(Theme theme) {
        int[] own = TERMINAL.get(theme.id());
        if (own != null) return own;
        int text = theme.text(), ground = theme.canvas();
        int black = mix(ground, text, .15f), white = mix(ground, text, .8f);
        int magenta = theme.syntax().length > 0 ? theme.syntax()[0] : theme.blue(), cyan = mix(theme.blue(), theme.green(), .5f);
        int[] base = {black, theme.red(), theme.green(), theme.amber(), theme.blue(), magenta, cyan, white};
        int[] out = new int[16];
        int toward = theme.light() ? 0x000000 : 0xffffff;
        for (int i = 0; i < 8; i++) {
            out[i] = base[i];
            out[i + 8] = mix(base[i], toward, i == 0 ? .3f : .2f);
        }
        return out;
    }

    /** An xterm 256-colour index as 0xRRGGBB (16–231 the colour cube, 232–255 the greys); 0–15 come from {@link #terminal}. */
    static int xterm256(int index, int[] ansi) {
        if (index < 16) return ansi[Math.max(0, index)];
        if (index < 232) {
            int i = index - 16, r = i / 36, g = i / 6 % 6, b = i % 6;
            return cube(r) << 16 | cube(g) << 8 | cube(b);
        }
        int v = 8 + (Math.min(255, index) - 232) * 10;
        return v << 16 | v << 8 | v;
    }

    private static int cube(int level) { return level == 0 ? 0 : 55 + level * 40; }
}
