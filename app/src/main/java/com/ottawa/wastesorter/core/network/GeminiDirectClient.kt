package com.ottawa.wastesorter.core.network

import com.ottawa.wastesorter.domain.model.IdentifyError
import com.ottawa.wastesorter.domain.model.IdentifyException
import com.ottawa.wastesorter.rules.ai.AiResponseValidator
import com.ottawa.wastesorter.rules.ai.GeminiPrompt
import com.ottawa.wastesorter.rules.ai.InvalidAiResponseException
import com.ottawa.wastesorter.rules.api.AiIdentification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Mode « sans serveur » : l'application appelle directement l'API Gemini avec la clé de l'utilisateur.
 * Même consigne, même schéma et même validation que le backend (module :rules).
 * La clé n'est envoyée qu'à Google, dans un en-tête (jamais dans l'URL), et n'est jamais journalisée.
 */
class GeminiDirectClient(
    private val model: String = GeminiPrompt.DEFAULT_MODEL,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * Gemini est parfois surchargé (503) : on réessaie, puis on bascule sur un modèle de secours.
     * Les erreurs de clé ou de quota sont remontées tout de suite.
     */
    suspend fun identify(apiKey: String, jpeg: ByteArray, language: String): AiIdentification = withContext(Dispatchers.IO) {
        val body = GeminiPrompt.requestBody(language, "image/jpeg", Base64.getEncoder().encodeToString(jpeg)).toString()
        var last: IdentifyException? = null
        for ((attempt, m) in listOf(model, model, FALLBACK_MODEL).withIndex()) {
            if (attempt > 0) delay(800L * attempt)
            try {
                return@withContext identifyOnce(apiKey, m, body)
            } catch (e: IdentifyException) {
                if (e.error != IdentifyError.AiUnavailable) throw e
                last = e
            }
        }
        throw last ?: IdentifyException(IdentifyError.AiUnavailable)
    }

    private fun identifyOnce(apiKey: String, model: String, body: String): AiIdentification {
        val request = Request.Builder()
            .url(GeminiPrompt.endpoint(model))
            .header("x-goog-api-key", apiKey)
            .post(body.toRequestBody(JSON))
            .build()
        val text = execute(request)
        return try {
            val parsed = json.parseToJsonElement(text) as? JsonObject
                ?: throw IdentifyException(IdentifyError.AiUnavailable, "$model: réponse illisible")
            val answer = GeminiPrompt.extractText(parsed)
                ?: throw IdentifyException(IdentifyError.AiUnavailable, "$model: aucune réponse (${GeminiPrompt.finishReason(parsed) ?: "?"})")
            AiResponseValidator.parse(answer)
        } catch (e: InvalidAiResponseException) {
            throw IdentifyException(IdentifyError.AiUnavailable, "$model: ${e.message}")
        } catch (e: SerializationException) {
            throw IdentifyException(IdentifyError.AiUnavailable, "$model: JSON invalide")
        }
    }

    /** Requête légère (fiche du modèle) : valide la clé sans analyser d'image ni consommer de quota d'analyse. */
    suspend fun checkKey(apiKey: String) = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${GeminiPrompt.BASE_URL}/models/$model")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        execute(request)
        Unit
    }

    private fun execute(request: Request): String {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw IdentifyException(IdentifyError.Network, e.javaClass.simpleName)
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (it.isSuccessful) return text
            throw IdentifyException(errorFor(it.code, text), "HTTP ${it.code} ${googleMessage(text)}".trim())
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        /** Modèle de secours, plus léger, si le modèle principal est surchargé ou indisponible. */
        const val FALLBACK_MODEL = "gemini-2.5-flash-lite"

        /** Message d'erreur renvoyé par Google (ne contient jamais la clé). */
        internal fun googleMessage(body: String): String =
            Regex("\"message\"\\s*:\\s*\"([^\"]{0,160})").find(body)?.groupValues?.get(1).orEmpty()

        /** Traduit les erreurs HTTP de Google en messages utiles. */
        internal fun errorFor(code: Int, body: String): IdentifyError = when {
            code == 429 -> IdentifyError.QuotaExceeded
            code == 400 && (body.contains("API_KEY_INVALID") || body.contains("API key not valid")) -> IdentifyError.InvalidKey
            code == 401 || code == 403 -> IdentifyError.InvalidKey
            code == 400 -> IdentifyError.InvalidImage
            else -> IdentifyError.AiUnavailable
        }
    }
}
