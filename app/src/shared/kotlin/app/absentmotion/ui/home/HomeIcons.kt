package app.absentmotion.ui.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

internal object HomeIcons {
    val Menu = icon("Menu", stroke = "M3.2 6.5L20.8 6.5M3.2 12L20.8 12M3.2 17.5L20.8 17.5", width = 1.8f)
    val ChevronUp = icon("ChevronUp", stroke = "M5.1 15.45L12 8.55L18.9 15.45", width = 1.8f)
    val ChevronDown = icon("ChevronDown", stroke = "M5.1 8.55L12 15.45L18.9 8.55", width = 1.8f)
    val ChevronRight = icon("ChevronRight", stroke = "M9 18L15 12L9 6", mirror = true)
    val Close = icon("Close", stroke = "M19.2 4.8L4.8 19.2M4.8 4.8L19.2 19.2", width = 1.8f)
    val Plus = icon("Plus", stroke = "M1.85 12L22.15 12M12 1.85L12 22.15", width = 1.8f)
    val ClearCircle = icon("ClearCircle", stroke = "M4.2 12A7.8 7.8 0 1 0 19.8 12A7.8 7.8 0 1 0 4.2 12ZM14.34 9.66L9.66 14.34M9.66 9.66L14.34 14.34", width = 1.4f)
    val More = icon("More", stroke = "M10.9 12A1.1 1.1 0 1 0 13.1 12A1.1 1.1 0 1 0 10.9 12ZM18.6 12A1.1 1.1 0 1 0 20.8 12A1.1 1.1 0 1 0 18.6 12ZM3.2 12A1.1 1.1 0 1 0 5.4 12" +
            "A1.1 1.1 0 1 0 3.2 12Z", width = 3.4f)
    val Pencil = icon("Pencil", stroke = "M21.174 6.812A1 1 0 0 0 17.188 2.825L3.842 16.174A2 2 0 0 0 3.342 17.004L2.021 21.356A0.5 0.5 0 0 0 2.644 21.978L6.997 20.658A2 2 0 0 0 7.827 20.161Z" +
            "M15 5L19 9")
    val Upload = icon("Upload", stroke = "M6 22A2 2 0 0 1 4 20L4 4A2 2 0 0 1 6 2L14 2A2.4 2.4 0 0 1 15.704 2.706L19.292 6.294A2.4 2.4 0 0 1 20 8L20 20A2 2 0 0 1 18 22ZM14 2L14 7A1 1 0 0 0 15 8" +
            "L20 8M12 12L12 18M15 15L12 12L9 15")
    val Link = icon("Link", stroke = "M9 17L7 17A5 5 0 0 1 7 7L9 7M15 7L17 7A5 5 0 1 1 17 17L15 17M8 12L16 12")
    val ImportFile = icon("ImportFile", stroke = "M6 12V4A1.5 1.5 0 0 1 7.5 2.5H13L18 7.5V12M13 2.5V7.5H18M12 10V17M9.25 14.25L12 17L14.75 14.25M3.5 14.5V19.5A2 2 0 0 0 5.5 21.5H18.5A2 2 0 0 0 20.5 19.5V14.5", width = 1.7f)
    val ArrowDown = icon("ArrowDown", stroke = "M12 5L12 19M19 12L12 19L5 12", width = 1f)

    val Aspect = icon("Aspect", stroke = "M15 15L21 21M15 9L21 3M21 16L21 21L16 21M21 8L21 3L16 3M3 16L3 21L8 21M3 21L9 15M3 8L3 3L8 3M9 9L3 3")
    val Resolution = icon("Resolution", stroke = "M5 3L19 3A2 2 0 0 1 21 5L21 19A2 2 0 0 1 19 21L5 21A2 2 0 0 1 3 19L3 5A2 2 0 0 1 5 3ZM3 9L21 9M3 15L21 15M9 3L9 21M15 3L15 21")
    val Folder = icon("Folder", stroke = "M20 20A2 2 0 0 0 22 18L22 8A2 2 0 0 0 20 6L12.1 6A2 2 0 0 1 10.41 5.1L9.6 3.9A2 2 0 0 0 7.93 3L4 3A2 2 0 0 0 2 5L2 18A2 2 0 0 0 4 20Z")
    val FrameRate = icon("FrameRate", stroke = "M5 3L19 3A2 2 0 0 1 21 5L21 19A2 2 0 0 1 19 21L5 21A2 2 0 0 1 3 19L3 5A2 2 0 0 1 5 3ZM7 3L7 21M3 7.5L7 7.5M3 12L21 12M3 16.5L7 16.5M17 3L17 21M17 7.5" +
            "L21 7.5M17 16.5L21 16.5")

    val Export = icon("Export", stroke = "M12 2L12 15M16 6L12 2L8 6M4 12L4 20A2 2 0 0 0 6 22L18 22A2 2 0 0 0 20 20L20 12")
    val Duplicate = icon("Duplicate", stroke = "M10 8L20 8A2 2 0 0 1 22 10L22 20A2 2 0 0 1 20 22L10 22A2 2 0 0 1 8 20L8 10A2 2 0 0 1 10 8ZM4 16C2.9 16 2 15.1 2 14L2 4C2 2.9 2.9 2 4 2L14 2" +
            "C15.1 2 16 2.9 16 4")
    val Delete = icon("Delete", stroke = "M10 11L10 17M14 11L14 17M19 6L19 20A2 2 0 0 1 17 22L7 22A2 2 0 0 1 5 20L5 6M3 6L21 6M8 6L8 4A2 2 0 0 1 10 2L14 2A2 2 0 0 1 16 4L16 6")

    val ProjectsTab = icon("ProjectsTab", fill = "M5 3L19 3A2 2 0 0 1 21 5L21 19A2 2 0 0 1 19 21L5 21A2 2 0 0 1 3 19L3 5A2 2 0 0 1 5 3ZM9 9.003A1 1 0 0 1 10.517 8.144L15.514 11.141" +
            "A1 1 0 0 1 15.514 12.859L10.517 15.856A1 1 0 0 1 9 14.996Z", width = 1.8f)
    val ProjectsTabOff = icon("ProjectsTabOff", stroke = "M5 3L19 3A2 2 0 0 1 21 5L21 19A2 2 0 0 1 19 21L5 21A2 2 0 0 1 3 19L3 5A2 2 0 0 1 5 3ZM9 9.003A1 1 0 0 1 10.517 8.144L15.514 11.141" +
            "A1 1 0 0 1 15.514 12.859L10.517 15.856A1 1 0 0 1 9 14.996Z", width = 1.8f)
    val ToolsTab = icon("ToolsTab", stroke = WRENCH, width = 1.8f)
    val ToolsTabOn = icon("ToolsTabOn", stroke = WRENCH, fill = WRENCH, width = 1.8f)
    val Audio = icon("Audio", stroke = "M9 18L9 5L21 3L21 16M3 18A3 3 0 1 0 9 18A3 3 0 1 0 3 18ZM15 16A3 3 0 1 0 21 16A3 3 0 1 0 15 16Z", width = 1.8f)
    val Trim = icon("Trim", stroke = "M3 6A3 3 0 1 0 9 6A3 3 0 1 0 3 6ZM3 18A3 3 0 1 0 9 18A3 3 0 1 0 3 18ZM20 4L8.12 15.88M14.47 14.48L20 20M8.12 8.12L12 12", width = 1.8f)
    val Download = icon("Download", stroke = "M12 15L12 3M21 15L21 19A2 2 0 0 1 19 21L5 21A2 2 0 0 1 3 19L3 15M7 10L12 15L17 10", width = 1.8f)
}

private const val WRENCH = "M14.7 6.3A1 1 0 0 0 14.7 7.7L16.3 9.3A1 1 0 0 0 17.7 9.3L20.806 6.195C21.126 5.873 21.669 5.975 21.789 6.413A6 6 0 0 1 13.53 13.47L5.62 21.38" +
    "A1 1 0 0 1 2.621 18.38L10.531 10.47A6 6 0 0 1 17.588 2.211C18.026 2.331 18.128 2.873 17.807 3.195Z"

private fun icon(name: String, stroke: String? = null, fill: String? = null, width: Float = 1.6f, mirror: Boolean = false): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = mirror).apply {
        if (fill != null) {
            addPath(addPathNodes(fill), pathFillType = PathFillType.EvenOdd, fill = SolidColor(Color.Black))
        }
        if (stroke != null) {
            addPath(
                addPathNodes(stroke), stroke = SolidColor(Color.Black), strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()
