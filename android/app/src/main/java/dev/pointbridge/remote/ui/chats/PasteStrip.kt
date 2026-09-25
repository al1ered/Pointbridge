package dev.pointbridge.remote.ui.chats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Pastes
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

/**
 * The long pastes folded in this chat's composer, one row each above the text: how big it is, how it starts, and the
 * ways out of it — open it into the message, or drop it. The placeholder itself sits in the text, drawn as a chip.
 */
@Composable
fun PasteStrip(nav: Nav, key: String) {
    val p = pal
    val pastes = nav.pastes(key)
    val draft = nav.drafts[key].orEmpty()
    val folded = pastes.chunks(draft)
    if (folded.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (chunk in folded) {
            var open by remember(chunk.id) { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.c(0xff1f2836))) {
                Row(
                    Modifier.fillMaxWidth().pressable(pressedScale = .99f) { open = !open }.padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(R.drawable.ic_clipboard_paste, p.c(0xffbed4f2), 15.dp)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Txt("Pasted " + Pastes.label(chunk), Size.secondary, p.c(0xffbed4f2), FontWeight.Medium)
                        Txt(Pastes.meta(chunk), Size.tiny, p.text3)
                    }
                    if (!chunk.attached && chunk.chars <= Pastes.UNFOLD_CHARS) {
                        Box(
                            Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).pressable(pressedScale = .9f) {
                                val span = pastes.span(nav.drafts[key].orEmpty(), chunk.id) ?: return@pressable
                                val text = nav.drafts[key].orEmpty()
                                nav.drafts[key] = text.substring(0, span.first) + chunk.text + text.substring(span.second)
                            },
                            contentAlignment = Alignment.Center,
                        ) { Icon(R.drawable.ic_maximize, p.text3, 15.dp) }
                    }
                    Box(
                        Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).pressable(pressedScale = .9f) {
                            val text = nav.drafts[key].orEmpty()
                            val span = pastes.span(text, chunk.id)
                            if (span != null) nav.drafts[key] = text.substring(0, span.first) + text.substring(span.second)
                        },
                        contentAlignment = Alignment.Center,
                    ) { Icon(R.drawable.ic_x, p.text3, 15.dp) }
                }
                AnimatedVisibility(open) {
                    Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                        for (line in Pastes.preview(chunk)) Txt(line, Size.tiny, p.text2, family = Mono, maxLines = 1)
                        val rest = chunk.lines - Pastes.PREVIEW_LINES
                        if (rest > 0) Txt("…and $rest more lines", Size.tiny, p.text4)
                    }
                }
            }
        }
    }
}

/** Draws the placeholders in the composer as chips, without changing a character of the text under them. */
class PasteChips(private val plate: androidx.compose.ui.graphics.Color, private val ink: androidx.compose.ui.graphics.Color, private val spans: List<Pair<Int, Int>>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val styled = AnnotatedString.Builder(text.text)
        for (span in spans) {
            if (span.second > text.text.length) continue
            styled.addStyle(SpanStyle(color = ink, background = plate, fontWeight = FontWeight.Medium), span.first, span.second)
        }
        return TransformedText(styled.toAnnotatedString(), OffsetMapping.Identity)
    }
}
