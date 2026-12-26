package dev.calibox.android.app

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

internal object HistoryMath {
    const val STEP_5M = "5m"
    const val STEP_HOUR = "1h"
    const val STEP_DAY = "1d"

    data class Point(val start: OffsetDateTime, val upload: Long, val download: Long, val connections: Long) {
        val total: Long get() = upload + download
        val date: LocalDate get() = start.toLocalDate()
    }

    fun stepFor(days: Int): String = when {
        days <= 1 -> STEP_5M
        days <= 7 -> STEP_HOUR
        else -> STEP_DAY
    }

    fun seconds(step: String): Long = when (step) {
        STEP_5M -> 300L
        STEP_HOUR -> 3600L
        else -> 86400L
    }

    fun calendarDays(month: YearMonth): List<LocalDate> {
        val first = month.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val last = month.atEndOfMonth().with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        return days(first, last)
    }

    fun days(from: LocalDate, to: LocalDate): List<LocalDate> =
        (0..ChronoUnit.DAYS.between(from, to)).map { from.plusDays(it) }

    fun heatLevel(value: Long, max: Long): Int {
        if (value <= 0 || max <= 0) return 0
        return ceil(sqrt(value.toDouble() / max) * 5).toInt().coerceIn(1, 5)
    }

    private val NICE = longArrayOf(1, 2, 4, 6, 8, 12, 16, 24, 32, 48, 64, 100, 128, 200, 256, 400, 512, 800, 1024)

    fun niceMax(value: Long): Long {
        var base = 1024L
        while (value > base * 1024) base *= 1024
        return NICE.first { it * base >= value } * base
    }

    /** The core leaves out periods without traffic; the chart needs them as zeros. */
    fun fill(points: List<Point>, step: String, from: OffsetDateTime, to: OffsetDateTime, first: OffsetDateTime?, now: Instant): List<Point> {
        val offset: ZoneOffset = from.offset
        if (first == null) return emptyList()
        val out = ArrayList<Point>()
        if (step == STEP_DAY) {
            val known = points.associateBy { it.date }
            val end = minOf(to.minusSeconds(1).toLocalDate(), now.atOffset(offset).toLocalDate())
            var day = maxOf(from.toLocalDate(), first.toLocalDate())
            while (day <= end) {
                out.add(known[day] ?: Point(day.atStartOfDay().atOffset(offset), 0, 0, 0))
                day = day.plusDays(1)
            }
            return out
        }
        val known = points.associateBy { it.start.toEpochSecond() }
        val size = seconds(step)
        val end = minOf(to.toEpochSecond(), now.epochSecond)
        var at = max(from.toEpochSecond(), first.toEpochSecond())
        while (at < end) {
            out.add(known[at] ?: Point(Instant.ofEpochSecond(at).atOffset(offset), 0, 0, 0))
            at += size
        }
        return out
    }
}
