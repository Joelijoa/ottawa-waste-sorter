package com.ottawa.wastesorter.backend.services

import com.ottawa.wastesorter.backend.ai.ImageIdentifier
import com.ottawa.wastesorter.rules.ClassificationEngine
import com.ottawa.wastesorter.rules.Condition
import com.ottawa.wastesorter.rules.Material
import com.ottawa.wastesorter.rules.ai.IdentificationLogic
import com.ottawa.wastesorter.rules.api.IdentifyResponse

/** Orchestration côté serveur : IA → [IdentificationLogic] (partagée avec l'application). */
class IdentificationService(
    private val identifier: ImageIdentifier,
    private val engine: ClassificationEngine = ClassificationEngine(),
    private val minConfidence: Double = IdentificationLogic.DEFAULT_MIN_CONFIDENCE,
) {
    suspend fun identify(
        image: ByteArray,
        mimeType: String,
        language: String,
        manualMaterial: Material? = null,
        manualCondition: Condition? = null,
    ): IdentifyResponse = IdentificationLogic.respond(
        ai = identifier.identify(image, mimeType, language),
        engine = engine,
        minConfidence = minConfidence,
        manualMaterial = manualMaterial,
        manualCondition = manualCondition,
    )
}
