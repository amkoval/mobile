package ai.hub.app.ui

import ai.hub.app.ui.AppState.Companion.SESSIONS
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What a session asks the user. A question is answered here; a permission can only be refused here, and is allowed in the host's window. */
@Composable
internal fun RequestCard(state: AppState, session: String, request: Request) = Surface(
    Modifier.widthIn(max = 760.dp).fillMaxWidth(), RoundedCornerShape(12.dp), MaterialTheme.colorScheme.surfaceContainerHigh,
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
    Column(Modifier.padding(12.dp), Arrangement.spacedBy(8.dp)) {
        val asks = request.kind == "question" && request.questions.isNotEmpty()
        val here = request.route == "here"
        Chip(if (asks) "Question" else "Asks for permission", Tone.YOU)
        // That of a question is the name of the tool that asks it.
        if (!asks) Text(request.title, style = MaterialTheme.typography.titleMedium)
        if (request.body.isNotEmpty()) SelectionContainer {
            Text(request.body, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace.takeIf { request.kind == "tool" })
        }
        if (asks) for (question in request.questions) Ask(question, answers, here && !busy)
        problem?.let { Note(if (it.code == "unavailable" || it.code == "use_hub") ELSEWHERE else it.label, Tone.WAIT) }
        if (refusing) OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Reason, for the agent (optional)") }, enabled = !busy)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!here || !asks) Button({ act("review") }, enabled = !busy) { Text("Review") }
            else Button({ act("reply") { putJsonObject("answers") { for ((key, answer) in answers.of(request.questions)) put(key, answer) } } }, enabled = !busy && answers.complete(request.questions)) { Text("Reply") }
            if (here && !refusing) OutlinedButton({ refusing = true }, enabled = !busy) { Text("Refuse") }
            if (here && refusing) {
                OutlinedButton({ act("deny") { if (note.isNotBlank()) put("note", note.trim()) } }, enabled = !busy) { Text("Refuse now") }
                TextButton({ refusing = false }, enabled = !busy) { Text("Cancel") }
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
private fun Ask(question: Question, answers: Answers, enabled: Boolean) = Column {
    Text(question.text + if (question.optional) " (optional)" else "", style = MaterialTheme.typography.bodyLarge)
    for (option in question.options) {
        val chosen = answers.chosen(question, option.label)
        Row(
            Modifier.fillMaxWidth().toggleable(chosen, enabled, if (question.multiple) Role.Checkbox else Role.RadioButton) { answers.choose(question, option.label) }.heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val space = Modifier.padding(horizontal = 12.dp)
            if (question.multiple) Checkbox(chosen, null, space, enabled) else RadioButton(chosen, null, space, enabled)
            Column {
                Text(option.label)
                option.description?.let { Quiet(it) }
            }
        }
    }
    if (question.freeText) OutlinedTextField(
        answers.written(question), { answers.write(question, it) }, Modifier.fillMaxWidth(), enabled, label = { Text(if (question.options.isEmpty()) "Your answer" else "Something else") },
    )
}
