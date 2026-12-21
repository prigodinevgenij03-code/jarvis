package com.jarvis.assistant.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveActionsTest {
    @Test fun sendingCallingAndPayingNeedConfirmation() {
        for (label in listOf("Send", "send message", "Call", "Dial", "Post", "Reply", "Pay now", "Place order", "Delete", "  Send  ")) {
            assertTrue(label, SensitiveActions.needsConfirmation(label))
        }
    }

    @Test fun ordinaryControlsDoNot() {
        assertTrue("blank labels fail closed", SensitiveActions.needsConfirmation(""))
        for (label in listOf("Search", "Back", "Messages", "Calls", "Sender name", "Type a message", "View your location settings")) {
            assertFalse(label, SensitiveActions.needsConfirmation(label))
        }
        assertTrue("verb in a longer label is still sensitive", SensitiveActions.needsConfirmation("Button to send this message"))
        assertTrue("sensitive parent action must apply to a benign child", SensitiveActions.needsConfirmation(listOf("Account holder", "Transfer money")))
        assertTrue("unknown parent label must fail closed", SensitiveActions.needsConfirmation(listOf("John Smith", "")))
        assertFalse("ordinary child and parent labels are allowed", SensitiveActions.needsConfirmation(listOf("John Smith", "Contact details")))
        assertTrue("unlabelled switches still require manual review", SensitiveActions.needsManualReview(listOf("Notifications"), true))
        assertTrue("labelled checkboxes still require manual review", SensitiveActions.needsManualReview(listOf("Receive updates"), true))
        assertFalse("ordinary text controls remain automatable", SensitiveActions.needsManualReview(listOf("Open app"), false))
        for (label in listOf(
            "Отправить", "Отправить сообщение", "Позвонить", "Оплатить", "Подтвердить перевод",
            "Перевести деньги", "Купить", "Заказать", "Удалить", "Разрешить", "Отключить защиту",
            "Далее", "Продолжить", "Готово", "Сохранить", "Войти", "Зарегистрироваться",
            "Подключить", "Согласен", "Загрузить",
        )) assertTrue("Russian action must require confirmation: $label", SensitiveActions.needsConfirmation(label))
        for (label in listOf("Login", "Sign in", "Register", "Connect", "Save", "Upload", "Download", "Checkout", "Agree")) {
            assertTrue("Authentication/data submission must require confirmation: $label", SensitiveActions.needsConfirmation(label))
        }
        for (label in listOf("भेजें", "भुगतान", "हटाएं")) {
            assertTrue("Hindi action must require confirmation: $label", SensitiveActions.needsConfirmation(label))
        }
    }

    @Test fun onlyAClearYesConfirms() {
        for (a in listOf("yes", "Yeah go ahead", "ok send it", "haan", "theek hai", "हाँ", "हां कर दो",
            "да", "ага", "угу", "конечно", "хорошо", "подтверждаю", "да отправляй", "согласен", "согласна", "можно", "отправляй", "звони")) assertTrue(a, SensitiveActions.isYes(a))
        for (a in listOf(null, "", "no", "no don't send it", "yes no wait", "maybe", "nahi", "नहीं", "нет", "не надо", "я не уверен", "hmm let me think")) assertFalse(a.toString(), SensitiveActions.isYes(a))
    }

    @Test fun searchBoxesAreRecognised() {
        for (t in listOf("com.google.android.youtube:id/search_edit_text", "Search YouTube", "खोजें")) assertTrue(t, SensitiveActions.looksLikeSearch(t))
        for (t in listOf("com.whatsapp:id/entry", "Message", "Type a message")) assertFalse(t, SensitiveActions.looksLikeSearch(t))
    }

    @Test fun phoneControlCanSearchAndAsksBeforeSending() {
        val prompt = PhoneAgent.staticPrompt(onPhone = false, confirmSensitive = true)
        assertTrue(prompt.contains("press_enter true"))
        assertTrue(prompt.contains("use ask_user to confirm the recipient"))
        assertFalse(PhoneAgent.staticPrompt(onPhone = true, confirmSensitive = false).contains("confirm the recipient"))
    }
}
