package tw.wj.pixelsleep

import java.time.Instant
import java.time.ZoneId

/** Pure, testable nightly policy. FALSE or unknown never starts a session. */
internal object SleepGate {
    const val NIGHT_HOURS = 8L
    const val MAX_AGE_MS = 60_000L

    fun bedtimeStart(now: Long, hour: Int, minute: Int, zone: ZoneId): Long {
        val local = Instant.ofEpochMilli(now).atZone(zone)
        var start = local.toLocalDate().atTime(hour, minute).atZone(zone)
        if (start.toInstant().isAfter(local.toInstant())) start = start.minusDays(1)
        return start.toInstant().toEpochMilli()
    }

    fun inWindow(now: Long, start: Long): Boolean =
        now >= start && now - start < NIGHT_HOURS * 3_600_000L

    fun shouldStart(now: Long, start: Long, enabled: Boolean, active: Boolean,
                    awake: Boolean?, ageMs: Long, event: String, usedEvent: String?,
                    lastDeadline: Long, armedAt: Long): Boolean {
        if (!enabled || active || awake != true || !inWindow(now, start)) return false
        if (ageMs !in 0..MAX_AGE_MS || event.isBlank() || event == usedEvent) return false
        val completed = now - ageMs
        return completed >= start && completed > lastDeadline && completed >= armedAt
    }
}
