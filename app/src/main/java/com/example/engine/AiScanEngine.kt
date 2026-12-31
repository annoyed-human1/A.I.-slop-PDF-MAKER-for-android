package com.example.engine

import android.graphics.Bitmap
import android.util.Log
import com.example.data.CropQuad
import com.example.data.FilterPreset
import com.example.data.NormalizedPoint
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class AiDetectedDocument(
    val id: String,
    val label: String,
    val documentType: String,
    val cropQuad: CropQuad,
    val rotationDegrees: Int,
    val recommendedFilter: FilterPreset,
    val confidence: Double,
    val selected: Boolean = true,
)

data class AiScanResult(
    val suggestedTitle: String,
    val overallAdvice: String,
    val qualityScore: Int,
    val documents: List<AiDetectedDocument>,
)

object AiScanEngine {

    private const val TAG = "AiScanEngine"
    private const val PRIMARY_TIMEOUT_MS = 25_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L
    private const val AI_IMAGE_MAX_DIM = 1024

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded",
    )

    private val pointSchema = Schema.obj(
        properties = mapOf(
            "x" to Schema.double(description = "Normalized horizontal coordinate from 0.0 (left) to 1.0 (right)"),
            "y" to Schema.double(description = "Normalized vertical coordinate from 0.0 (top) to 1.0 (bottom)"),
        ),
    )

    private val scanResultSchema = Schema.obj(
        properties = mapOf(
            "suggestedTitle" to Schema.string(
                description = "Short, clean PDF title (2-5 words) summarizing the scanned document(s)"
            ),
            "overallAdvice" to Schema.string(
                description = "Concise practical scanning feedback (1 sentence): glare, shadow, blur, cut-off edge, angle, or confirmation that it looks crisp"
            ),
            "qualityScore" to Schema.integer(
                description = "Overall scan clarity score from 1 (very poor) to 10 (publication crisp)"
            ),
            "documents" to Schema.array(
                description = "All distinct physical documents, pages, receipts, cards, or whiteboards visible in the photo (1 or more)",
                items = Schema.obj(
                    properties = mapOf(
                        "label" to Schema.string(description = "Short human label like 'Grocery Receipt', 'ID Card Front', or 'Notes Page'"),
                        "documentType" to Schema.enumeration(
                            values = listOf(
                                "RECEIPT", "ID_CARD", "NOTE", "INVOICE",
                                "BOOK_PAGE", "WHITEBOARD", "FORM", "LETTER", "OTHER",
                            ),
                            description = "Category of this physical document",
                        ),
                        "topLeft" to pointSchema,
                        "topRight" to pointSchema,
                        "bottomRight" to pointSchema,
                        "bottomLeft" to pointSchema,
                        "rotationDegrees" to Schema.integer(
                            description = "Clockwise rotation in degrees needed so text reads upright: 0, 90, 180, or 270"
                        ),
                        "recommendedFilter" to Schema.enumeration(
                            values = FilterPreset.entries.map { it.name },
                            description = "Best enhancement filter for maximum legibility",
                        ),
                        "confidence" to Schema.double(
                            description = "Detection confidence from 0.0 to 1.0"
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun scanConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = scanResultSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = scanConfig(ThinkingLevel.LOW),
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = scanConfig(ThinkingLevel.MINIMAL),
        )
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in msg }
        }
        return false
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T,
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary Gemini model timed out; falling back to gemini-3.5-flash-lite", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary Gemini model hit transient error; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    private fun downscaleForAi(source: Bitmap): Bitmap {
        val largest = max(source.width, source.height)
        if (largest <= AI_IMAGE_MAX_DIM) return source
        val scale = AI_IMAGE_MAX_DIM.toFloat() / largest.toFloat()
        val w = (source.width * scale).roundToInt().coerceAtLeast(64)
        val h = (source.height * scale).roundToInt().coerceAtLeast(64)
        return Bitmap.createScaledBitmap(source, w, h, true)
    }

    /**
     * Analyzes a captured or gallery image using Gemini multimodal vision.
     * Detects 1 or multiple physical documents in the shot with accurate 4-corner
     * polygons, upright rotation fixes, best enhancement filters, and scan quality advice.
     */
    suspend fun analyzeDocumentImage(sourceBitmap: Bitmap): AiScanResult {
        val inputBitmap = downscaleForAi(sourceBitmap)
        try {
            val prompt = content {
                image(inputBitmap)
                text(
                    """
                    You are an expert mobile document scanner AI.
                    Inspect this photo carefully and identify every distinct physical document, paper sheet, receipt, card, form, book page, or whiteboard visible.
                    For EACH distinct document:
                    1. Return its exact 4 outer corner coordinates normalized to [0.0, 1.0]:
                       - topLeft: upper-left corner of the physical paper/card itself (not the desk/background)
                       - topRight: upper-right corner
                       - bottomRight: lower-right corner
                       - bottomLeft: lower-left corner
                       Be precise — hug the actual paper edges tightly, including perspective tilt.
                       If the document fills the entire image cleanly, use 0.0 and 1.0.
                    2. Set rotationDegrees to the clockwise rotation (0, 90, 180, or 270) needed so the document's text is upright and readable.
                    3. Choose recommendedFilter:
                       - CRISP_BW for black-and-white printed text/forms/receipts
                       - MAGIC_COLOR for colorful documents, notes with highlights, IDs, or magazines
                       - WHITEBOARD for whiteboards or chalkboards
                       - AUTO_COLOR for subtle lighting cleanup on clean photos
                       - GRAYSCALE for shaded monochrome text
                       - ORIGINAL if already crisp and balanced
                    4. If there are multiple separate items on a table (for example 2 receipts or an ID card and a note), return each one as a separate item in `documents`.
                    5. Give a concise, practical `overallAdvice` sentence explaining how to improve scan quality (glare, shadows, blur, tilt) or confirming it is crisp.
                    """.trimIndent()
                )
            }

            val jsonString = runWithFallback { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    val delta = chunk.text
                    if (!delta.isNullOrEmpty()) {
                        buffer.append(delta)
                    }
                }
                buffer.toString()
            }

            if (jsonString.isBlank()) {
                error("AI scanner returned an empty response.")
            }
            return parseAiScanResult(jsonString)
        } finally {
            if (inputBitmap !== sourceBitmap) {
                inputBitmap.recycle()
            }
        }
    }

    private fun parsePoint(obj: JSONObject?, fallbackX: Float, fallbackY: Float): NormalizedPoint {
        if (obj == null) return NormalizedPoint(fallbackX, fallbackY)
        return NormalizedPoint(
            x = obj.optDouble("x", fallbackX.toDouble()).toFloat().coerceIn(0f, 1f),
            y = obj.optDouble("y", fallbackY.toDouble()).toFloat().coerceIn(0f, 1f),
        )
    }

    private fun parseAiScanResult(jsonText: String): AiScanResult {
        val root = JSONObject(jsonText)
        val suggestedTitle = root.optString("suggestedTitle", "Smart Scan").trim().ifEmpty { "Smart Scan" }
        val overallAdvice = root.optString("overallAdvice", "Looks good and ready to scan.").trim()
        val qualityScore = root.optInt("qualityScore", 7).coerceIn(1, 10)
        val docsArr = root.optJSONArray("documents")

        val docs = buildList {
            if (docsArr != null) {
                for (i in 0 until docsArr.length()) {
                    val d = docsArr.optJSONObject(i) ?: continue
                    val quad = CropQuad(
                        topLeft = parsePoint(d.optJSONObject("topLeft"), 0f, 0f),
                        topRight = parsePoint(d.optJSONObject("topRight"), 1f, 0f),
                        bottomRight = parsePoint(d.optJSONObject("bottomRight"), 1f, 1f),
                        bottomLeft = parsePoint(d.optJSONObject("bottomLeft"), 0f, 1f),
                    )
                    val rawRot = d.optInt("rotationDegrees", 0)
                    val normalizedRot = when {
                        rawRot in 45..134 -> 90
                        rawRot in 135..224 -> 180
                        rawRot in 225..314 -> 270
                        else -> 0
                    }
                    val filterName = d.optString("recommendedFilter", FilterPreset.MAGIC_COLOR.name)
                    add(
                        AiDetectedDocument(
                            id = "ai_doc_$i",
                            label = d.optString("label", "Document ${i + 1}").trim().ifEmpty { "Document ${i + 1}" },
                            documentType = d.optString("documentType", "OTHER"),
                            cropQuad = quad,
                            rotationDegrees = normalizedRot,
                            recommendedFilter = FilterPreset.fromName(filterName),
                            confidence = min(1.0, max(0.0, d.optDouble("confidence", 0.9))),
                            selected = true,
                        )
                    )
                }
            }
        }

        if (docs.isEmpty()) {
            return AiScanResult(
                suggestedTitle = suggestedTitle,
                overallAdvice = overallAdvice,
                qualityScore = qualityScore,
                documents = listOf(
                    AiDetectedDocument(
                        id = "ai_doc_0",
                        label = "Document 1",
                        documentType = "OTHER",
                        cropQuad = CropQuad.FULL,
                        rotationDegrees = 0,
                        recommendedFilter = FilterPreset.MAGIC_COLOR,
                        confidence = 0.7,
                        selected = true,
                    )
                ),
            )
        }

        return AiScanResult(
            suggestedTitle = suggestedTitle,
            overallAdvice = overallAdvice,
            qualityScore = qualityScore,
            documents = docs,
        )
    }
}
