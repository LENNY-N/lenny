package com.skilledservices.platform.marketplace

import com.skilledservices.platform.integration.ai.LocalCategoryWorker
import com.skilledservices.platform.integration.ai.SpringAiCategorySuggestionAdapter
import com.skilledservices.platform.marketplace.api.CategorySuggestionController
import com.skilledservices.platform.marketplace.api.CategorySuggestionRequest
import com.skilledservices.platform.marketplace.api.LocalCategorySuggestionController
import com.skilledservices.platform.marketplace.application.LocalCategorySuggestionService
import com.skilledservices.platform.marketplace.application.CategorySuggestionService
import com.skilledservices.platform.marketplace.domain.AiSuggestionInvalidException
import com.skilledservices.platform.marketplace.domain.ServiceCategory
import com.skilledservices.platform.marketplace.domain.ServiceCategoryStore
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.ai.chat.model.ChatModel
import org.springframework.beans.factory.support.DefaultListableBeanFactory
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class LocalCategorySuggestionTest {
    @Test
    fun `passes Amharic and active ids through the worker and preserves manual fallback`() {
        val json = JsonMapper.builder().build()
        val plumbing = UUID.fromString("10000000-0000-4000-8000-000000000001")
        val description = "ከሲንኩ በታች ባለው የውሃ ቧንቧ ላይ ውሃ ይፈሳል"
        val store = mock(ServiceCategoryStore::class.java)
        `when`(store.findAll()).thenReturn(listOf(
            ServiceCategory(plumbing, null, "Plumbing", "የቧንቧ ሥራ", null, true, Instant.EPOCH, Instant.EPOCH),
            ServiceCategory(UUID.randomUUID(), null, "Inactive", "", null, false, Instant.EPOCH, Instant.EPOCH),
        ))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/suggest") { exchange ->
            val request = json.readTree(exchange.requestBody)
            val matches = request.path("description").asString() == description &&
                request.path("activeCategoryIds").size() == 1 &&
                request.path("activeCategoryIds").get(0).asString() == plumbing.toString()
            val body = if (matches) """{"status":"suggested","categoryId":"$plumbing"}""" else
                """{"status":"no_suggestion","reason":"uncertain_or_out_of_scope"}"""
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        val worker = LocalCategoryWorker("http://127.0.0.1:${server.address.port}", json)
        val controller = LocalCategorySuggestionController(LocalCategorySuggestionService(store, worker))
        val chatModels = DefaultListableBeanFactory().getBeanProvider(ChatModel::class.java)
        val legacy = CategorySuggestionController(CategorySuggestionService(store, SpringAiCategorySuggestionAdapter(chatModels, json, worker)))
        try {
            val result = controller.suggest(CategorySuggestionRequest(description))
            assertEquals("suggested", result.status)
            assertEquals(plumbing, result.suggestedCategoryId)
            assertEquals("የቧንቧ ሥራ", result.name?.am)
            val fallback = controller.suggest(CategorySuggestionRequest("I need someone to come tomorrow"))
            assertEquals("no_suggestion", fallback.status)
            assertEquals("uncertain_or_out_of_scope", fallback.reason)
            assertNull(fallback.suggestedCategoryId)
            val legacyResult = legacy.suggest(CategorySuggestionRequest(description))
            assertEquals(plumbing, legacyResult.suggestedCategoryId)
            assertEquals("የቧንቧ ሥራ", legacyResult.name.am)
            assertFailsWith<AiSuggestionInvalidException> {
                legacy.suggest(CategorySuggestionRequest("I need someone to come tomorrow"))
            }
        } finally {
            server.stop(0)
        }
        val outage = LocalCategorySuggestionController(LocalCategorySuggestionService(store, LocalCategoryWorker("", json)))
        assertEquals("model_unavailable", outage.suggest(CategorySuggestionRequest(description)).reason)
    }
}
