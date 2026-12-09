package app.absentmotion.export

import kotlin.math.roundToInt

private const val WarmUpNs = 1_000_000_000L
private const val WindowNs = 5_000_000_000L
private const val TrustNs = 6_000_000_000L
private const val HoldNs = 1_000_000_000L
private const val RecentWeight = 0.5
private const val DownSeconds = 1.0
private const val UpSeconds = 3.0

internal class ExportClock {
    private class Sample(val busyNs: Long, val done: Float)

    private var lastDone = 0f
    private var reports = 0
    private var firstNs = 0L
    private var lastNs = 0L
    private var busyNs = 0L
    private var asideNs = 0L
    private var origin: Sample? = null
    private val recent = ArrayDeque<Sample>()
    private var leftAtLast = Double.NaN
    private var shown = Double.NaN
    private var shownNs = 0L

    @Synchronized fun add(done: Float, nowNs: Long = System.nanoTime()) {
        if (done < lastDone) restart()
        if (done <= lastDone) return
        lastDone = done
        val usualNs = usualGapNs()
        var gapNs = nowNs - lastNs
        lastNs = nowNs
        if (reports++ == 0) firstNs = nowNs
        val start = origin ?: run {
            if (nowNs - firstNs >= WarmUpNs) origin = Sample(0L, done).also(recent::addLast)
            return
        }
        val restoredNs = if (gapNs > 2 * usualNs) asideNs else 0L
        asideNs = (gapNs - maxOf(HoldNs, 8 * usualNs)).coerceAtLeast(0L)
        gapNs += restoredNs - asideNs
        busyNs += gapNs
        recent.addLast(Sample(busyNs, done))
        val windowNs = maxOf(WindowNs, busyNs / 3)
        while (recent.size > 2 && recent[1].busyNs <= busyNs - windowNs) recent.removeFirst()
        val from = recent.first()
        val recentPace = (busyNs - from.busyNs) / (done - from.done).toDouble()
        val overallPace = busyNs / (done - start.done).toDouble()
        val measured = (RecentWeight * recentPace + (1 - RecentWeight) * overallPace) * (1 - done) / 1e9
        val trust = (busyNs.toDouble() / TrustNs).coerceAtLeast(done.toDouble()).coerceAtMost(1.0)
        leftAtLast = measured * trust
    }

    @Synchronized fun secondsLeft(nowNs: Long = System.nanoTime()): Int? {
        if (lastDone >= 1f) return 0
        if (leftAtLast.isNaN()) return null
        val target = (leftAtLast - minOf(nowNs - lastNs, maxOf(HoldNs, 3 * usualGapNs())) / 1e9).coerceAtLeast(0.0)
        shown = if (shown.isNaN()) target else {
            val dt = (nowNs - shownNs) / 1e9
            val counted = (shown - dt).coerceAtLeast(0.0)
            counted + (target - counted) * (dt / if (target > counted) UpSeconds else DownSeconds).coerceAtMost(1.0)
        }
        shownNs = nowNs
        return shown.roundToInt()
    }

    private fun restart() {
        lastDone = 0f; reports = 0; busyNs = 0L; asideNs = 0L; origin = null; recent.clear(); leftAtLast = Double.NaN
    }

    private fun usualGapNs(): Long = if (reports > 1) (lastNs - firstNs) / (reports - 1) else 0L
}
