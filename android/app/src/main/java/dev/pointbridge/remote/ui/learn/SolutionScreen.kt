package dev.pointbridge.remote.ui.learn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.Solution
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

/** One line of a line diff: shared, only in the user's code, or only in the solution. */
enum class DiffKind { SAME, MINE, THEIRS }

/**
 * A line diff (longest common subsequence) between the user's code and the solution, for showing what the solution
 * does differently. Whitespace at line ends doesn't count.
 */
fun lineDiff(mine: String, theirs: String): List<Pair<DiffKind, String>> {
    val a = mine.trimEnd().split('\n')
    val b = theirs.trimEnd().split('\n')
    if (a.size * b.size > 4_000_000) return b.map { DiffKind.THEIRS to it }
    val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed())
        lcs[i][j] = if (a[i].trimEnd() == b[j].trimEnd()) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
    val out = ArrayList<Pair<DiffKind, String>>()
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        when {
            a[i].trimEnd() == b[j].trimEnd() -> { out += DiffKind.SAME to b[j]; i++; j++ }
            lcs[i + 1][j] >= lcs[i][j + 1] -> { out += DiffKind.MINE to a[i]; i++ }
            else -> { out += DiffKind.THEIRS to b[j]; j++ }
        }
    }
    while (i < a.size) out += DiffKind.MINE to a[i++]
    while (j < b.size) out += DiffKind.THEIRS to b[j++]
    return out
}

/** The exercise's solution, next to what the user wrote: lines only the solution has in green, lines only theirs in red. */
@Composable
fun SolutionScreen(nav: Nav, exerciseId: String) {
    val p = pal
    val learn = nav.learn
    val course = learn.course
    var attempt by remember { mutableIntStateOf(0) }
    val solution by produceState<LearnAnswer<Solution>?>(null, exerciseId, course?.version, attempt) {
        value = if (course == null) LearnAnswer.Failed("The course isn't loaded") else learn.repo.solution(course.version, exerciseId)
    }
    var compare by remember { mutableStateOf(true) }
    Column(Modifier.fillMaxSize()) {
        LearnHeader("Solution", null, onBack = { learn.back() })
        when (val s = solution) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
            is LearnAnswer.Failed -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Pill(s.error, maxLines = 3)
                Spacer(Modifier.height(14.dp))
                Button("Try again", icon = R.drawable.ic_refresh_cw) { attempt++ }
            }
            is LearnAnswer.Ok -> {
                val mine = learn.localDraft(exerciseId)?.second ?: learn.progress?.exercises?.get(exerciseId)?.files.orEmpty()
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (mine.isNotEmpty()) Segmented(listOf("Compare with mine", "Solution only"), if (compare) 0 else 1, height = 38.dp) { compare = it == 0 }
                    s.value.files.forEach { f ->
                        if (s.value.files.size > 1) Txt(f.name, Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp))
                        val yours = mine.firstOrNull { it.name == f.name }?.code
                        if (compare && yours != null) {
                            val diff = remember(yours, f.code) { lineDiff(yours, f.code) }
                            CodeBlock(diff.joinToString("\n") { it.second }, "java", lineColors = diff.map {
                                when (it.first) { DiffKind.SAME -> null; DiffKind.MINE -> p.red.copy(alpha = .14f); DiffKind.THEIRS -> p.green.copy(alpha = .14f) }
                            })
                        } else CodeBlock(f.code, "java")
                    }
                    if (compare && mine.isNotEmpty()) Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt("Green: in the solution", Size.small, p.green)
                        Spacer(Modifier.width(16.dp))
                        Txt("Red: only in yours", Size.small, p.red)
                    }
                    if (s.value.explanation.isNotBlank()) {
                        Txt("Why it works", Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp, top = 4.dp))
                        Markdown(s.value.explanation, Modifier.padding(horizontal = 4.dp))
                    }
                    Button("Back to my code", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY) { learn.back() }
                    Spacer(Modifier.navigationBarsPadding())
                }
            }
        }
    }
}

