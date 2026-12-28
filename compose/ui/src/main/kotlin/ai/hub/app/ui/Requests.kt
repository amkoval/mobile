package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What a session asks the user. A question is answered here; a permission can only be refused here, and is allowed in the host's window. */
@Composable
internal fun RequestCard(state: AppState, session: String, request: Request, paint: Paint = Tone.YOU.paint(MaterialTheme.colorScheme)) = Surface(
    Modifier.widthIn(max = Size.reading).fillMaxWidth(), Corner.card, paint.back, MaterialTheme.colorScheme.onSurface, border = BorderStroke(1.5.dp, paint.mark),
) {
    val scope = rememberCoroutineScope()
    var busy by remember(request.id) { mutableStateOf(false) }
    var problem by remember(request.id) { mutableStateOf<Label?>(null) }
    var refusing by remember(request.id) { mutableStateOf(false) }
    var note by remember(request.id) { mutableStateOf("") }
    val answers = remember(request.id) { Answers() }
    fun act(action: String, fields: JsonObjectBuilder.() -> Unit = {}) {
        busy = true
        problem = null
        scope.launch {
            problem = state.ask(SESSIONS, action) {
                put("session", session)
                put("request", request.id)
                fields()
            }.problem
        }.invokeOnCompletion { busy = false }
    }
    Column(Modifier.padding(Space.l), Arrangement.spacedBy(Space.s)) {
        val asks = request.asks
        val here = request.route == "here"
        Text(if (asks) "Question for you" else "Asks for permission", color = paint.text, style = MaterialTheme.typography.titleSmall)
        // That of a question is the name of the tool that asks it.
        if (!asks) Text(request.title, style = MaterialTheme.typography.titleMedium)
        if (request.body.isNotEmpty()) SelectionContainer {
            Text(request.body, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace.takeIf { request.kind == "tool" })
        }
        if (asks) for (question in request.questions) Ask(question, answers, here && !busy)
        problem?.let { Note(if (it.code == "unavailable" || it.code == "use_hub") ELSEWHERE else it.label, Tone.WAIT) }
        if (refusing) OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Reason, for the agent (optional)") }, enabled = !busy, colors = fieldColours())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            val high = Modifier.heightIn(min = Size.target)
            if (!here || !asks) Button({ act("review") }, high, enabled = !busy) { Text("Review") }
            else Button({ act("reply") { putJsonObject("answers") { for ((key, answer) in answers.of(request.questions)) put(key, answer) } } }, high, enabled = !busy && answers.complete(request.questions)) { Text("Reply") }
            if (here && !refusing) OutlinedButton({ refusing = true }, high, enabled = !busy) { Text("Refuse") }
            if (here && refusing) {
                OutlinedButton({ act("deny") { if (note.isNotBlank()) put("note", note.trim()) } }, high, enabled = !busy) { Text("Refuse now") }
                TextButton({ refusing = false }, high, enabled = !busy) { Text("Cancel") }
            }
        }
    }
}

/** For what this host has no window of its own for. */
internal const val ELSEWHERE = "Answer this in the AI Hub app."

/** What the user chose and wrote for the questions of one request. */
internal class Answers {
    private val chosen = mutableStateMapOf<String, List<String>>()
    private val written = mutableStateMapOf<String, String>()

    fun chosen(question: Question, option: String) = option in chosen[question.key].orEmpty()

    fun choose(question: Question, option: String) {
        val before = chosen[question.key].orEmpty()
        chosen[question.key] = if (option in before) before - option else if (question.multiple) before + option else listOf(option)
        if (!question.multiple) written.remove(question.key)
    }

    fun written(question: Question) = written[question.key].orEmpty()

    fun write(question: Question, text: String) {
        written[question.key] = text
        if (!question.multiple && text.isNotBlank()) chosen.remove(question.key)
    }

    /** In the order of the options, whatever the order they were chosen in. */
    fun of(questions: List<Question>): Map<String, String> = questions.associate { question ->
        val own = written(question).trim().takeIf { question.freeText && it.isNotEmpty() }
        question.key to (question.options.map { it.label }.filter { chosen(question, it) } + listOfNotNull(own)).joinToString(", ")
    }.filterValues { it.isNotEmpty() }

    /** Each question that needs an answer has one. */
    fun complete(questions: List<Question>) = of(questions).let { answers -> questions.all { it.optional || it.key in answers } }
}

@Composable
private fun Ask(question: Question, answers: Answers, enabled: Boolean) = Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
    val colours = MaterialTheme.colorScheme
    Text(question.text + if (question.optional) " (optional)" else "", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
    for (option in question.options) {
        val chosen = answers.chosen(question, option.label)
        Row(
            Modifier.fillMaxWidth().clip(Corner.row).background(if (chosen) colours.primaryContainer else colours.surface)
                .border(if (chosen) 2.dp else 1.dp, if (chosen) colours.primary else colours.outline, Corner.row).toggleable(chosen, enabled, if (question.multiple) Role.Checkbox else Role.RadioButton) { answers.choose(question, option.label) }
                .heightIn(min = 52.dp).padding(vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val space = Modifier.padding(horizontal = Space.m)
            if (question.multiple) Checkbox(chosen, null, space, enabled) else RadioButton(chosen, null, space, enabled)
            Column(Modifier.weight(1f).padding(end = Space.m)) {
                Text(option.label, color = if (chosen) colours.onPrimaryContainer else colours.onSurface, style = MaterialTheme.typography.titleMedium)
                option.description?.let { Text(it, color = if (chosen) colours.onPrimaryContainer else colours.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    if (question.freeText) OutlinedTextField(
        answers.written(question), { answers.write(question, it) }, Modifier.fillMaxWidth(), enabled, label = { Text(if (question.options.isEmpty()) "Your answer" else "Something else") }, colors = fieldColours(),
    )
}

/** A field that stands out from the card it is in. */
@Composable
private fun fieldColours() = MaterialTheme.colorScheme.surface.let { OutlinedTextFieldDefaults.colors(focusedContainerColor = it, unfocusedContainerColor = it, disabledContainerColor = it) }
