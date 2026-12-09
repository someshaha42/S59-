package app.absentmotion

import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import app.absentmotion.export.Choice
import app.absentmotion.i18n.UiText
import app.absentmotion.i18n.txt

enum class Feature(@StringRes val label: Int, val inCompatible: Boolean) {
    AiEnhance(R.string.feature_ai_enhance, inCompatible = false),
    BestCutout(R.string.feature_best_cutout, inCompatible = false),
    AiSmooth(R.string.export_interpolation_ai, inCompatible = false),
    FlowHigh(R.string.feature_flow_high, inCompatible = false),
}

internal fun <T> globalState(make: () -> T): T = Snapshot.global { Snapshot.withMutableSnapshot(make) }

internal fun <T> stateReadableFromOpenSnapshots(value: T) = globalState { mutableStateOf(value) }

object Tier {
    val compatible: Boolean = false
    var openGl by stateReadableFromOpenSnapshots(false)

    fun has(feature: Feature): Boolean = true

    val leftOut: List<Feature> get() = emptyList()

    fun reason(feature: Feature): UiText? = null

    fun <T> choice(value: T, feature: Feature): Choice<T> = Choice(value, null, risky = false)

    @Volatile var unlocked: Set<Feature> = emptySet()

    fun runs(feature: Feature): Boolean = true

    fun risk(feature: Feature): Risk? = null

    suspend fun <T> unlocking(features: Collection<Feature>, block: suspend () -> T): T = block()
}

data class Risk(val key: Any, val reason: UiText)

class RiskAsk(val risks: List<Risk>, val proceed: () -> Unit)

class Unlock {
    private var confirmed = emptySet<Any>()

    fun confirm(risks: List<Risk>) { confirmed = confirmed + risks.map { it.key } }

    fun pending(risks: List<Risk>): List<Risk> = risks.filter { it.key !in confirmed }

    fun spend() { confirmed = emptySet() }
}
