package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.validation.SentenceCitationValidator
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/** What a question says about the time it asks about. */
internal sealed interface AskedPeriod {
    data class Known(val period: QueryPeriod) : AskedPeriod

    /** It names a time that has no clear dates here, such as "last spring" or "before November". */
    data object Unclear : AskedPeriod

    data object Future : AskedPeriod
}

/**
 * Finds the period that a question names, such as "last week", "since Monday" or "in November".
 *
 * - "Last week" and "this month" are calendar periods. Weeks start on Monday, as in both apps.
 * - "The last week" and "the past month" count back from today, as "the last 7 days" does.
 * - A weekday, and a date or month without a year, is the most recent one.
 * - If a question names several periods that do not form one, the first one counts.
 *
 * Android runs these patterns on ICU. It rejects some that the JVM of the unit tests accepts, such
 * as an unescaped closing brace or a look-behind without a maximum length.
 */
internal object PeriodParser {

    /** The days that a question names, both ends included. */
    private data class Days(
        val first: LocalDate,
        val last: LocalDate,
        /** The same days one round before: the Monday of the week before, or November of the year before. */
        val earlier: (() -> Days)? = null,
        /** Counted back from today, as in "the last 30 days". */
        val rolling: Boolean = false,
    ) {
        val length: Long get() = ChronoUnit.DAYS.between(first, last) + 1
    }

    /** The days are read only when they matter, because reading fails if they are unclear. */
    private class Named(val place: IntRange, read: () -> Days) {
        val days by lazy(LazyThreadSafetyMode.NONE, read)
    }

    /** [read] gets the groups of the match. */
    private class Rule(pattern: String, val habit: Boolean = false, val read: (List<String>, LocalDate) -> Days) {
        val regex = Regex(pattern)
    }

    private const val WEEKDAY = "(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b"
    private const val PART_OF_DAY = "(?:morning|afternoon|evening|night)"
    private const val MONTH =
        "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may(?! (?:i|be|have|not)\\b)|june?|july?|aug(?:ust)?|" +
            "sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\b\\.?"
    private const val DAY = "(\\d{1,2})(?:st|nd|rd|th)?\\b"
    private const val YEAR = "(?:,? (?:of )?(\\d{4}|(?:this|last) year)\\b)?"
    private const val UNIT = "(h(?:ou)?r|day|w(?:ee)?k|month|quarter|y(?:ea)?r)"
    private const val WHOLE = "(?:(?:full|whole|entire|calendar) )?"
    private const val SEASON = "(?:spring|summer|autumn|fall|winter)"
    private const val ORDINAL =
        "(?:\\d{1,2}(?:st|nd|rd|th)|first|second|third|" +
            "(?:four|fif|six|seven|eigh|nin|ten|eleven|twelf|(?:thir|four|fif|six|seven|eigh|nine)teen|twentie|thirtie)th)"
    private const val TO = "(?:to|until|till|through|thru|-|–)"

    /** "30", "couple of" or "twenty five", but also "several" and "two and a half", which [number] does not know. */
    private val COUNT_WORD = "(?:\\d[\\d.,-]*|(?:a|and|half|to|or|couple|of|few|several|many|dozen|hundred|" +
        SentenceCitationValidator.NUMBER_WORDS.keys.joinToString("|") + ")\\b)"
    private val COUNT = "($COUNT_WORD(?: $COUNT_WORD){0,5})"

    /** Without one of these before it, "Sunday" may be part of a name, "May" a verb and 2025 a count. */
    private fun after(word: String) =
        "(?<=^|'s |\\b(?:$word|during|since|for|of|from|to|until|till|through|between|and|or|before|after|by|last|this|past|my|" +
            "year|was|with|versus|vs|compare) )"

    /** "Last November" fits several rules. The match that starts first counts, then the rule that stands first. */
    private val RULES = listOf(
        Rule("\\b(\\d{4}-\\d{2}-\\d{2})(?: ?(?:to|until|through|\\.\\.) ?(\\d{4}-\\d{2}-\\d{2}))?\\b") { (first, last), _ ->
            range(day(LocalDate.parse(first)), day(LocalDate.parse(last.ifEmpty { first })))
        },
        Rule("\\b(?:todays?|tonight|this $PART_OF_DAY)\\b") { _, today -> day(today) },
        Rule("\\b(?:yesterdays?|last night)\\b") { _, today -> day(today.minusDays(1)) },
        Rule("\\b(?:tomorrow|(?:next|(?:up)?coming) (?:(?!day\\b)(?:$COUNT )?$WHOLE${UNIT}s?|weekend|$WEEKDAY|$MONTH))\\b") { _, today ->
            day(today.plusDays(1))
        },
        // "The last two weeks" and "the last 30d", but not "the last ten working days"
        Rule("\\b(?:last|past|previous|prior) $COUNT(?: ?$UNIT| ?([dhwy])| ([a-z]+ $UNIT))s?\\b") { (count, unit, letter, other), today ->
            if (other.isNotEmpty()) unclear()
            rolling(if (count == "few") 3 else number(count), unit + letter, today)
        },
        // "The last week", but not "the last week I went every day"
        Rule("\\b(?:(?:the|my) (?:last|past)|past) $UNIT(s?)\\b(?: (or two|and a half)\\b|(?! (?:i|that|when|with|without)\\b))") { (unit, plural, more), today ->
            if (plural.isNotEmpty() || more == "and a half") unclear()
            rolling(if (more.isEmpty()) 1 else 2, unit, today)
        },
        // "Last week"
        Rule("\\b(?:(this|current)|previous|prior|(?<!\\bthe |\\bmy )last|last(?= (?:full|whole|entire|calendar)\\b)) $WHOLE${UNIT}s?\\b") { (current, unit), today ->
            calendar(if (current.isEmpty()) 1 else 0, unit, today)
        },
        Rule("\\b$UNIT (?:to date|so far)\\b|(?<=\\b(?:since|from) the )(?:start|beginning) of the $UNIT\\b") { (unit, started), today ->
            calendar(0, unit + started, today)
        },
        Rule("\\b$COUNT ${UNIT}s? ago\\b") { (count, unit), today -> calendar(number(count), unit, today) },
        Rule("\\b$UNIT before (?:last|yesterday)\\b") { (unit), today -> calendar(2, unit, today) },
        // "December 5th, 2025", then "the 5th of December"
        Rule("\\b(?:$WEEKDAY,? )?$MONTH (?:the )?$DAY$YEAR") { (_, month, day, year), today -> date(day, month, year, today) },
        Rule("\\b(?:$WEEKDAY,? )?(?:the )?(?<!\\btype )$DAY(?: of)? $MONTH$YEAR") { (_, day, month, year), today -> date(day, month, year, today) },
        Rule("\\b(last )?(?:${after("in")}|(?!ma)|(?=[a-z]+(?:'s|\\.? \\d{4})\\b))$MONTH$YEAR") { (last, month, year), today ->
            month(last.isNotEmpty(), month, year, today)
        },
        Rule("${after("in")}(20[1-3]\\d)\\b(?![-/.]\\d)") { (year), _ ->
            Days(LocalDate.of(year.toInt(), 1, 1), LocalDate.of(year.toInt(), 12, 31))
        },
        // "On the 15th", but not "on the 3rd visit"
        Rule("(?<=\\b(?:on|since|from|between) the |\\b(?:and|or|to|until|till|through) (?:the )?|day the |-)(\\d{1,2})(?:st|nd|rd|th)" +
            "(?: of (?:the|this) month\\b)?(?=\$|[?.!,;-]| (?:$TO|and|or|of|this|last|did|how|what|was|i|at)\\b)") { (day), today ->
            val thisMonth = YearMonth.from(today)
            dayOfMonth(day.toInt(), if (day.toInt() > today.dayOfMonth) thisMonth.minusMonths(1) else thisMonth)
        },
        Rule("(?<=\\b(?:since|last|past) )$WEEKDAY") { (name), today -> weekday(name, today) },
        Rule("${after("on")}$WEEKDAY(?! ${PART_OF_DAY}s\\b)", habit = true) { (name), today -> weekday(name, today) },
        Rule("(?<!\\b(?:every|each|any|a) )\\b$WEEKDAY(?=\$|[?.!,;']| (?:$TO|and|or|$PART_OF_DAY)\\b)", habit = true) { (name), today -> weekday(name, today) },
        Rule("\\b(last|past|this) weekend\\b") { (which), today -> weekend(which != "this", today) },
        Rule("\\bthe weekend\\b", habit = true) { _, today -> weekend(false, today) },
    )

    /** Counts only if the question names nothing else, unlike "How was my day yesterday?" */
    private val WEAK_RULE = Regex("\\b(my|all|the (?:full|whole|entire)) $UNIT\\b(?! (?:i|that|when|with|without)\\b)")

    /** "Do I go more on the weekend?" does not ask about one weekend. */
    private val HABIT = Regex("\\b(?:do(?! i have\\b)|does|usually|typically|normally|generally|tend|weekdays?)\\b")

    private val COMPARISON = Regex("\\b(?:compar\\w*|differ\\w*|versus|vs|than|(?:more|less|fewer) .*\\bor)\\b")

    private val COMPARED_WITH = Regex("\\b(?:with|versus|vs|against)\\b")

    // How a period is tied to the words around it
    private const val LEAD_IN = "(?:(?:the|in|on|last|this|past) )*"
    private const val START = "$LEAD_IN(?:(?:start|beginning|first) of )?$LEAD_IN\$"
    private val SINCE = Regex("\\bsince $START")

    /** Not "between entries", which asks for the time from one entry to the next. */
    val BETWEEN_DAYS = Regex("\\bbetween $LEAD_IN(?:\\d{4}|\\d{1,2}(?:st|nd|rd|th| and)\\b|yesterday|${UNIT}\\b|$WEEKDAY|$MONTH)")
    private val FROM = Regex("(?<!\\bdiffer |\\bdifference )\\b(?:from|between) $START")
    private val TO_NEXT = Regex("(?: $PART_OF_DAY)? ?$TO ?$LEAD_IN(?:end of )?$LEAD_IN")
    private val AND_NEXT = Regex("(?: $PART_OF_DAY)? (?:and|or) $LEAD_IN")
    private val WITHIN_NEXT = Regex("(?:'s|,)? (?:of )?$LEAD_IN")
    private val UP_TO_NOW = Regex("^ (?:onwards?|(?:to|until|till) (?:now|date))\\b")

    // Next to a period, these mean other days than the period itself
    private val OTHER_DAYS_BEFORE = Regex("\\b(?:before|after|until|till|by|up to|as of|this time|same \\w+|weeks? of) $LEAD_IN\$")
    private val PART_BEFORE = Regex(
        "\\b(?:early|mid|late|(?:start|beginning|middle|end|half|$SEASON|(?:$ORDINAL|last)(?: \\w+){0,2}) of|" +
            "(?:$ORDINAL|last) (?:\\w+ )?${UNIT}s? in) $LEAD_IN\$",
    )
    private val OTHER_DAYS_AFTER = Regex("^ (?:of (?:the|$SEASON)|before (?:last|that)|(?:the )?(?:twenty |thirty )?$ORDINAL)\\b")
    private val UNIT_BEFORE_NEXT = Regex("^ and the (?:\\w+ )?${UNIT}s? before\\b")

    /** Times without clear dates. The first ones count even if the question also names a period: "Christmas in 2025". */
    private val NAMED_DAY = Regex(
        "\\b(?:christmas|easter|thanksgiving|halloween|new year|black friday|cyber monday|holidays?|vacation|birthday|" +
            "(?:last|this|past|in|the|over|during|since|of) $SEASON)\\b",
    )
    private val UNKNOWN_TIME = Regex(
        "\\b(?:since|ago|fortnight|decade|before last|week \\d+|q[1-4]|(?:start|beginning|middle|end|half) of the $UNIT|" +
            "(?:last|past) (?:\\w+ )?(?:weekends|\\w+days)|(?:$ORDINAL|last) (?:quarter|half|(?:\\w+ )?${UNIT}s? of)|(?:this|last) \\w+ (?:week|month|quarter|year)|" +
            "(?:on|from) \\d{1,2}/\\d{1,2}(?=\$|[?.!,;])|20\\d\\d[-/]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4})\\b",
    )

    /** "Year-to-date" and "7-day", but not "10th-15th" */
    private val SEPARATORS = Regex("\\s+|(?<=[a-z])(?<!\\d(?:st|nd|rd|th))-|-(?=[a-z])")

    /** "December 1st to 15th" and "the 1st to the 15th of December" */
    private val DAYS_AFTER_MONTH = Regex("\\b$MONTH $DAY( ?(?:$TO|and) ?(?:the )?)$DAY(?!:| (?:of )?$MONTH)")
    private val DAYS_BEFORE_MONTH = Regex("\\b$DAY( ?(?:$TO|and) ?)(?:the )?$DAY(?: of)? $MONTH")

    /** Null if the question names no time. */
    fun find(question: String, today: LocalDate): AskedPeriod? {
        val text = question.lowercase(Locale.ROOT).replace('’', '\'').replace(SEPARATORS, " ").trim()
            .replace(DAYS_AFTER_MONTH, "\$1 \$2\$3\$1 \$4")
            .replace(DAYS_BEFORE_MONTH, "\$4 \$1\$2\$4 \$3")
        return try {
            val days = days(text, today)
            when {
                days == null -> AskedPeriod.Unclear.takeIf { UNKNOWN_TIME.containsMatchIn(text) }
                days.first > today -> AskedPeriod.Future
                days.first.year < 2000 -> AskedPeriod.Unclear
                else -> AskedPeriod.Known(period(days, today))
            }
        } catch (_: DateTimeException) {
            AskedPeriod.Unclear
        }
    }

    private fun days(text: String, today: LocalDate): Days? {
        if (NAMED_DAY.containsMatchIn(text)) unclear()
        val one = named(text, 0, today) ?: return WEAK_RULE.find(text)?.takeUnless { HABIT.containsMatchIn(text) }?.let { match ->
            val (which, unit) = match.destructured
            if (which == "my") rolling(1, unit, today) else calendar(0, unit, today)
        }
        val before = text.substring(0, one.place.first)
        val after = text.substring(one.place.last + 1)
        val from = FROM.containsMatchIn(before)
        val since = SINCE.containsMatchIn(before)
        val compares = COMPARISON.containsMatchIn(text) && !from
        // "Compare this week to last week", but not "Compare November 1 to 15 with November 16 to 30"
        val comparesTo = compares && before.contains("compar") && !COMPARED_WITH.containsMatchIn(after)
        when {
            OTHER_DAYS_BEFORE.containsMatchIn(before) || OTHER_DAYS_AFTER.containsMatchIn(after) -> unclear()
            // "Late yesterday" is still yesterday: the apps count whole days.
            one.days.length > 1 && !from && !since && PART_BEFORE.containsMatchIn(before) -> unclear()
            !compares && UNIT_BEFORE_NEXT.containsMatchIn(after) -> unclear()
        }

        val other = named(text, one.place.last + 1, today)
        val between = if (other == null) "" else text.substring(one.place.last + 1, other.place.first)
        val days = when {
            other == null -> one.days
            (TO_NEXT.matches(between) && !comparesTo) || (from && AND_NEXT.matches(between)) -> return range(one.days, other.days)
            compares -> one.days
            AND_NEXT.matches(between) -> both(one.days, other.days)
            OTHER_DAYS_BEFORE.containsMatchIn(between) -> unclear()
            else -> one.days
        }
        return if (since || UP_TO_NOW.containsMatchIn(after)) days.copy(last = today) else days
    }

    /** The first period from [start] on, together with one that it lies in: "Monday last week". */
    private fun named(text: String, start: Int, today: LocalDate): Named? {
        val one = next(text, start, today) ?: return null
        val other = next(text, one.place.last + 1, today) ?: return one
        val isWithin = WITHIN_NEXT.matches(text.substring(one.place.last + 1, other.place.first))
        return if (isWithin) Named(one.place.first..other.place.last) { within(one.days, other.days) } else one
    }

    private fun next(text: String, start: Int, today: LocalDate): Named? {
        val aboutHabit = HABIT.containsMatchIn(text)
        return RULES.filterNot { it.habit && aboutHabit }
            .mapNotNull { rule -> rule.regex.find(text, start)?.let { Named(it.range) { rule.read(it.groupValues.drop(1), today) } } }
            .minByOrNull { it.place.first }
    }

    private fun period(days: Days, today: LocalDate): QueryPeriod {
        val past = days.copy(last = minOf(days.last, today))
        // Cannsheet accepts at most 3660 days here.
        return if (past.last == today && (past.rolling || past.length == 1L) && past.length <= 3660) {
            QueryPeriod.LastDays(past.length.toInt())
        } else {
            QueryPeriod.ExplicitDates(past.first.toString(), past.last.toString())
        }
    }

    /** "From Monday to Friday", asked on a Tuesday, starts on the Monday of last week. */
    private fun range(from: Days, to: Days): Days = Days(from.notAfter(to.last).first, to.last)

    /** "Yesterday and today" is one period, but "October and December" is not. */
    private fun both(one: Days, other: Days): Days {
        val start = one.notAfter(other.last.plusDays(1))
        return if (other.first > start.last.plusDays(1)) unclear() else Days(minOf(start.first, other.first), maxOf(start.last, other.last))
    }

    /** "On Monday last week" and "last year in November" */
    private fun within(one: Days, other: Days): Days {
        val (short, long) = if (one.length <= other.length) one to other else other to one
        val inner = short.notAfter(long.last)
        return if (inner.first >= long.first && inner.last <= long.last) inner else unclear()
    }

    private fun Days.notAfter(date: LocalDate): Days {
        var days = this
        while (days.first > date) days = days.earlier?.invoke() ?: unclear()
        return days
    }

    private fun day(date: LocalDate) = Days(date, date)

    /** The day, week, month, quarter or year that is [count] before the current one. */
    private fun calendar(count: Long, unit: String, today: LocalDate): Days {
        val (current, step) = when (unit.first()) {
            'd' -> today to ChronoUnit.DAYS
            'w' -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) to ChronoUnit.WEEKS
            'm' -> today.withDayOfMonth(1) to ChronoUnit.MONTHS
            'q' -> today.with(IsoFields.DAY_OF_QUARTER, 1) to IsoFields.QUARTER_YEARS
            'y' -> today.withDayOfYear(1) to ChronoUnit.YEARS
            else -> unclear()
        }
        val first = current.minus(count, step)
        return Days(first, first.plus(1, step).minusDays(1))
    }

    private fun rolling(count: Long, unit: String, today: LocalDate): Days {
        val days = when (unit.first()) {
            // The apps count whole days.
            'h' -> if (count % 24 == 0L) count / 24 else unclear()
            'd' -> count
            'w' -> count * 7
            'm' -> if (count % 12 == 0L) count / 12 * 365 else count * 30
            'q' -> count * 90
            else -> count * 365
        }
        return if (days > 0) Days(today.minusDays(days - 1), today, rolling = true) else unclear()
    }

    private fun date(day: String, month: String, year: String, today: LocalDate): Days {
        val date = LocalDate.of(year(year, today), monthNumber(month), day.toInt())
        return if (year.isEmpty()) yearly(if (date > today) date.minusYears(1) else date) else day(date)
    }

    private fun yearly(date: LocalDate): Days = Days(date, date, earlier = { yearly(date.minusYears(1)) })

    private fun month(last: Boolean, name: String, year: String, today: LocalDate): Days {
        val month = YearMonth.of(year(year, today), monthNumber(name))
        val current = YearMonth.from(today)
        return when {
            year.isNotEmpty() -> month(month).copy(earlier = null)
            // "Last December", asked in December, was a year ago.
            month > current || (month == current && last) -> month(month.minusYears(1))
            else -> month(month)
        }
    }

    private fun month(month: YearMonth): Days = Days(month.atDay(1), month.atEndOfMonth(), earlier = { month(month.minusYears(1)) })

    private fun dayOfMonth(day: Int, month: YearMonth): Days =
        day(month.atDay(day)).copy(earlier = { dayOfMonth(day, month.minusMonths(1)) })

    private fun weekday(name: String, today: LocalDate): Days =
        weekly(today.with(TemporalAdjusters.previous(DayOfWeek.valueOf(name.uppercase(Locale.ROOT)))))

    private fun weekly(date: LocalDate): Days = Days(date, date, earlier = { weekly(date.minusWeeks(1)) })

    /** On a Saturday or Sunday, "last weekend" is not the current one. */
    private fun weekend(last: Boolean, today: LocalDate): Days {
        val saturday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
        val first = if (last && today.dayOfWeek >= DayOfWeek.SATURDAY) saturday.minusWeeks(1) else saturday
        return Days(first, first.plusDays(1))
    }

    private fun year(text: String, today: LocalDate): Int = when (text) {
        "", "this year" -> today.year
        "last year" -> today.year - 1
        else -> text.toInt()
    }

    private fun monthNumber(name: String): Int = "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(name.take(3)) / 3 + 1

    private fun number(text: String): Long = when (text.removePrefix("a ")) {
        "a" -> 1
        "couple", "couple of" -> 2
        else -> text.toLongOrNull()?.takeIf { it < 100_000 }
            ?: text.split(' ').sumOf { SentenceCitationValidator.NUMBER_WORDS[it]?.toLong() ?: unclear() }
    }

    private fun unclear(): Nothing = throw DateTimeException("The question names no clear dates")
}
