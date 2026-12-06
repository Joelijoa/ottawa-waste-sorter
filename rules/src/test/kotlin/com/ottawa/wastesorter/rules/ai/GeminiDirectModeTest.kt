package com.ottawa.wastesorter.rules.ai

import com.ottawa.wastesorter.rules.Condition
import com.ottawa.wastesorter.rules.Destination
import com.ottawa.wastesorter.rules.ItemComponent
import com.ottawa.wastesorter.rules.Material
import com.ottawa.wastesorter.rules.ObjectType
import com.ottawa.wastesorter.rules.api.AiIdentification
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Logique partagée utilisée par l'appli en mode « clé Gemini » (sans serveur) et par le backend. */
class GeminiDirectModeTest {

    private val can = AiIdentification(
        objectName = "Soda can",
        objectType = ObjectType.BEVERAGE_PACKAGING,
        primaryMaterial = Material.METAL,
        components = listOf(ItemComponent("can", Material.METAL, Condition.CLEAN_EMPTY)),
        visibleContamination = false,
        confidence = 0.92,
    )

    @Test
    fun requestBodyContainsImageSchemaAndJsonMime() {
        val body = GeminiPrompt.requestBody("fr", "image/jpeg", "QUJD")
        val parts = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertEquals(2, parts.size)
        val inline = parts[1].jsonObject["inlineData"]!!.jsonObject
        assertEquals("image/jpeg", inline["mimeType"]!!.jsonPrimitive.content)
        assertEquals("QUJD", inline["data"]!!.jsonPrimitive.content)
        val config = body["generationConfig"]!!.jsonObject
        assertEquals("application/json", config["responseMimeType"]!!.jsonPrimitive.content)
        assertNotNull(config["responseSchema"])
        assertTrue(GeminiPrompt.endpoint().endsWith("/models/gemini-2.5-flash:generateContent"))
    }

    @Test
    fun extractTextJoinsPartsAndHandlesEmptyResponses() {
        val response = buildJsonObject {
            put("candidates", buildJsonArray {
                add(buildJsonObject {
                    put("content", buildJsonObject {
                        put("parts", buildJsonArray {
                            add(buildJsonObject { put("text", "{\"a\":") })
                            add(buildJsonObject { put("text", "1}") })
                        })
                    })
                })
            })
        }
        assertEquals("{\"a\":1}", GeminiPrompt.extractText(response))
        assertNull(GeminiPrompt.extractText(JsonObject(emptyMap())))
        assertNull(GeminiPrompt.extractText(buildJsonObject { put("candidates", "oops") }))
    }

    @Test
    fun geminiAnswerIsParsedAndClassifiedByTheRulesEngine() {
        val raw = Json.encodeToString(AiIdentification.serializer(), can)
        val response = IdentificationLogic.respond(AiResponseValidator.parse(raw))
        assertFalse(response.needsUserInput)
        assertEquals(Destination.BLUE_BIN, response.classification.components.first().destination)
    }

    @Test
    fun lowConfidenceAsksTheUserUnlessMaterialIsGivenManually() {
        val unsure = can.copy(confidence = 0.3)
        assertTrue(IdentificationLogic.respond(unsure).needsUserInput)
        val manual = IdentificationLogic.respond(unsure, manualMaterial = Material.METAL)
        assertFalse(manual.needsUserInput)
    }
}
