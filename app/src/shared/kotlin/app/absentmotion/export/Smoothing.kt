package app.absentmotion.export

import androidx.annotation.StringRes
import app.absentmotion.R
import app.absentmotion.ai.AiModel

enum class FrameInterpolation(@StringRes val label: Int) {
    Off(R.string.export_interpolation_off),
    Blend(R.string.export_interpolation_blend),
    Flow(R.string.export_interpolation_flow),
    Ai(R.string.export_interpolation_ai),
}

enum class SmoothLevel(@StringRes val label: Int, internal val model: AiModel, val padding: Int) {
    Low(R.string.export_level_low, AiModel.SmoothLow, 32),
    Medium(R.string.export_level_medium, AiModel.SmoothMedium, 32),
    High(R.string.export_level_high, AiModel.SmoothHigh, 64),
}

enum class MotionBlur(@StringRes val label: Int, val soft: Float) {
    Off(R.string.export_interpolation_off, 0f),
    Low(R.string.export_level_low, 0.25f),
    Medium(R.string.export_level_medium, 0.5f),
    High(R.string.export_level_high, 1.0f),
}

data class Smoothing(
    val method: FrameInterpolation = FrameInterpolation.Off,
    val level: SmoothLevel = SmoothLevel.Medium,
    val blur: MotionBlur = MotionBlur.Off,
) {
    val active: Boolean get() = method != FrameInterpolation.Off || blur != MotionBlur.Off

    @get:StringRes
    val label: Int
        get() = if (method == FrameInterpolation.Off && blur != MotionBlur.Off) R.string.export_motion_blur else method.label

    val option: String
        get() = "${method.name.lowercase()}:${level.name.lowercase()}:${blur.name.lowercase()}"

    fun flowParams(base: FloatArray): FloatArray {
        val copy = base.copyOf()
        if (copy.size >= 4) {
            when (level) {
                SmoothLevel.Low -> {
                    copy[2] = minOf(copy[2], 3f)
                    copy[3] = 1f
                }
                SmoothLevel.Medium -> Unit
                SmoothLevel.High -> {
                    copy[2] = maxOf(copy[2], 8f)
                    copy[3] = maxOf(copy[3], 2f)
                }
            }
        }
        return copy
    }
}
