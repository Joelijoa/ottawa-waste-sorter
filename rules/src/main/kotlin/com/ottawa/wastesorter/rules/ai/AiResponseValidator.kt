package com.ottawa.wastesorter.rules.ai

import com.ottawa.wastesorter.rules.Condition
import com.ottawa.wastesorter.rules.ItemComponent
import com.ottawa.wastesorter.rules.api.AiIdentification
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Vérifie chaque champ de la réponse de l'IA avant qu'elle n'atteigne le moteur de règles.
 * Une réponse hors schéma est rejetée : on ne « répare » pas une réponse douteuse.
 */
object AiResponseValidator {

    private const val MAX_NAME = 120
    private const val MAX_COMPONENTS = 8

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(rawText: String): AiIdentification {
        val trimmed = rawText.trim()
            .removePrefix("```json").removePrefix("```")
            .removeSuffix("```")
            .trim()
        // Tolère un éventuel texte autour de l'objet JSON.
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        val cleaned = if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
        val parsed = try {
            json.decodeFromString(AiIdentification.serializer(), cleaned)
        } catch (e: SerializationException) {
            throw InvalidAiResponseException("AI response does not match the schema: ${e.message?.take(120)}")
        } catch (e: IllegalArgumentException) {
            throw InvalidAiResponseException("AI response does not match the schema")
        }
        return validate(parsed)
    }

    fun validate(input: AiIdentification): AiIdentification {
        if (input.objectName.isBlank()) throw InvalidAiResponseException("objectName is empty")
        if (input.confidence.isNaN() || input.confidence < 0.0 || input.confidence > 100.0) {
            throw InvalidAiResponseException("confidence must be between 0 and 1")
        }
        // Certains modèles répondent en pourcentage (ex. 85) : on ramène à 0–1.
        val confidence = if (input.confidence > 1.0) input.confidence / 100.0 else input.confidence
        // Trop de composants : on garde les premiers plutôt que de rejeter toute la réponse.
        val ai = input.copy(
            confidence = confidence,
            components = input.components.take(MAX_COMPONENTS)
                .map { if (it.name.isBlank()) it.copy(name = input.objectName) else it },
        )

        val components = ai.components.ifEmpty {
            // Aucun composant listé : on retombe sur le matériau principal.
            listOf(
                ItemComponent(
                    name = ai.objectName,
                    material = ai.primaryMaterial,
                    condition = if (ai.visibleContamination) Condition.FOOD_RESIDUE else Condition.UNKNOWN,
                ),
            )
        }

        return ai.copy(
            objectName = ai.objectName.trim().take(MAX_NAME),
            components = components.map { it.copy(name = it.name.trim().take(MAX_NAME)) },
            clarificationNeeded = ai.clarificationNeeded?.trim()?.takeIf { it.isNotEmpty() }?.take(300),
        )
    }
}

/** L'IA a répondu, mais la réponse ne respecte pas le schéma attendu. */
class InvalidAiResponseException(message: String) : RuntimeException(message)
