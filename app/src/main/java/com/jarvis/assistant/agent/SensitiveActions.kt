package com.jarvis.assistant.agent

/** Known navigation labels and explicit spoken affirmations for app-generated confirmation prompts. */
object SensitiveActions {
    const val MANUAL = "Проверьте действие и завершите его вручную на телефоне."
    private val navigationLabels = setOf("search", "back", "home", "menu", "close", "next page", "previous page",
        "खोजें", "वापस", "मेन्यू")

    fun canNavigate(label: String, editable: Boolean): Boolean =
        (editable && !needsConfirmation(label)) || label.trim().lowercase() in navigationLabels

    private val SENSITIVE = Regex(
        """(?<![\p{L}\p{N}_])(send|sending|call|calling|dial|post|tweet|publish|share|reply|pay|payment|transfer|place order|buy now|confirm payment|confirm|continue|proceed|next|finish|complete|save changes|save|apply|delete|submit|allow|grant|enable|disable|install|uninstall|subscribe|unsubscribe|approve|accept|login|log in|sign in|sign up|register|registration|authenticate|authorize|authorization|connect|disconnect|join|follow|upload|download|checkout|purchase|withdraw|deposit|grant access|give access|start trial|agree|unlock|отправ(?:ить|ьте|лю|ляет|ка|ление|лено)|послать|позвон(?:ить|ите|ок|ю)|вызов|набрать|опубликовать|публикация|поделиться|переслать|ответить|оплатить|оплата|платеж|платёж|перевести|перевод|купить|купи|покупка|заказать|заказ|оформить|удалить|удаление|стереть|очистить|подтвердить|подтверждение|далее|продолжить|готово|завершить|сохранить|применить|разрешить|предоставить|включить|выключить|отключить|установить|принять|согласиться|согласен|согласна|согласие|войти|вход|авторизоваться|авторизация|зарегистрироваться|регистрация|подключить|подключиться|отключить|загрузить|выгрузить|скачать|присоединиться|подписаться|отписаться|подписать|пополнить|снять|списать|разблокировать|भेजें|भेजो|भुगतान|कॉल|हटाएं|मिटाएं|खरीदें|ऑर्डर|पुष्टि|अनुमति|स्वीकार)(?![\p{L}\p{N}_])""",
        RegexOption.IGNORE_CASE,
    )
    private val affirmative = setOf("yes", "yeah", "yep", "yup", "sure", "ok", "okay", "confirm", "confirmed",
        "go ahead", "yes go ahead", "yeah go ahead", "do it", "send it", "ok send it", "haan", "han", "ha",
        "theek hai", "thik hai", "kar do", "bhej do", "हाँ", "हां", "ठीक है", "कर दो", "भेज दो", "हां कर दो",
        "да", "ага", "угу", "конечно", "хорошо", "подтверждаю", "да подтверждаю", "да отправляй",
        "согласен", "согласна", "можно", "делай", "отправляй", "звони", "продолжай")

    /** True for a search box (by its id, hint or label), where Enter only searches. */
    fun isSearchField(node: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        val hint = if (android.os.Build.VERSION.SDK_INT >= 26) node.hintText?.toString().orEmpty() else ""
        val words = listOf(node.viewIdResourceName.orEmpty(), hint, node.contentDescription?.toString().orEmpty())
        return words.any { looksLikeSearch(it) }
    }

    /** "search_edit_text", "Search YouTube", "खोजें": the field searches. */
    fun looksLikeSearch(text: String): Boolean = SEARCH.containsMatchIn(text)
    private val SEARCH = Regex("""search|query|find|खोज""", RegexOption.IGNORE_CASE)

    /** True if any node in a clickable control's label chain is blank or indicates a consequential action. */
    fun needsConfirmation(labels: List<String>): Boolean =
        labels.any { it.isBlank() || SENSITIVE.containsMatchIn(it) }

    /** Switches and checkboxes are consequential even when their labels look harmless. */
    fun needsManualReview(labels: List<String>, checkable: Boolean): Boolean =
        checkable || needsConfirmation(labels)

    /** True if tapping a control with this label sends, places or deletes something. */
    fun needsConfirmation(label: String): Boolean = needsConfirmation(listOf(label))

    /** True only for a clear yes. Anything unclear, or containing a no, counts as "not confirmed". */
    fun isYes(answer: String?): Boolean {
        return answer?.trim()?.trimEnd('.', '!', '?')?.lowercase()?.replace(Regex("\\s+"), " ") in affirmative
    }
}
