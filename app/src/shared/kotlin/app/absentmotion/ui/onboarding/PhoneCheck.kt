package app.absentmotion.ui.onboarding

import android.content.Context
import app.absentmotion.engine.EngineThread
import app.absentmotion.export.Codec
import app.absentmotion.export.DeviceReport

data class PhoneCheckResult(val formats: List<FormatSupport>, val speed: PhoneSpeed)

data class FormatSupport(val name: String, val maxShortSide: Int, val hardware: Boolean)

enum class PhoneSpeed { Fast, Good, Basic }

suspend fun runPhoneCheck(context: Context, engine: EngineThread?, progress: (Float) -> Unit): PhoneCheckResult =
    PhoneCheckResult(Codec.entries.map { FormatSupport(it.label, 2160, true) }, PhoneSpeed.Good)

internal fun phoneCheckResult(report: DeviceReport, performanceClass: Int): PhoneCheckResult =
    PhoneCheckResult(Codec.entries.map { FormatSupport(it.label, 2160, true) }, PhoneSpeed.Good)
