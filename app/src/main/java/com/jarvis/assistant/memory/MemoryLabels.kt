package com.jarvis.assistant.memory

import android.content.Context
import com.jarvis.assistant.R

/**
 * Shows labels [MemoryStore] saves (task states, kinds of memory and task steps) in the app's language.
 * The database keeps them in English, so changing the phone's language never changes what is stored.
 */
object MemoryLabels {
    private val WORDS = mapOf(
        "Completed" to R.string.state_completed,
        "Failed" to R.string.state_failed_task,
        "Running" to R.string.state_running,
        "Interrupted" to R.string.state_interrupted,
        "Cancelled" to R.string.state_cancelled,
        "App name" to R.string.detail_app_name,
        "How to answer" to R.string.detail_how_to_answer,
        "Note" to R.string.detail_note,
        "Received the command." to R.string.task_step_command_received,
        "Received the answer." to R.string.task_step_answer_received,
        "The model request failed." to R.string.task_step_model_failed,
        "The model requested an unknown action." to R.string.task_step_unknown_action,
        "No answer received." to R.string.task_step_no_answer,
        "Received your answer." to R.string.task_step_user_answer_received,
        "Moved to the background." to R.string.task_step_background,
        "Requested a search in YouTube." to R.string.task_step_youtube_search,
        "Opened YouTube." to R.string.task_step_youtube_opened,
        "Found a video in the search results." to R.string.task_step_video_found,
        "Tapped the video." to R.string.task_step_video_tapped,
        "Tapped by you." to R.string.task_step_tapped_by_user,
        "Tapped text field." to R.string.task_step_tapped_field,
        "Could not focus field." to R.string.task_step_focus_failed,
        "Typed text." to R.string.task_step_text_typed,
        "Waited." to R.string.task_step_waited,
        "Swiped." to R.string.task_step_swiped,
        "Swipe failed." to R.string.task_step_swipe_failed,
        "Tap failed." to R.string.task_step_tap_failed,
        "Task stopped." to R.string.task_step_stopped,
    )
    private val ALIAS = Regex("^\"(.*)\" opens (.*)$")
    private val PHONE_CONTROL = Regex("^Started phone control with (.+)\\.$")
    private val REQUESTED_ANSWER = Regex("^Requested an answer from (.+)\\.$")
    private val UNKNOWN_ACTION = Regex("^Could not finish the (.+) step\\.$")
    private val OPENED_APP = Regex("^Opened (.+)\\.$")

    /** A stored word or task step translated; unknown text is preserved rather than hidden. */
    fun word(context: Context, text: String): String {
        WORDS[text]?.let { return context.getString(it) }
        PHONE_CONTROL.matchEntire(text)?.let { return context.getString(R.string.task_step_phone_control_started, it.groupValues[1]) }
        REQUESTED_ANSWER.matchEntire(text)?.let { return context.getString(R.string.task_step_answer_requested, it.groupValues[1]) }
        UNKNOWN_ACTION.matchEntire(text)?.let { return context.getString(R.string.task_step_action_failed, it.groupValues[1].replace('_', ' ')) }
        OPENED_APP.matchEntire(text)?.let { return context.getString(R.string.task_step_app_opened, it.groupValues[1]) }
        return text
    }

    /** "Completed · 23/11/2026 08:00" with the state translated. */
    fun detail(context: Context, item: MemoryStore.Item): String {
        val parts = item.detail.split(" · ", limit = 2)
        return (listOf(word(context, parts[0])) + parts.drop(1)).joinToString(" · ")
    }

    fun title(context: Context, item: MemoryStore.Item): String {
        if (item.kind != MemoryStore.Kind.ALIAS) return item.title
        val m = ALIAS.matchEntire(item.title) ?: return item.title
        return context.getString(R.string.alias_opens, m.groupValues[1], m.groupValues[2])
    }
}
