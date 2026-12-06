package com.ottawa.wastesorter.core.network

import com.ottawa.wastesorter.domain.model.IdentifyError
import com.ottawa.wastesorter.domain.model.IdentifyException
import com.ottawa.wastesorter.rules.ai.AiResponseValidator
import com.ottawa.wastesorter.rules.ai.GeminiPrompt
import com.ottawa.wastesorter.rules.ai.InvalidAiResponseException
import com.ottawa.wastesorter.rules.api.AiIdentification
import kotlinx.coroutines.Dispatchers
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
 *
 * Google retire régulièrement des modèles : on essaie [candidates] dans l'ordre et on retient
 * le premier qui répond, pour les photos suivantes.
 */
class GeminiDirectClient(
    private val candidates: List<String> = GeminiPrompt.CANDIDATE_MODELS,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** Dernier modèle qui a fonctionné (essayé en premier la fois suivante). */
    @Volatile
    private var workingModel: String? = null

    suspend fun identify(apiKey: String, jpeg: ByteArray, language: String): AiIdentification = withContext(Dispatchers.IO) {
        val body = GeminiPrompt.requestBody(language, "image/jpeg", Base64.getEncoder().encodeToString(jpeg)).toString()
        val order = (listOfNotNull(workingModel) + candidates).distinct()
        var quota: IdentifyException? = null
        var other: IdentifyException? = null
        for (model in order) {
            try {
                val result = identifyOnce(apiKey, model, body)
                workingModel = model
                return@withContext result
            } catch (e: IdentifyException) {
                when (e.error) {
                    // Problème de clé ou de réseau : inutile d'essayer un autre modèle.
                    IdentifyError.InvalidKey, IdentifyError.Network -> throw e
                    // Chaque modèle a son propre quota gratuit : on tente le suivant.
                    IdentifyError.QuotaExceeded -> if (quota == null) quota = e
                    // Modèle retiré, sans niveau gratuit, surchargé ou réponse non conforme.
                    // On garde de préférence une erreur plus parlante qu'un simple « modèle introuvable ».
                    else -> if (other == null || other.isModelMissing()) other = e
                }
                if (workingModel == model) workingModel = null
            }
        }
        throw quota ?: other ?: IdentifyException(IdentifyError.AiUnavailable)
    }

    private fun identifyOnce(apiKey: String, model: String, body: String): AiIdentification {
        val request = Request.Builder()
            .url(GeminiPrompt.endpoint(model))
            .header("x-goog-api-key", apiKey)
            .post(body.toRequestBody(JSON))
            .build()
        val text = execute(request, model)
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

    /** Requête légère (liste des modèles) : valide la clé sans analyser d'image ni consommer de quota d'analyse. */
    suspend fun checkKey(apiKey: String) = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url("${GeminiPrompt.BASE_URL}/models?pageSize=1")
            .header("x-goog-api-key", apiKey)
            .get()
            .build()
        execute(request, null)
        Unit
    }

    private fun execute(request: Request, model: String?): String {
        val response = try {
            http.newCall(request).execute()
        } catch (e: IOException) {
            throw IdentifyException(IdentifyError.Network, e.javaClass.simpleName)
        }
        response.use {
            val text = it.body?.string().orEmpty()
            if (it.isSuccessful) return text
            val prefix = model?.let { m -> "$m: " }.orEmpty()
            throw IdentifyException(errorFor(it.code, text), "${prefix}HTTP ${it.code} ${googleMessage(text)}".trim())
        }
    }

    companion object {
        private val JSON = "application/json".toMediaType()

        private fun IdentifyException.isModelMissing() = detail?.contains("HTTP 404") == true

        /** Message d'erreur renvoyé par Google (ne contient jamais la clé). */
        internal fun googleMessage(body: String): String =
            Regex("\"message\"\\s*:\\s*\"([^\"]{0,160})").find(body)?.groupValues?.get(1).orEmpty()

        /** Traduit les erreurs HTTP de Google en messages utiles. */
        internal fun errorFor(code: Int, body: String): IdentifyError = when {
            // « limit: 0 » : ce modèle n'a pas de niveau gratuit → on passe au suivant.
            code == 429 && body.contains("limit: 0") -> IdentifyError.AiUnavailable
            code == 429 -> IdentifyError.QuotaExceeded
            code == 400 && (body.contains("API_KEY_INVALID") || body.contains("API key not valid")) -> IdentifyError.InvalidKey
            code == 401 -> IdentifyError.InvalidKey
            code == 403 && (body.contains("API_KEY") || body.contains("SERVICE_DISABLED")) -> IdentifyError.InvalidKey
            // 400 (paramètre refusé par ce modèle), 403 (modèle non autorisé), 404 (retiré), 5xx (surcharge).
            else -> IdentifyError.AiUnavailable
        }
    }
}
