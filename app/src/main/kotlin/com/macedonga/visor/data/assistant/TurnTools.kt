package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.ExposedTool
import com.macedonga.visor.data.assistant.mcp.Toolbox
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.ActionKind
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.wholeNumbers
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Why a photo was refused before the glasses were asked: the wearer has not turned on Voice photos. */
const val VOICE_PHOTOS_OFF = "turn on Voice photos in Meta AI settings before taking photos"

/**
 * What one answer may use and what it did with it; [photo] is the glasses' JPEG that came with the question, [canEnd]
 * whether the model may end the conversation.
 */
internal class Turn(
    val box: Toolbox,
    var photo: ByteArray? = null,
    val glasses: GlassesToolbox? = null,
    val canEnd: Boolean = false,
    val capturePhoto: (suspend () -> ByteArray?)? = null,
    val cameraAction: (suspend (CameraAction) -> Boolean)? = null,
    val apps: List<AppTool> = emptyList(),
) {
    val remembered = ArrayList<String>()
    val actions = ArrayList<ToolAction>()

    // Apps' tools by the name the model sees, which [TurnTools.specs] gives them.
    val appNames = HashMap<String, AppTool>()
    var ends = false
    var cameraRequested = false

    // A tool ran: asking again would run it twice.
    var toolsRan = false
}

/** Every tool a turn offers the model, in the order it sees them, and the one place a call of the model's runs. */
internal class TurnTools(
    private val memory: WearerMemory,
    private val hub: DefaultMcpRepository,
    private val phoneTools: PhoneTools,
    private val handsetTools: HandsetTools,
) {
    /** A tool run for the model: remember or forget, or one of the person's servers'. What it is told back. */
    suspend fun run(name: String, arguments: JsonObject, turn: Turn): ToolResult {
        turn.toolsRan = true
        val input = arguments.wholeNumbers() as JsonObject
        val cameraAction = CameraAction.entries.firstOrNull { it.tool == name }
        if (name == PHOTO_TOOL || cameraAction != null) {
            val result = if (turn.cameraRequested) ToolResult(
                "a camera request was already made for this question; use that result",
                true
            ) else {
                turn.cameraRequested = true
                try {
                    if (cameraAction != null) {
                        val perform =
                            checkNotNull(turn.cameraAction) { "camera commands are not available for this question" }
                        if (perform(cameraAction)) ToolResult(
                            "the glasses confirmed ${cameraAction.confirmed}; do not describe the scene",
                            false
                        )
                        else ToolResult(
                            "the glasses did not confirm ${cameraAction.title}; do not report success",
                            true
                        )
                    } else {
                        val capture =
                            checkNotNull(turn.capturePhoto) { "the glasses camera is not available for this question" }
                        turn.photo = capture()
                        if (turn.photo == null) ToolResult(
                            "no photo arrived from the glasses; do not guess what the wearer sees",
                            true
                        )
                        else ToolResult("the glasses photo is attached", false)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    ToolResult(
                        error.message ?: "the glasses could not complete the camera request",
                        true
                    )
                }
            }
            if (cameraAction != null) turn.actions += ToolAction(
                "Glasses",
                cameraAction.title,
                !result.isError,
                kind = ActionKind.Camera(cameraAction)
            )
            return result
        }
        if (turn.canEnd && name == END_TOOL) {
            turn.ends = true
            return ToolResult("the glasses stop listening after your answer", false)
        }
        memory.run(name, input, turn.remembered)?.let { return it }
        (phoneTools.run(name, input) ?: handsetTools.run(name, input))?.let { run ->
            run.action?.let(turn.actions::add)
            return run.result
        }
        val glasses = turn.glasses
        if (glasses != null) glasses.tools.find { it.short == name }
            ?.let { return glasses.call(it.full, input) }
        turn.box.find(name)?.let { tool ->
            val run = hub.call(tool, input, turn.photo)
            run.action?.let(turn.actions::add)
            return run.result
        }
        val app = turn.appNames[name] ?: return ToolResult("unknown tool", true)
        val result = app.run(input)
        turn.actions += ToolAction(app.app, app.name, !result.isError)
        return result
    }

    /** The camera actions the model may take: with the camera off, only a stop. */
    fun cameraTools(c: AssistantConfig) =
        CameraAction.entries.filter { c.vision || it == CameraAction.STOP_RECORDING }

    /** Every tool [turn] offers the model, as name, help and input schema, in the order it sees them. */
    fun specs(c: AssistantConfig, turn: Turn): List<ToolSpec> = buildList {
        addAll(memory.tools)
        if (turn.canEnd) add(ToolSpec(END_TOOL, END_HELP, NO_INPUT))
        if (turn.capturePhoto != null) add(ToolSpec(PHOTO_TOOL, PHOTO_HELP, NO_INPUT))
        if (turn.cameraAction != null) cameraTools(c).forEach {
            add(
                ToolSpec(
                    it.tool,
                    it.help,
                    NO_INPUT
                )
            )
        }
        addAll(phoneTools.tools)
        addAll(handsetTools.tools)
        turn.box.tools.forEach { add(ToolSpec(it.name, it.help(), it.tool.schema)) }
        turn.glasses?.tools?.forEach { add(ToolSpec(it.short, it.help, it.schema)) }
        // Apps' tools come last; one named like a tool above gets a "_" more, as two apps' tools do.
        val taken = mapTo(HashSet()) { it.name }
        turn.apps.forEach { app ->
            val name = generateSequence(app.name) { it + "_" }.first(taken::add)
            turn.appNames[name] = app
            add(ToolSpec(name, app.help, app.schema))
        }
    }

    /** A server's tool, described for the model with where it comes from. */
    private fun ExposedTool.help(): String =
        ("[${server.name}] " + (if (tool.title.isNotEmpty()) "${tool.title}. " else "") + tool.description).take(
            MAX_TOOL_HELP
        )

    companion object {
        const val END_TOOL = "end_conversation"
        const val PHOTO_TOOL = "look_at_view"
        private const val MAX_TOOL_HELP = 1_024
        private const val PHOTO_HELP =
            "Look at what the wearer sees through the glasses. Use it when their question " +
                    "needs the current view, such as identifying something, reading text or describing their surroundings. " +
                    "Do not use it for general knowledge or a request just to take a photo. The result includes the image; answer from it. " +
                    "For a photo to keep, use take_photo instead. At most one camera request per question."
        private const val END_HELP =
            "After each answer the glasses keep listening for another question. Call this when the wearer is " +
                    "done: they say no, that's all, thanks, stop or goodbye, or they turn down what you offered. The glasses then " +
                    "stop listening after this answer. Still answer, in a few words."
        private val NO_INPUT = InputSchema.of()
    }
}
