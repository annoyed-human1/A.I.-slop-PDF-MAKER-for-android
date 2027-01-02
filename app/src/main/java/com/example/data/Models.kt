package com.example.data

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class FilterPreset(val displayName: String) {
    ORIGINAL("Original"),
    AUTO_COLOR("Auto Color"),
    MAGIC_COLOR("Magic Color"),
    CRISP_BW("Crisp B&W"),
    GRAYSCALE("Grayscale"),
    WHITEBOARD("Whiteboard");

    companion object {
        fun fromName(name: String): FilterPreset =
            entries.firstOrNull { it.name == name } ?: ORIGINAL
    }
}

enum class EditorTool(val label: String, val description: String) {
    ADD_PAGE("Add Page", "Insert at start, middle, or end"),
    ADD_TEXT("Text", "Instagram-style draggable text"),
    FILTER("Filter", "Adobe-style document enhancement"),
    RESIZE("Resize", "Crop & 4-corner perspective"),
    RETAKE("Retake", "Replace current page shot"),
    ROTATE("Rotate", "Rotate page 90° clockwise"),
    MARKUP("Mark Up", "Freehand drawing & shapes"),
    REORDER("Reorder", "Drag-and-drop page grid"),
    DELETE("Delete", "Remove current page with undo"),
}

enum class InsertPosition {
    START,
    BEFORE_CURRENT,
    AFTER_CURRENT,
    END,
}

enum class TextFontStyle(val label: String) {
    SANS("Sans"),
    SERIF("Serif"),
    MONO("Mono"),
    DISPLAY("Bold");

    companion object {
        fun fromName(name: String): TextFontStyle =
            entries.firstOrNull { it.name == name } ?: SANS
    }
}

enum class TextBgStyle(val label: String) {
    NONE("Clear"),
    SOLID("Solid"),
    TRANSLUCENT("Glass"),
    OUTLINE("Outline");

    companion object {
        fun fromName(name: String): TextBgStyle =
            entries.firstOrNull { it.name == name } ?: SOLID
    }
}

enum class TextAlignMode {
    LEFT,
    CENTER,
    RIGHT;

    companion object {
        fun fromName(name: String): TextAlignMode =
            entries.firstOrNull { it.name == name } ?: CENTER
    }
}

enum class MarkupTool(val label: String) {
    PEN("Pen"),
    HIGHLIGHTER("Highlight"),
    LINE("Line"),
    ARROW("Arrow"),
    RECT("Box"),
    CIRCLE("Circle"),
    ERASER("Eraser"),
}

enum class PageSizeOption(val label: String) {
    FIT("Fit Image"),
    A4("A4"),
    LETTER("Letter"),
}

enum class ExportQuality(val label: String, val maxDim: Int, val jpegQuality: Int) {
    BALANCED("Balanced", 1600, 82),
    HIGH("High", 2400, 92),
}

enum class CameraScanMode(val label: String) {
    AUTO_CAPTURE("Auto Scan"),
    EDGE_GUIDE("Edge Detect"),
    MANUAL("Manual"),
}

enum class ScanEngineMode(
    val label: String,
    val engineName: String,
    val autoDewarp: Boolean = false,
) {
    DOCUMENTS(
        label = "Document",
        engineName = "DocAligner AI",
    ),
    BOOK(
        label = "Book",
        engineName = "DocAligner + Dewarp",
        autoDewarp = true,
    ),
    EDGES(
        label = "Sharp Edge",
        engineName = "OpenCV",
    ),
    MANUAL(
        label = "Manual",
        engineName = "Manual",
    ),
}

enum class CameraAspectRatio(
    val label: String,
    val portraitRatio: Float, // width / height in portrait, 0f = fill full screen
) {
    RATIO_4_3("4:3", 3f / 4f),
    RATIO_16_9("16:9", 9f / 16f),
    RATIO_1_1("1:1", 1f),
    FULL("Full", 0f),
}

enum class HomeLayoutMode(val label: String) {
    BLOCKS("Blocks"),
    LIST("List"),
}

enum class HomeCardSize(val label: String, val gridMinDp: Int, val listThumbDp: Int) {
    COMPACT("Small", 112, 52),
    MEDIUM("Medium", 156, 68),
    LARGE("Large", 240, 92),
}

@Immutable
data class HomeLayoutConfig(
    val mode: HomeLayoutMode = HomeLayoutMode.BLOCKS,
    val size: HomeCardSize = HomeCardSize.MEDIUM,
    val showDate: Boolean = true,
    val showPageCount: Boolean = true,
)

enum class PageNumberPosition(val label: String) {
    TOP_LEFT("Top Left"),
    TOP_CENTER("Top Center"),
    TOP_RIGHT("Top Right"),
    BOTTOM_LEFT("Bottom Left"),
    BOTTOM_CENTER("Bottom Center"),
    BOTTOM_RIGHT("Bottom Right");

    companion object {
        fun fromName(name: String): PageNumberPosition =
            entries.firstOrNull { it.name == name } ?: BOTTOM_RIGHT
    }
}

enum class PageNumberFormat(val label: String) {
    NUMBER_ONLY("1"),
    X_OF_Y("1 / N"),
    PAGE_X("Page 1"),
    PAGE_X_OF_Y("Page 1 of N");

    fun format(pageNum: Int, totalCount: Int): String = when (this) {
        NUMBER_ONLY -> "$pageNum"
        X_OF_Y -> "$pageNum / $totalCount"
        PAGE_X -> "Page $pageNum"
        PAGE_X_OF_Y -> "Page $pageNum of $totalCount"
    }

    companion object {
        fun fromName(name: String): PageNumberFormat =
            entries.firstOrNull { it.name == name } ?: BOTTOM_DEFAULT
        private val BOTTOM_DEFAULT = NUMBER_ONLY
    }
}

enum class PageNumberStyle(val label: String) {
    PILL("Pill"),
    OUTLINE("Outline"),
    MINIMAL("Text");

    companion object {
        fun fromName(name: String): PageNumberStyle =
            entries.firstOrNull { it.name == name } ?: PILL
    }
}

@Immutable
data class PageNumberConfig(
    val enabled: Boolean = false,
    val position: PageNumberPosition = PageNumberPosition.BOTTOM_RIGHT,
    val format: PageNumberFormat = PageNumberFormat.NUMBER_ONLY,
    val style: PageNumberStyle = PageNumberStyle.PILL,
    val startNumber: Int = 1,
    val skipCoverPage: Boolean = false,
    val sizeScale: Float = 1.0f,
    val colorArgb: Long = 0xFF1F2329,
) {
    fun textForPage(zeroBasedIndex: Int, totalPages: Int): String? {
        if (!enabled || totalPages <= 0) return null
        if (skipCoverPage && zeroBasedIndex == 0) return null
        val displayIndex = if (skipCoverPage) zeroBasedIndex - 1 else zeroBasedIndex
        val effectiveTotal = if (skipCoverPage) (totalPages - 1).coerceAtLeast(1) else totalPages
        val num = startNumber.coerceAtLeast(1) + displayIndex
        val maxNum = startNumber.coerceAtLeast(1) + effectiveTotal - 1
        return format.format(num, maxNum)
    }
}

@Immutable
data class NormalizedPoint(val x: Float, val y: Float)

@Immutable
data class CropQuad(
    val topLeft: NormalizedPoint = NormalizedPoint(0f, 0f),
    val topRight: NormalizedPoint = NormalizedPoint(1f, 0f),
    val bottomRight: NormalizedPoint = NormalizedPoint(1f, 1f),
    val bottomLeft: NormalizedPoint = NormalizedPoint(0f, 1f),
    val dewarpEnabled: Boolean = false,
) {
    fun isFullFrame(epsilon: Float = 0.005f): Boolean =
        topLeft.x <= epsilon && topLeft.y <= epsilon &&
            topRight.x >= 1f - epsilon && topRight.y <= epsilon &&
            bottomRight.x >= 1f - epsilon && bottomRight.y >= 1f - epsilon &&
            bottomLeft.x <= epsilon && bottomLeft.y >= 1f - epsilon

    fun asPoints(): List<NormalizedPoint> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    companion object {
        val FULL = CropQuad()
    }
}

@Immutable
data class TextOverlayItem(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val colorArgb: Long = 0xFFFFFFFF,
    val bgStyle: TextBgStyle = TextBgStyle.SOLID,
    val bgColorArgb: Long = 0xFFD94826,
    val fontStyle: TextFontStyle = TextFontStyle.SANS,
    val alignMode: TextAlignMode = TextAlignMode.CENTER,
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
)

@Immutable
data class MarkupItem(
    val id: String = UUID.randomUUID().toString(),
    val tool: MarkupTool,
    val colorArgb: Long,
    val strokeWidthNorm: Float, // normalized relative to min(width, height)
    val points: List<NormalizedPoint>,
)

object OverlaySerializer {

    fun encodePageNumberConfig(config: PageNumberConfig): String {
        val obj = JSONObject()
        obj.put("enabled", config.enabled)
        obj.put("position", config.position.name)
        obj.put("format", config.format.name)
        obj.put("style", config.style.name)
        obj.put("start", config.startNumber)
        obj.put("skipCover", config.skipCoverPage)
        obj.put("scale", config.sizeScale.toDouble())
        obj.put("color", config.colorArgb)
        return obj.toString()
    }

    fun decodePageNumberConfig(json: String?): PageNumberConfig {
        if (json.isNullOrBlank()) return PageNumberConfig()
        return runCatching {
            val obj = JSONObject(json)
            PageNumberConfig(
                enabled = obj.optBoolean("enabled", false),
                position = PageNumberPosition.fromName(obj.optString("position", PageNumberPosition.BOTTOM_RIGHT.name)),
                format = PageNumberFormat.fromName(obj.optString("format", PageNumberFormat.NUMBER_ONLY.name)),
                style = PageNumberStyle.fromName(obj.optString("style", PageNumberStyle.PILL.name)),
                startNumber = obj.optInt("start", 1).coerceAtLeast(1),
                skipCoverPage = obj.optBoolean("skipCover", false),
                sizeScale = obj.optDouble("scale", 1.0).toFloat().coerceIn(0.65f, 1.8f),
                colorArgb = obj.optLong("color", 0xFF1F2329),
            )
        }.getOrDefault(PageNumberConfig())
    }

    fun encodeCropQuad(quad: CropQuad): String {
        val obj = JSONObject()
        obj.put("tlx", quad.topLeft.x.toDouble())
        obj.put("tly", quad.topLeft.y.toDouble())
        obj.put("trx", quad.topRight.x.toDouble())
        obj.put("try", quad.topRight.y.toDouble())
        obj.put("brx", quad.bottomRight.x.toDouble())
        obj.put("bry", quad.bottomRight.y.toDouble())
        obj.put("blx", quad.bottomLeft.x.toDouble())
        obj.put("bly", quad.bottomLeft.y.toDouble())
        obj.put("dewarp", quad.dewarpEnabled)
        return obj.toString()
    }

    fun decodeCropQuad(json: String?): CropQuad {
        if (json.isNullOrBlank()) return CropQuad.FULL
        return runCatching {
            val obj = JSONObject(json)
            CropQuad(
                topLeft = NormalizedPoint(obj.getDouble("tlx").toFloat(), obj.getDouble("tly").toFloat()),
                topRight = NormalizedPoint(obj.getDouble("trx").toFloat(), obj.getDouble("try").toFloat()),
                bottomRight = NormalizedPoint(obj.getDouble("brx").toFloat(), obj.getDouble("bry").toFloat()),
                bottomLeft = NormalizedPoint(obj.getDouble("blx").toFloat(), obj.getDouble("bly").toFloat()),
                dewarpEnabled = obj.optBoolean("dewarp", false),
            )
        }.getOrDefault(CropQuad.FULL)
    }

    fun encodeTextOverlays(items: List<TextOverlayItem>): String {
        val arr = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("text", item.text)
            obj.put("color", item.colorArgb)
            obj.put("bgStyle", item.bgStyle.name)
            obj.put("bgColor", item.bgColorArgb)
            obj.put("fontStyle", item.fontStyle.name)
            obj.put("align", item.alignMode.name)
            obj.put("x", item.x.toDouble())
            obj.put("y", item.y.toDouble())
            obj.put("scale", item.scale.toDouble())
            obj.put("rotation", item.rotation.toDouble())
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decodeTextOverlays(json: String?): List<TextOverlayItem> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        TextOverlayItem(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            text = obj.getString("text"),
                            colorArgb = obj.optLong("color", 0xFFFFFFFF),
                            bgStyle = TextBgStyle.fromName(obj.optString("bgStyle", "SOLID")),
                            bgColorArgb = obj.optLong("bgColor", 0xFFD94826),
                            fontStyle = TextFontStyle.fromName(obj.optString("fontStyle", "SANS")),
                            alignMode = TextAlignMode.fromName(obj.optString("align", "CENTER")),
                            x = obj.optDouble("x", 0.5).toFloat(),
                            y = obj.optDouble("y", 0.5).toFloat(),
                            scale = obj.optDouble("scale", 1.0).toFloat(),
                            rotation = obj.optDouble("rotation", 0.0).toFloat(),
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun encodeMarkupItems(items: List<MarkupItem>): String {
        val arr = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("id", item.id)
            obj.put("tool", item.tool.name)
            obj.put("color", item.colorArgb)
            obj.put("width", item.strokeWidthNorm.toDouble())
            val pts = JSONArray()
            item.points.forEach { pt ->
                pts.put(JSONArray().put(pt.x.toDouble()).put(pt.y.toDouble()))
            }
            obj.put("pts", pts)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decodeMarkupItems(json: String?): List<MarkupItem> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val toolName = obj.optString("tool", "PEN")
                    val tool = MarkupTool.entries.firstOrNull { it.name == toolName } ?: MarkupTool.PEN
                    val ptsArr = obj.getJSONArray("pts")
                    val pts = buildList {
                        for (j in 0 until ptsArr.length()) {
                            val p = ptsArr.getJSONArray(j)
                            add(NormalizedPoint(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()))
                        }
                    }
                    add(
                        MarkupItem(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            tool = tool,
                            colorArgb = obj.optLong("color", 0xFFD94826),
                            strokeWidthNorm = obj.optDouble("width", 0.008).toFloat(),
                            points = pts,
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
