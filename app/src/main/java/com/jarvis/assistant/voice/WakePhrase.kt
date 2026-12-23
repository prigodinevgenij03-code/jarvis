package com.jarvis.assistant.voice

import android.content.Context
import java.util.Locale

/** Russian-first wake phrase, encoded for the English keyword model by its spoken name "Jarvis". */
object WakePhrase {
    const val DEFAULT = "Привет, Джарвис"
    private val english = Regex("[A-Za-z]+(?: [A-Za-z]+)*")
    private val russianAliases = setOf("привет джарвис", "эй джарвис", "джарвис")

    fun normalize(text: String): String {
        val cleaned = text.trim().replace(Regex("\\s+"), " ")
        val key = cleaned.lowercase(Locale.ROOT)
            .replace(Regex("[,.;!?]"), "")
            .trim()
        return if (key in russianAliases || key == "привет jarvis" || key == "hey jarvis") DEFAULT else cleaned
    }

    fun isRussianPhrase(text: String): Boolean {
        val key = text.lowercase(Locale.ROOT)
            .replace(Regex("[,.;!?]"), "")
            .trim()
            .replace(Regex("\\s+"), " ")
        return key in russianAliases
    }

    fun isValid(text: String): Boolean {
        val cleaned = text.trim()
        if (cleaned.length !in 1..40) return false
        return english.matches(cleaned) || isRussianPhrase(cleaned)
    }

    /** Highest-scoring segmentation, as used by the model's SentencePiece unigram tokenizer.
     *
     * The bundled wake-word network is English-trained, but its JARVIS keyword already detects
     * the final spoken name in "Привет, Джарвис". Keep that Russian trigger active when an
     * optional English alias is configured.
     */
    fun keyword(context: Context, phrase: String): String {
        require(isValid(phrase))
        val scores = context.assets.open("wake-pieces.txt").bufferedReader().useLines { lines ->
            lines.associate { it.substringBefore(' ') to it.substringAfter(' ').toFloat() }
        }

        fun encode(value: String, tag: String, threshold: String): String {
            val pieces = value.uppercase(Locale.ROOT).split(' ').flatMap { word ->
                val input = "▁$word"
                val best = FloatArray(input.length + 1) { Float.NEGATIVE_INFINITY }
                val previous = IntArray(input.length + 1)
                best[0] = 0f
                for (end in 1..input.length) {
                    for (start in 0 until end) {
                        val score = scores[input.substring(start, end)] ?: continue
                        if (best[start] + score > best[end]) {
                            best[end] = best[start] + score
                            previous[end] = start
                        }
                    }
                }
                check(best.last().isFinite()) { "Wake phrase is not supported by the installed keyword vocabulary." }
                val tokens = mutableListOf<String>()
                var end = input.length
                while (end > 0) {
                    val start = previous[end]
                    tokens += input.substring(start, end)
                    end = start
                }
                tokens.asReversed()
            }
            return pieces.joinToString(" ") + " :2.0 #$threshold @$tag"
        }

        val russian = phrase.lowercase(Locale.ROOT)
            .replace(Regex("[,.;!?]"), "")
            .trim() in russianAliases
        val lines = mutableListOf(encode("Jarvis", "JARVIS", "0.15"))
        if (!russian && !phrase.equals("Jarvis", true) && !phrase.equals(DEFAULT, true)) {
            lines += encode(phrase, "CUSTOM", "0.1")
        }
        return lines.joinToString("\n")
    }
}
