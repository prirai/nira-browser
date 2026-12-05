package com.prirai.android.nira.ai

import java.net.URLEncoder

/** A web chatbot that Nira can open with a prompt. [urlTemplate] is null when the site cannot take a prompt via URL. */
data class AiProvider(val id: String, val name: String, val home: String, val urlTemplate: String?) {
    fun urlFor(prompt: String): String =
        urlTemplate?.plus(URLEncoder.encode(prompt, "UTF-8")) ?: home
}

object AiProviders {
    val all = listOf(
        AiProvider("chatgpt", "ChatGPT", "https://chatgpt.com/", "https://chatgpt.com/?q="),
        AiProvider("claude", "Claude", "https://claude.ai/new", "https://claude.ai/new?q="),
        AiProvider("gemini", "Gemini", "https://gemini.google.com/app", null),
        AiProvider("copilot", "Copilot", "https://copilot.microsoft.com/", "https://copilot.microsoft.com/?q="),
        AiProvider("mistral", "Le Chat", "https://chat.mistral.ai/chat", "https://chat.mistral.ai/chat?q="),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id } ?: all.first()
}
