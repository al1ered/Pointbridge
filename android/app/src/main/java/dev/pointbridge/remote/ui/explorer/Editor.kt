package dev.pointbridge.remote.ui.explorer

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.theme.Palette
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.registry.IThemeSource
import org.json.JSONArray
import org.json.JSONObject

/** TextMate scopes for each of the desktop's syntax kinds (Syntax.java), used by the editor theme and read-only code. */
internal val SCOPE_KINDS: List<Pair<Int, String>> = listOf(
    1 to "keyword, storage, storage.type, storage.modifier, keyword.control, variable.language",
    2 to "entity.name.type, entity.name.class, support.class, support.type, entity.other.inherited-class, storage.type.java, storage.type.object",
    3 to "entity.name.function, support.function, meta.function-call, meta.method-call entity.name.function",
    4 to "string, string.quoted, markup.inline.raw",
    5 to "constant.numeric",
    6 to "comment, punctuation.definition.comment",
    7 to "constant.language, support.constant, variable.other.constant, variable.other.enummember",
    8 to "storage.type.annotation, meta.declaration.annotation, punctuation.definition.annotation, entity.name.function.decorator",
    9 to "punctuation, meta.brace",
    10 to "entity.name.tag",
    11 to "entity.other.attribute-name",
    12 to "variable.other.property, support.type.property-name, meta.object-literal.key, entity.name.tag.yaml, keyword.other.definition.ini",
    13 to "constant.character.escape",
    14 to "markup.heading, entity.name.section",
    15 to "markup.underline.link, string.other.link",
    16 to "variable, variable.parameter",
    17 to "keyword.operator",
)

private val SELECTORS: List<Pair<String, Int>> = SCOPE_KINDS.flatMap { (kind, scopes) -> scopes.split(',').map { it.trim().substringAfterLast(' ') to kind } }

/** The syntax kind for a token's scopes (outermost first): the most specific scope with the longest matching selector, else plain text. */
fun syntaxKind(scopes: List<String>): Int {
    for (scope in scopes.asReversed()) {
        var best: Pair<String, Int>? = null
        for (sel in SELECTORS) if ((scope == sel.first || scope.startsWith(sel.first + ".")) && sel.first.length > (best?.first?.length ?: -1)) best = sel
        if (best != null) return best.second
    }
    return 0
}

/** TextMate grammars (bundled in assets/textmate) and a theme built from the app's palette. */
object EditorSupport {
    @Volatile private var ready = false
    private var themeName: String? = null

    @Synchronized
    fun init(context: Context) {
        if (ready) return
        FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(context.applicationContext.assets))
        GrammarRegistry.getInstance().loadGrammars("textmate/languages.json")
        ready = true
    }

    /** The grammar scope for a file, or null for plain text. */
    fun scope(path: String): String? {
        val name = path.substringAfterLast('/').lowercase()
        return when (name.substringAfterLast('.', "")) {
            "java" -> "source.java"
            "kt", "kts" -> "source.kotlin"
            "gradle", "groovy" -> "source.groovy"
            "json", "mcmeta", "jsonc" -> "source.json"
            "yml", "yaml" -> "source.yaml"
            "properties", "ini", "cfg", "conf", "toml" -> "source.ini"
            "sh", "bash", "zsh" -> "source.shell"
            "css" -> "source.css"
            "js", "mjs", "cjs", "jsx" -> "source.js"
            "ts", "tsx" -> "source.ts"
            "py" -> "source.python"
            "rs" -> "source.rust"
            "go" -> "source.go"
            "c", "h" -> "source.c"
            "xml", "svg" -> "text.xml"
            "html", "htm" -> "text.html.basic"
            "md" -> "text.html.markdown"
            else -> if (name == "gradlew" || name.endsWith(".env")) "source.shell" else null
        }
    }

    /** Makes the palette's syntax colours the TextMate theme (VS Code scopes mapped to the desktop's kinds). */
    @Synchronized
    fun applyTheme(p: Palette) {
        val name = "pointbridge-" + p.theme.id
        if (themeName == name) return
        fun hex(c: Color) = String.format("#%08X", c.toArgb()).let { "#" + it.substring(3) + it.substring(1, 3) }
        val tokens = JSONArray().put(JSONObject().put("settings", JSONObject().put("foreground", hex(p.syntax(0))).put("background", hex(p.canvas))))
        for ((kind, scopes) in SCOPE_KINDS) tokens.put(JSONObject().put("scope", scopes).put("settings", JSONObject().put("foreground", hex(p.syntax(kind)))))
        val theme = JSONObject().put("name", name).put("type", if (p.theme.light) "light" else "dark")
            // The editor chrome too: the scheme re-reads these from the theme, and unset ones fall back to Sora's own colours.
            .put("colors", JSONObject().put("editor.background", hex(p.canvas)).put("editor.foreground", hex(p.syntax(0)))
                .put("editorIndentGuide.background", hex(p.c(0xff262626))).put("editorIndentGuide.activeBackground", hex(p.c(0xff3a3a3a)))
                .put("editor.lineHighlightBackground", hex(p.c(0xff1d1d1d))).put("editorLineNumber.foreground", hex(p.text4))
                .put("editorLineNumber.activeForeground", hex(p.text2)).put("editorCursor.foreground", hex(p.text)))
            .put("tokenColors", tokens)
        val source = IThemeSource.fromInputStream(theme.toString().byteInputStream(), "$name.json", null)
        val model = ThemeModel(source, name).apply { isDark = !p.theme.light }
        ThemeRegistry.getInstance().loadTheme(model)
        ThemeRegistry.getInstance().setTheme(name)
        themeName = name
    }

    /** The editor's chrome in the palette's colours, flat: no borders, no divider. */
    fun colors(p: Palette): EditorColorScheme {
        val scheme = TextMateColorScheme.create(ThemeRegistry.getInstance())
        fun set(id: Int, c: Color) = scheme.setColor(id, c.toArgb())
        set(EditorColorScheme.WHOLE_BACKGROUND, p.canvas)
        set(EditorColorScheme.LINE_NUMBER_BACKGROUND, p.canvas)
        set(EditorColorScheme.LINE_NUMBER, p.text4)
        set(EditorColorScheme.LINE_NUMBER_CURRENT, p.text2)
        set(EditorColorScheme.LINE_DIVIDER, p.canvas)
        set(EditorColorScheme.CURRENT_LINE, p.c(0xff1d1d1d))
        set(EditorColorScheme.SELECTION_INSERT, p.text)
        set(EditorColorScheme.SELECTION_HANDLE, p.blue)
        set(EditorColorScheme.SELECTED_TEXT_BACKGROUND, p.blue.copy(alpha = .32f))
        set(EditorColorScheme.TEXT_NORMAL, p.syntax(0))
        set(EditorColorScheme.BLOCK_LINE, p.c(0xff262626))
        set(EditorColorScheme.BLOCK_LINE_CURRENT, p.c(0xff3a3a3a))
        set(EditorColorScheme.SCROLL_BAR_THUMB, p.c(0xff3a3a3a))
        set(EditorColorScheme.SCROLL_BAR_THUMB_PRESSED, p.c(0xff5a5a5a))
        set(EditorColorScheme.SCROLL_BAR_TRACK, Color.Transparent)
        set(EditorColorScheme.MATCHED_TEXT_BACKGROUND, p.amber.copy(alpha = .28f))
        set(EditorColorScheme.HIGHLIGHTED_DELIMITERS_FOREGROUND, p.text)
        set(EditorColorScheme.HIGHLIGHTED_DELIMITERS_UNDERLINE, Color.Transparent)
        set(EditorColorScheme.COMPLETION_WND_BACKGROUND, p.c(0xff1c1c1c))
        set(EditorColorScheme.COMPLETION_WND_CORNER, p.c(0xff1c1c1c))
        set(EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY, p.text)
        set(EditorColorScheme.COMPLETION_WND_TEXT_SECONDARY, p.text3)
        set(EditorColorScheme.COMPLETION_WND_TEXT_MATCHED, p.blue)
        set(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT, p.c(0xff2a2a2a))
        set(EditorColorScheme.TEXT_ACTION_WINDOW_BACKGROUND, p.c(0xff262626))
        set(EditorColorScheme.TEXT_ACTION_WINDOW_ICON_COLOR, p.text)
        set(EditorColorScheme.NON_PRINTABLE_CHAR, p.text4)
        set(EditorColorScheme.PROBLEM_ERROR, p.red)
        set(EditorColorScheme.PROBLEM_WARNING, p.amber)
        set(EditorColorScheme.PROBLEM_TYPO, p.text3)
        return scheme
    }

    /** A TextMate language for the file, or plain text. Completion is the phone's own list (EditorAssist), not Sora's. */
    fun language(path: String): Language {
        val scope = scope(path) ?: return EmptyLanguage()
        val registry = GrammarRegistry.getInstance()
        val grammar = registry.findGrammar(scope) ?: return EmptyLanguage()
        return TextMateLanguage.create(scope, registry, ThemeRegistry.getInstance(), false)
    }
}

/** Creates and styles a Sora editor for [path]; pair it with an [EditorAssist] for completion and ghost text. */
@Suppress("UNUSED_PARAMETER")
fun createEditor(context: Context, path: String, remote: Remote, p: Palette, textSizeSp: Float, wrap: Boolean): GhostCodeEditor {
    EditorSupport.init(context)
    EditorSupport.applyTheme(p)
    val mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
    return GhostCodeEditor(context).apply {
        typefaceText = mono
        typefaceLineNumber = mono
        setTextSize(textSizeSp)
        colorScheme = EditorSupport.colors(p)
        ghostColors(p)
        setEditorLanguage(EditorSupport.language(path))
        isLineNumberEnabled = true
        setDividerWidth(0f)
        setDividerMargin(context.resources.displayMetrics.density * 10)
        isHighlightCurrentLine = true
        isScalable = true
        isWordwrap = wrap
        props.symbolPairAutoCompletion = true
        props.autoIndent = true
        // The phone draws its own list inside the screen's layout, so Sora's floating window stays off.
        getComponent(EditorAutoCompletion::class.java).isEnabled = false
        // Whether the on-screen keyboard shows alongside a physical one is Android's setting to make, not the editor's.
        isDisableSoftKbdIfHardKbdAvailable = false
    }
}
