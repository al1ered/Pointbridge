package dev.pointbridge.remote.ui.explorer

import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.res.ResourcesCompat
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Completion
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.theme.Palette
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.completion.CompletionHelper
import io.github.rosemoe.sora.lang.completion.CompletionItem
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.Content
import io.github.rosemoe.sora.text.ContentReference
import io.github.rosemoe.sora.util.MyCharacter
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.component.EditorCompletionAdapter
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.grammar.IGrammar
import org.eclipse.tm4e.core.registry.IThemeSource
import org.eclipse.tm4e.languageconfiguration.internal.model.LanguageConfiguration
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

    /** A TextMate language with the PC's project-aware completion, or plain text. */
    fun language(path: String, remote: Remote): Language {
        val scope = scope(path) ?: return EmptyLanguage()
        val registry = GrammarRegistry.getInstance()
        val grammar = registry.findGrammar(scope) ?: return EmptyLanguage()
        return CodeLanguage(grammar, registry.findLanguageConfiguration(grammar.scopeName), registry, ThemeRegistry.getInstance(), path, remote)
    }
}

/**
 * Completion asks the PC first (project symbols, members, imports); when it doesn't answer in time, the
 * identifiers of this file and the keywords stand in.
 */
class CodeLanguage(
    grammar: IGrammar, configuration: LanguageConfiguration?, grammars: GrammarRegistry, themes: ThemeRegistry,
    private val path: String, private val remote: Remote,
) : TextMateLanguage(grammar, configuration, grammars, themes, true) {

    override fun requireAutoComplete(content: ContentReference, position: CharPosition, publisher: CompletionPublisher, extraArguments: Bundle) {
        // Typing fast restarts completion on every key; wait a moment so only the last request reaches the PC.
        try { Thread.sleep(90) } catch (_: InterruptedException) { return }
        CompletionHelper.checkCancelled()
        val text = snapshot(content)
        val answer = if (text != null) remote.completeBlocking(path, text, position.line, position.column) else null
        CompletionHelper.checkCancelled()
        if (answer == null || answer.second.isEmpty()) {
            super.requireAutoComplete(content, position, publisher, extraArguments)
            return
        }
        val (prefix, items) = answer
        val typed = CompletionHelper.computePrefix(content, position, MyCharacter::isJavaIdentifierPart)
        // The PC ranks; keep its order.
        publisher.setComparator(null)
        publisher.addItems(items.map { PcCompletion(it, it.replace ?: if (prefix.isNotEmpty()) prefix.length else typed.length, path) })
    }

    /** The buffer as text for the PC, or null when it's too big to send on every keystroke. */
    private fun snapshot(content: ContentReference): String? {
        val lines = content.lineCount
        val out = StringBuilder()
        for (i in 0 until lines) {
            if (i > 0) out.append('\n')
            out.append(content.getLine(i))
            if (out.length > 1_000_000) return null
        }
        return out.toString()
    }
}

/** One of the PC's suggestions: replaces the typed prefix and adds its import when the file lacks it. */
class PcCompletion(val item: Completion, typed: Int, private val path: String) : CompletionItem(item.label, item.detail) {
    init {
        kind = null
        prefixLength = typed
    }

    override fun performCompletion(editor: CodeEditor, text: Content, line: Int, column: Int) {
        val start = (column - prefixLength).coerceAtLeast(0)
        if (column > start) text.delete(line, start, line, column)
        text.insert(line, start, item.insert)
        // The PC says where the caret goes, e.g. inside the call's parentheses (a template's text may span lines).
        item.caret?.let {
            val at = it.coerceIn(0, item.insert.length)
            val before = item.insert.substring(0, at)
            val breaks = before.count { c -> c == '\n' }
            editor.setSelection(line + breaks, if (breaks == 0) start + at else at - before.lastIndexOf('\n') - 1)
        }
        val import = item.import ?: return
        val kotlin = path.endsWith(".kt") || path.endsWith(".kts")
        val statement = "import $import" + if (kotlin) "" else ";"
        var after = -1
        for (i in 0 until text.lineCount) {
            val l = text.getLineString(i).trim()
            if (l == statement || l == "import $import") return
            if (l.startsWith("package ") || l.startsWith("import ")) after = i
            else if (l.isNotEmpty() && !l.startsWith("//") && !l.startsWith("/*") && !l.startsWith("*") && after >= 0 && i > after + 1) break
        }
        text.insert(after + 1, 0, (if (after >= 0 && text.getLineString(after).trim().startsWith("package ")) "\n" else "") + statement + "\n")
    }
}

/** Completion rows in the app's style: the label, then its type or container, and the kind in small print. No icons. */
class FlatCompletionAdapter(private val p: Palette, private val mono: Typeface?) : EditorCompletionAdapter() {
    override fun getItemHeight(): Int = (context.resources.displayMetrics.density * 40).toInt()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup, isCurrentCursorPosition: Boolean): View {
        val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = (resources.displayMetrics.density * 12).toInt()
            setPadding(pad, 0, pad, 0)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, itemHeight)
            addView(TextView(context).apply { typeface = mono; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(pad / 2, 0, 0, 0) })
        }
        val item = getItem(position)
        val label = row.getChildAt(0) as TextView
        val detail = row.getChildAt(1) as TextView
        label.text = item.label
        label.setTextColor(p.text.toArgb())
        val kind = (item as? PcCompletion)?.item?.kind ?: item.kind?.name?.lowercase()
        val desc = item.desc?.toString()?.takeIf { it.isNotBlank() }
        detail.text = listOfNotNull(desc, kind?.takeIf { !it.equals(desc, ignoreCase = true) }).joinToString("  ")
        detail.setTextColor(p.text3.toArgb())
        row.setBackgroundColor(if (isCurrentCursorPosition) p.c(0xff2a2a2a).toArgb() else android.graphics.Color.TRANSPARENT)
        return row
    }
}

/** Creates and styles a Sora editor for [path]. */
fun createEditor(context: Context, path: String, remote: Remote, p: Palette, textSizeSp: Float, wrap: Boolean): CodeEditor {
    EditorSupport.init(context)
    EditorSupport.applyTheme(p)
    val mono = ResourcesCompat.getFont(context, R.font.jetbrains_mono)
    return CodeEditor(context).apply {
        typefaceText = mono
        typefaceLineNumber = mono
        setTextSize(textSizeSp)
        colorScheme = EditorSupport.colors(p)
        setEditorLanguage(EditorSupport.language(path, remote))
        isLineNumberEnabled = true
        setDividerWidth(0f)
        setDividerMargin(context.resources.displayMetrics.density * 10)
        isHighlightCurrentLine = true
        isScalable = true
        isWordwrap = wrap
        props.symbolPairAutoCompletion = true
        props.autoIndent = true
        getComponent(EditorAutoCompletion::class.java).setAdapter(FlatCompletionAdapter(p, mono))
    }
}
