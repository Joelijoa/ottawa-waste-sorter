package com.ottawa.wastesorter.backend.ai

import com.ottawa.wastesorter.rules.ai.AiResponseValidator
import com.ottawa.wastesorter.rules.ai.GeminiPrompt
import com.ottawa.wastesorter.rules.ai.InvalidAiResponseException
import com.ottawa.wastesorter.rules.api.AiIdentification
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.slf4j.LoggerFactory
import java.util.Base64

/**
 * Appel REST à l'API Gemini (compréhension d'image) avec sortie JSON structurée.
 * La clé n'est jamais journalisée ; l'image n'est ni journalisée ni conservée.
 */
class GeminiClient(
    private val apiKey: String,
    private val model: String,
    private val http: HttpClient = defaultClient(),
) : ImageIdentifier {

    private val log = LoggerFactory.getLogger(GeminiClient::class.java)

    override suspend fun identify(image: ByteArray, mimeType: String, language: String): AiIdentification {
        val requestBody = GeminiPrompt.requestBody(language, mimeType, Base64.getEncoder().encodeToString(image))

        val body: JsonObject = try {
            val response = http.post(GeminiPrompt.endpoint(model)) {
                header("x-goog-api-key", apiKey)
                contentType(ContentType.Application.Json)
                setBody(requestBody)
            }
            if (!response.status.isSuccess()) {
                log.warn("Gemini request failed with HTTP {}", response.status.value)
                throw AiUnavailableException("AI service returned HTTP ${response.status.value}")
            }
            response.body<JsonObject>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: AiUnavailableException) {
            throw e
        } catch (e: Exception) {
            log.warn("Gemini request error: {}", e.javaClass.simpleName)
            throw AiUnavailableException("AI service unreachable")
        }

        val text = GeminiPrompt.extractText(body)
        if (text.isNullOrBlank()) throw InvalidAiResponseException("AI response has no content")

        return AiResponseValidator.parse(text)
    }

    companion object {
        fun defaultClient() = HttpClient(CIO) {
            install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
            install(HttpTimeout) {
                requestTimeoutMillis = 45_000
                connectTimeoutMillis = 10_000
            }
            expectSuccess = false
        }
    }
}
