package dev.pointbridge.remote.ui.learn

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.rowPress
import androidx.compose.foundation.layout.Spacer
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.explorer.EditorSupport
import dev.pointbridge.remote.ui.explorer.syntaxKind
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration

/** Syntax kinds per line: (start, end, kind) runs from the bundled TextMate grammar. */
private fun tokenize(code: String, lang: String): List<List<Triple<Int, Int, Int>>>? {
    val scope = EditorSupport.scope("x." + (if (lang == "kotlin") "kt" else lang)) ?: return null
    val grammar = GrammarRegistry.getInstance().findGrammar(scope) ?: return null
    var state: org.eclipse.tm4e.core.grammar.IStateStack? = null
    return code.split('\n').map { line ->
        val result = grammar.tokenizeLine(line, state, Duration.ofMillis(200))
        state = result.ruleStack
        result.tokens.map { t -> Triple(t.startIndex, minOf(t.endIndex, line.length), syntaxKind(t.scopes)) }
    }
}

private fun highlight(code: String, runs: List<List<Triple<Int, Int, Int>>>?, p: Palette): AnnotatedString = buildAnnotatedString {
    val lines = code.split('\n')
    lines.forEachIndexed { i, line ->
        if (i > 0) append('\n')
        val tokens = runs?.getOrNull(i)
        if (tokens == null) { append(line); return@forEachIndexed }
        var at = 0
        for ((start, end, kind) in tokens) {
            if (start > at) append(line.substring(at, start))
            if (end > start) {
                val s = start.coerceAtLeast(at)
                if (end > s) { pushStyle(SpanStyle(color = p.syntax(kind))); append(line.substring(s, end)); pop() }
            }
            at = maxOf(at, end)
        }
        if (at < line.length) append(line.substring(at))
    }
}

/** Read-only code in a lesson or solution: the editor's colours, horizontal scrolling and a copy button. */
@Composable
fun CodeBlock(code: String, lang: String, caption: String? = null, modifier: Modifier = Modifier, lineColors: List<Color?>? = null) {
    val p = pal
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val runs by produceState<List<List<Triple<Int, Int, Int>>>?>(null, code, lang) {
        value = withContext(Dispatchers.Default) {
            runCatching { EditorSupport.init(context); tokenize(code, lang) }.getOrNull()
        }
    }
    val text = remember(code, runs, p) { highlight(code, runs, p) }
    Column(modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.codePlate)) {
            val minWidth = maxWidth - 28.dp
            val lines = if (lineColors != null) code.split('\n') else null
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp)) {
                if (lines != null) {
                    // Diff rows: each line on its own tinted strip.
                    Column(Modifier.width(IntrinsicSize.Max).widthIn(min = minWidth)) {
                        val styled = text
                        var offset = 0
                        lines.forEachIndexed { i, l ->
                            val tint = lineColors!!.getOrNull(i)
                            val line = styled.subSequence(offset, offset + l.length)
                            offset += l.length + 1
                            Box(Modifier.fillMaxWidth().background(tint ?: Color.Transparent).padding(horizontal = 4.dp)) {
                                BasicText(if (l.isEmpty()) AnnotatedString(" ") else line, style = style(Size.code, family = Mono).copy(color = p.syntax(0), lineHeight = Size.code * 1.45f))
                            }
                        }
                    }
                } else {
                    BasicText(text, style = style(Size.code, family = Mono).copy(color = p.syntax(0), lineHeight = Size.code * 1.45f))
                }
            }
        }
        // Copy sits under the code, beside the caption, so it never covers a long line.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(caption.orEmpty(), Size.small, p.text3, modifier = Modifier.weight(1f).padding(start = 4.dp, top = 4.dp), maxLines = 3)
            Row(Modifier.clip(RoundedCornerShape(8.dp)).rowPress { clipboard.setText(AnnotatedString(code)) }.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_copy, p.text3, 14.dp)
                Spacer(Modifier.width(6.dp))
                Txt("Copy", Size.small, p.text3)
            }
        }
    }
}
