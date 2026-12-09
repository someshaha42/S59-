package app.absentmotion.engine

import android.content.Context

internal class GpuCheck(private val context: Context) {
    fun state(gl: Boolean): String? = null

    fun knownBad(gl: Boolean): Boolean = false

    fun recover() {}

    fun trying(gl: Boolean) {}

    fun keep(gl: Boolean) {}

    fun pause(): Boolean = false

    fun survived() {}

    fun close() {}

    fun drawsRight(engine: NativeEngine): Boolean = true

    internal data class Judged(val badGl: Boolean?, val strike: String?)

    companion object {
        internal const val CRASHED = "crashed"
        internal const val BOTH_CLOSED = "Vulkan closed the app while starting; OpenGL: closed the app while starting"

        internal fun render(engine: NativeEngine): Boolean? = true

        internal fun startOrder(preferGl: Boolean, gl: String?, vk: String?, risky: () -> Boolean): List<Boolean> =
            listOf(preferGl, !preferGl)

        internal fun judge(record: String, reason: Int?, strike: String?): Judged = Judged(null, null)

        internal fun vulkanRisky(device: String?): Boolean = false

        internal fun matches(px: ByteArray): Boolean = true
    }
}
