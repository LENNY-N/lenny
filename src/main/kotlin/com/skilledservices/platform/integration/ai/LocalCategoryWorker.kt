package com.skilledservices.platform.integration.ai

import com.skilledservices.platform.marketplace.application.LocalCategorySuggestionPort
import com.skilledservices.platform.marketplace.application.LocalWorkerSuggestion
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Semaphore

@Component
class LocalCategoryWorker(
    @Value("\${platform.ai.local-category-url:}") baseUrl: String,
    private val json: ObjectMapper,
) : LocalCategorySuggestionPort {
    private val endpoint = baseUrl.takeIf { it.isNotBlank() }?.let { URI.create(it.trimEnd('/') + "/suggest") }
    val isConfigured: Boolean get() = endpoint != null
    private val client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofMillis(400))
        .version(HttpClient.Version.HTTP_1_1)
        .build()
    private val slot = Semaphore(1)

    override fun suggest(description: String, activeIds: List<UUID>): LocalWorkerSuggestion {
        val target = endpoint ?: return LocalWorkerSuggestion(reason = "model_unavailable")
        if (!slot.tryAcquire()) return LocalWorkerSuggestion(reason = "model_busy")
        try {
            val body = json.writeValueAsString(mapOf("description" to description, "activeCategoryIds" to activeIds))
            val request = HttpRequest.newBuilder(target)
                .timeout(Duration.ofMillis(1500))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
            val response = client.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return LocalWorkerSuggestion(reason = "model_unavailable")
            val result = json.readTree(response.body())
            if (result.path("status").asString() == "no_suggestion") {
                val reason = result.path("reason").asString()
                return LocalWorkerSuggestion(reason = if (reason == "category_unavailable") reason else "uncertain_or_out_of_scope")
            }
            if (result.path("status").asString() != "suggested") return LocalWorkerSuggestion(reason = "model_unavailable")
            return LocalWorkerSuggestion(categoryId = UUID.fromString(result.path("categoryId").asString()))
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return LocalWorkerSuggestion(reason = "model_unavailable")
        } catch (_: IOException) {
            return LocalWorkerSuggestion(reason = "model_unavailable")
        } catch (_: tools.jackson.core.JacksonException) {
            return LocalWorkerSuggestion(reason = "model_unavailable")
        } catch (_: IllegalArgumentException) {
            return LocalWorkerSuggestion(reason = "model_unavailable")
        } finally {
            slot.release()
        }
    }
}
