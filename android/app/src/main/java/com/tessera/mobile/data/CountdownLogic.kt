package com.tessera.mobile.data

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * Exact Kotlin port of desktop `src/renderer/src/utils/countdowns.js` so repeating countdowns,
 * month-end clamping, milestone labels, and upcoming/ended grouping match Windows 1:1.
 */
object CountdownLogic {

    data class CountdownStatus(
        val item: CountdownItem,
        val valid: Boolean,
        val nextDate: LocalDate?,
        val days: Long?,
        val daysText: String,
        val ended: Boolean,
        val repeatLabel: String,
        val milestoneLabel: String
    )

    data class GroupedCountdowns(
        val upcoming: List<CountdownStatus>,
        val ended: List<CountdownStatus>
    )

    fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        return runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
    }

    fun normalizeRepeat(raw: CountdownRepeat?): CountdownRepeat? {
        if (raw == null) return null
        if (raw.unit != "week" && raw.unit != "month" && raw.unit != "year") return null
        return CountdownRepeat(raw.unit, raw.every.coerceIn(1, 99))
    }

    fun describeRepeat(repeat: CountdownRepeat?): String {
        val norm = normalizeRepeat(repeat) ?: return ""
        return when (norm.unit) {
            "week" -> if (norm.every == 1) "每周" else "每 ${norm.every} 周"
            "month" -> if (norm.every == 1) "每月" else "每 ${norm.every} 个月"
            else -> if (norm.every == 1) "每年" else "每 ${norm.every} 年"
        }
    }

    fun describeDays(diff: Long?): String {
        if (diff == null) return ""
        return when {
            diff > 0 -> "还有 $diff 天"
            diff == 0L -> "今天！"
            else -> "已过 ${-diff} 天"
        }
    }

    private fun occurrenceAt(base: LocalDate, repeat: CountdownRepeat, index: Long): LocalDate {
        return when (repeat.unit) {
            "week" -> base.plusDays(7L * repeat.every * index)
            "month" -> base.plusMonths(repeat.every.toLong() * index)
            else -> base.plusMonths(12L * repeat.every * index)
        }
    }

    fun nextOccurrence(item: CountdownItem, today: LocalDate = LocalDate.now()): Pair<LocalDate, Long>? {
        val base = parseDate(item.date) ?: return null
        val repeat = normalizeRepeat(item.repeat) ?: return base to 0L
        if (!base.isBefore(today)) return base to 0L

        var index = when (repeat.unit) {
            "week" -> {
                val daysDiff = ChronoUnit.DAYS.between(base, today)
                val step = 7L * repeat.every
                (daysDiff + step - 1) / step
            }
            else -> {
                val monthsDiff = ChronoUnit.MONTHS.between(base.withDayOfMonth(1), today.withDayOfMonth(1))
                val step = if (repeat.unit == "year") 12L * repeat.every else repeat.every.toLong()
                (monthsDiff / step).coerceAtLeast(0L)
            }
        }

        var guard = 0
        while (guard < 6 && occurrenceAt(base, repeat, index).isBefore(today)) {
            index += 1
            guard += 1
        }
        guard = 0
        while (guard < 6 && index > 0 && !occurrenceAt(base, repeat, index - 1).isBefore(today)) {
            index -= 1
            guard += 1
        }
        return occurrenceAt(base, repeat, index) to index
    }

    fun occursOn(item: CountdownItem, day: LocalDate): Boolean {
        val base = parseDate(item.date) ?: return false
        val repeat = normalizeRepeat(item.repeat) ?: return base == day
        if (day.isBefore(base)) return false
        if (repeat.unit == "week") {
            return ChronoUnit.DAYS.between(base, day) % (7L * repeat.every) == 0L
        }
        val step = if (repeat.unit == "year") 12L * repeat.every else repeat.every.toLong()
        val months = ChronoUnit.MONTHS.between(base.withDayOfMonth(1), day.withDayOfMonth(1))
        if (months % step != 0L) return false
        return occurrenceAt(base, repeat, months / step) == day
    }

    fun statusOf(item: CountdownItem, today: LocalDate = LocalDate.now()): CountdownStatus {
        val repeat = normalizeRepeat(item.repeat)
        val next = nextOccurrence(item, today)
            ?: return CountdownStatus(item, false, null, null, "", false, describeRepeat(repeat), "")
        val (nextDate, index) = next
        val days = ChronoUnit.DAYS.between(today, nextDate)
        val milestone = if (repeat != null && index >= 1) {
            if (repeat.unit == "year") "第 ${index * repeat.every} 个周年" else "第 ${index + 1} 次"
        } else ""
        return CountdownStatus(
            item = item,
            valid = true,
            nextDate = nextDate,
            days = days,
            daysText = describeDays(days),
            ended = repeat == null && days < 0,
            repeatLabel = describeRepeat(repeat),
            milestoneLabel = milestone
        )
    }

    fun group(items: List<CountdownItem>, today: LocalDate = LocalDate.now()): GroupedCountdowns {
        val upcoming = mutableListOf<CountdownStatus>()
        val ended = mutableListOf<CountdownStatus>()
        for (item in items) {
            val status = statusOf(item, today)
            if (!status.valid) continue
            if (status.ended) ended.add(status) else upcoming.add(status)
        }
        upcoming.sortBy { it.days ?: Long.MAX_VALUE }
        ended.sortByDescending { it.days ?: Long.MIN_VALUE }
        return GroupedCountdowns(upcoming, ended)
    }
}
