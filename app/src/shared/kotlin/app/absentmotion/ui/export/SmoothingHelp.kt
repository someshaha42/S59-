package app.absentmotion.ui.export

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.ai.AiDevice
import app.absentmotion.ai.AiEstimate
import app.absentmotion.ai.aiEstimate
import app.absentmotion.export.ExportKind
import app.absentmotion.export.SmoothLevel
import app.absentmotion.i18n.AppText
import app.absentmotion.platform.LocalContext
import app.absentmotion.ui.home.HomeIcons

internal fun ExportKind.icon(): ImageVector? = when (this) {
    ExportKind.Video -> ExportIcons.Video
    ExportKind.Package -> ExportIcons.Package
    ExportKind.Frame, ExportKind.FrameAs -> ExportIcons.Frame
    ExportKind.Sequence -> ExportIcons.Sequence
    ExportKind.Gif -> null
    ExportKind.Xml -> ExportIcons.Xml
    ExportKind.Audio -> HomeIcons.Audio
}

@StringRes
internal fun ExportKind.title(): Int = when (this) {
    ExportKind.Video -> R.string.export_kind_video
    ExportKind.Package -> R.string.project_bundle
    ExportKind.Frame -> R.string.export_kind_frame_png
    ExportKind.FrameAs -> R.string.export_kind_frame_as
    ExportKind.Sequence -> R.string.export_kind_sequence
    ExportKind.Gif -> R.string.gif
    ExportKind.Xml -> R.string.export_kind_xml
    ExportKind.Audio -> R.string.export_kind_audio
}

@Composable
internal fun aiSmoothEstimate(gmac: Double, level: SmoothLevel): AiEstimate? {
    val context = LocalContext.current
    val estimate by produceState<AiEstimate?>(null, gmac, level) {
        val phone = AiDevice.phone(context)
        value = aiEstimate(phone, gmac, AiDevice.measured(level.model, phone.usesGpu))
    }
    return estimate
}

internal fun aiSmoothNote(estimate: AiEstimate?, level: SmoothLevel, clip: Boolean = false): String {
    if (estimate == null) return AppText.get(R.string.export_calculating)
    return if (clip) estimate.text else estimate.extra
}

@Composable
internal fun SmoothingHelp(color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(stringResource(R.string.export_interpolation_hint), color = color.copy(alpha = 0.85f), fontSize = 13.sp, lineHeight = 18.sp)
        HelpSection(stringResource(R.string.export_interpolation_off), stringResource(R.string.export_interpolation_off_help), color)
        HelpSection(
            stringResource(R.string.export_interpolation_blend),
            stringResource(R.string.export_interpolation_blend_help) + "\n" + stringResource(R.string.export_interpolation_blend_levels),
            color,
        )
        HelpSection(
            stringResource(R.string.export_interpolation_flow),
            stringResource(R.string.export_interpolation_flow_help) + "\n" + stringResource(R.string.export_interpolation_flow_levels),
            color,
        )
        HelpSection(
            stringResource(R.string.export_interpolation_ai),
            stringResource(R.string.export_interpolation_ai_help) + "\n" + stringResource(R.string.export_interpolation_ai_levels),
            color,
        )
        HelpSection(stringResource(R.string.export_motion_blur), stringResource(R.string.export_motion_blur_help), color)
    }
}

@Composable
private fun HelpSection(title: String, body: String, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Text(body, color = color.copy(alpha = 0.8f), fontSize = 13.sp, lineHeight = 18.sp)
    }
}
