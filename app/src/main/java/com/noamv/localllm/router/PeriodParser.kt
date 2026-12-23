package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.QueryPeriod
import com.noamv.localllm.validation.SentenceCitationValidator
import java.time.DateTimeException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields
import java.time.temporal.TemporalAdjusters
import java.time.temporal.TemporalUnit
import java.util.Locale

/** A period and the words for it in a sentence, such as "in " and "November" or "so far " and "this week". */
internal data class NamedPeriod(val period: QueryPeriod, val preposition: String, val name: String) {
    val phrase: String get() = preposition + name
}

/** The two periods of a comparison, in the order in which an answer names them. */
internal data class ComparedPeriods(val first: NamedPeriod, val second: NamedPeriod)

/** What a question says about the time it asks about. */
internal sealed interface AskedPeriod {
    /**
     * [comparedWith] is the second period of a question such as "Did I smoke more than last week?".
     * [isBefore] if the question only asks for a change, so that the second period is the one before.
     */
    data class Known(
        val period: NamedPeriod,
        val comparedWith: NamedPeriod? = null,
        val isBefore: Boolean = false,
    ) : AskedPeriod

    /** It names a time that has no clear dates here, such as "last spring" or "before November". */
    data object Unclear : AskedPeriod

    /** It compares three periods or more. */
    data object TooMany : AskedPeriod

    data object Future : AskedPeriod
}

/**
 * Finds the period that a question names, such as "last week", "since Monday" or "in November".
 *
 * - "Last week" and "this month" are calendar periods. Weeks start on Monday, as in both apps.
 * - "The last week" and "the past month" count back from today, as "the last 7 days" does.
 * - A weekday, and a date or month without a year, is the most recent one.
 * - If a question names several periods that do not form one, the first one counts, unless it compares them.
 * - A question can compare a period with one it does not name. "More than last week" means this week, and
 *   "Did I spend more in November?" means more than in October.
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
        /** "day", "week", "month", "quarter" or "year" if they are exactly one. */
        val unit: String? = null,
        /** The words for these days, if their dates do not give them. */
        val words: Words? = null,
    ) {
        val length: Long get() = ChronoUnit.DAYS.between(first, last) + 1
    }

    private data class Words(val preposition: String, val name: String)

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

    /** What can stand between a word such as "since" and the period. */
    private const val LEAD_IN = "(?:(?:the|in|on|last|this|past) )*"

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
        Rule("\\b(last )?(?:${after("in|than|as")}|(?!ma)|(?=[a-z]+(?:'s|\\.? \\d{4})\\b))$MONTH$YEAR") { (last, month, year), today ->
            month(last.isNotEmpty(), month, year, today)
        },
        Rule("(?:${after("in")}|(?<=\\b(?:20\\d\\d|year) than ))(20[1-3]\\d)\\b(?![-/.]\\d)") { (year), _ ->
            calendar(0, "year", LocalDate.of(year.toInt(), 1, 1)).copy(words = null)
        },
        // "On the 15th", but not "on the 3rd visit"
        Rule("(?<=\\b(?:on|since|from|between) the |\\b(?:and|or|to|until|till|through) (?:the )?|day the |-)(\\d{1,2})(?:st|nd|rd|th)" +
            "(?: of (?:the|this) month\\b)?(?=\$|[?.!,;-]| (?:$TO|and|or|of|this|last|did|how|what|was|i|at)\\b)") { (day), today ->
            val thisMonth = YearMonth.from(today)
            dayOfMonth(day.toInt(), if (day.toInt() > today.dayOfMonth) thisMonth.minusMonths(1) else thisMonth)
        },
        Rule("(?<=\\b(?:since|last|past|this) )$WEEKDAY") { (name), today -> weekday(name, today) },
        Rule("${after("on|than|as")}$WEEKDAY(?! ${PART_OF_DAY}s\\b)", habit = true) { (name), today -> weekday(name, today) },
        Rule("(?<!\\b(?:every|each|any|a) )\\b$WEEKDAY(?=\$|[?.!,;']| (?:$TO|and|or|$PART_OF_DAY)\\b)", habit = true) { (name), today -> weekday(name, today) },
        Rule("\\b(last|past|this) weekend\\b") { (which), today -> weekend(which != "this", today) },
        Rule("\\bthe weekend\\b", habit = true) { _, today -> weekend(false, today) },
    )

    /** Counts only if the question names nothing else, unlike "How was my day yesterday?" */
    private val WEAK_RULE = Regex("\\b(my|all|the (?:full|whole|entire)) $UNIT\\b(?! (?:i|that|when|with|without)\\b)")

    /** "Do I go more on the weekend?" does not ask about one weekend. */
    private val HABIT = Regex("\\b(?:do(?! i have\\b)|does|usually|typically|normally|generally|tend|weekdays?|during the week(?! (?:of|before)\\b))\\b")

    private const val AS_MUCH_AS = "as (?:much|many|often|frequently|long|little|few|high|low|good|bad)(?: \\w+){0,2} as"
    private const val MORE = "(?:more|less|fewer|higher|lower|longer|shorter|better|worse)"
    private val COMPARISON = Regex("\\b(?:compar\\w*|differ\\w*|versus|vs|against|than|same|$AS_MUCH_AS|$MORE\\b.*\\bor)\\b")
    private val COMPARED_WITH = Regex("\\b(?:with|versus|vs|against)\\b")
    private val CHANGE = Regex(
        "\\b(?:compar\\w*(?!.* by\\b)|trend\\w*|increas\\w*|decreas\\w*|chang\\w*|declin\\w*|reduc\\w*|risen|grown|dropped|fallen|(?:high|low|long|short)er|better|worse|" +
            "(?:ris|grow|dropp|fall)ing|(?:my|the) (?:\\w+ ){1,3}(?:rise|grow|drop|fall)|cut(?:ting)? (?:down|back)|" +
            "(?:go|goes|going|gone|went|am|is|are|was|were|been) (?:\\w+ ){0,3}(?:up|down)(?! to\\b))\\b",
    )

    /** "Did I smoke more this month?", but not "Did I smoke more after work this month?" */
    private val ASKS_FOR_MORE = Regex(
        "^(?:(?:so|and|but) )?(?:do|did|am|is|are|was|were|have|has|how (?:much|many|often)(?= (?:more|less|fewer)\\b))\\b.*\\b(?:more|less|fewer)\\b" +
            "(?: (?:times?|often|frequently|entries|visits?|sessions?|hits?|logs?|money|dollars|purchases?|cannabis|weed|pot|flower|thc|" +
            "poops?|stools?|bowel|movements?|bristol|type|[1-7]|pain|urgency|blood|mucus|straining|symptoms?|consumption|spending|" +
            "now|lately|recently|these|days|again|overall|total|so|far|or|more|less|fewer|on|in|the|this|since|for|during|over|of|it|and|did|have|had|i|my|" +
            "go|going|gone|went|spend|spent|smoke|smoked|vape|vaped|use|used|log|logged|record|recorded|buy|bought|make|made))*[ ?.!,]*\$",
    )

    /** Then something is compared with something else, and not a period with the one before it. */
    private val WITH_SOMETHING =
        Regex("\\b(?:than|versus|vs|against|same|or the|$AS_MUCH_AS|(?:compar\\w*|differ\\w*) (?:.* )?(?:to|with|and|or|between|from))\\b")
    private val WITH_THE_ONE_BEFORE = Regex(
        "\\b(?:than|versus|vs|against|as|to|with|and|or) (?:(?:in|on|during|for|is|my|the) )*" +
            "(?:usual|normal|before|(?:previous|prior|preceding|last|earlier)(?: (?:one|period|time))?|" +
            "(?:\\w+ ){0,2}(?:${UNIT}s?|weekend|$PART_OF_DAY|period|one) (?:before|prior|earlier))\\b" +
            "(?! (?!(?:in|on|during|for|over|this|the|and|or|of|that|now)\\b)[a-z])",
    )

    /** A period right after this is compared with the current one: "Did I smoke more than I did last week?" */
    private val COMPARED_WITH_NEXT = Regex(
        "(?:\\b(?:than|versus|vs|against|(?:compar\\w*|relative|similar) (?:to|with|against)|" +
            "(?:up|down) on|(?:up|down|chang\\w*|increas\\w*|decreas\\w*|differ\\w*) (?:from|over)|(?<!\\bat the )same)|(?<!\\bwell )\\bas) " +
            "(?:(?:what|how much|how many|how often|i|it|we|did|do|was|were|had|have|has|been|smoked|vaped|used|spent|bought|went|gone|" +
            "logged|recorded|during|for|over|from|back|as|at|time|period|same|$UNIT|days|dates?|point|the|in|on|of|last|this|past) )*\$",
    )

    /** "How has it changed since last month?" asks for the same, but "since Monday" is a period of its own. */
    private val CHANGED_SINCE = Regex("\\b(?:up|down|chang\\w*|differ\\w*|(?:in|de)creas\\w*|declin\\w*|reduc\\w*|improv\\w*|risen|grown|dropped|fallen)\\b.* since $LEAD_IN\$")

    /** "This time last month" ends where this month is now. "The same month last year" is a whole one. */
    private val SAME_TIME = Regex("\\b(?:this|same) (time|period|dates?|days?|point|week|month|quarter)" +
        "(?: (?:of|in|on|during|(?<=\\bsame \\w{3,7} )from))?(?: the)? \$")

    /** "Does smoking increase my frequency?" asks for a cause. */
    private val CAUSE = Regex("\\b(?:do|does|can|could|will|would) (?!i\\b).*\\b(?:chang|increas|decreas|reduc|improv)\\w* my\\b")

    // How a period is tied to the words around it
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
    fun find(question: String, today: LocalDate): AskedPeriod? = try {
        read(plain(question), today)
    } catch (_: DateTimeException) {
        AskedPeriod.Unclear
    }

    /** Whether a question that names no time asks for a change, as "Is my smoking going down?" does. */
    fun asksForChange(question: String): Boolean {
        val text = plain(question)
        // "Does it go up on Fridays?" does not.
        return comparesWithTheOneBefore(text, isHabit = HABIT.containsMatchIn(text))
    }

    /** [period] and the one before it, which is as long. Null if there is none before it. */
    fun withPeriodBefore(period: QueryPeriod, today: LocalDate): ComparedPeriods? {
        val days = when (period) {
            is QueryPeriod.LastDays -> rolling(period.days.toLong(), "day", today)
            is QueryPeriod.ExplicitDates -> Days(LocalDate.parse(period.start), LocalDate.parse(period.end))
            QueryPeriod.AllTime -> return null
        }
        return ComparedPeriods(name(days, today).copy(period = period), name(before(days, today), today))
    }

    private fun plain(question: String): String =
        question.lowercase(Locale.ROOT).replace('’', '\'').replace(SEPARATORS, " ").trim()
            .replace(DAYS_AFTER_MONTH, "\$1 \$2\$3\$1 \$4")
            .replace(DAYS_BEFORE_MONTH, "\$4 \$1\$2\$4 \$3")

    private fun read(text: String, today: LocalDate): AskedPeriod? {
        if (NAMED_DAY.containsMatchIn(text)) unclear()
        val compares = COMPARISON.containsMatchIn(text) || CHANGE.containsMatchIn(text)
        val one = whole(text, 0, today, compares)
        val days = one?.days ?: weak(text, today) ?: return AskedPeriod.Unclear.takeIf { UNKNOWN_TIME.containsMatchIn(text) }
        val two = if (one != null && compares) whole(text, one.place.last + 1, today, compares, comparedWith = days) else null
        if (two != null && next(text, two.place.last + 1, today) != null) return AskedPeriod.TooMany

        val before = if (one == null) "" else text.substring(0, one.place.first)
        val isNext = two == null && (COMPARED_WITH_NEXT.containsMatchIn(before) || (days.last < today && CHANGED_SINCE.containsMatchIn(before)))
        val isBefore = two == null && !isNext && comparesWithTheOneBefore(if (one == null) text else text.removeRange(one.place))
        val periods = when {
            // "The last 7 days" and "the previous 7 days" are the same days, unless they are compared.
            two != null && two.days.isSameAs(days) -> listOf(days, days.earlier?.invoke() ?: before(days, today))
            // "How did it change from October to November?" asks about November.
            two != null && FROM.containsMatchIn(before) && two.days.first > days.first -> listOf(two.days, days)
            two != null -> listOf(days, two.days)
            isNext -> current(days, today)
            isBefore -> listOf(days, before(days, today))
            else -> listOf(days)
        }
        return when {
            periods.any { it.first > today } -> AskedPeriod.Future
            periods.any { it.first.year < 2000 } -> AskedPeriod.Unclear
            else -> AskedPeriod.Known(name(periods.first(), today), periods.drop(1).singleOrNull()?.let { name(it, today) }, isBefore)
        }
    }

    private fun comparesWithTheOneBefore(text: String, isHabit: Boolean = false): Boolean = when {
        WITH_SOMETHING.containsMatchIn(text) -> WITH_THE_ONE_BEFORE.containsMatchIn(text)
        CAUSE.containsMatchIn(text) -> false
        else -> (!isHabit && CHANGE.containsMatchIn(text)) || ASKS_FOR_MORE.matches(text.replace(Regex(" +"), " "))
    }

    private fun weak(text: String, today: LocalDate): Days? = WEAK_RULE.find(text)?.takeUnless { HABIT.containsMatchIn(text) }?.let { match ->
        val (which, unit) = match.destructured
        if (which == "my") rolling(1, unit, today) else calendar(0, unit, today)
    }

    /** The first period from [start] on, with all words that belong to it: "since Monday" or "from October to December". */
    private fun whole(text: String, start: Int, today: LocalDate, isComparison: Boolean, comparedWith: Days? = null): Named? {
        val one = named(text, start, today) ?: return null
        val before = text.substring(0, one.place.first)
        val after = text.substring(one.place.last + 1)
        val from = FROM.containsMatchIn(before)
        val since = SINCE.containsMatchIn(before)
        val compares = isComparison && !from
        // "Compare this week to last week", but not "Compare November 1 to 15 with November 16 to 30"
        val comparesTo = compares && start == 0 && before.contains("compar") && !COMPARED_WITH.containsMatchIn(after)
        SAME_TIME.find(before)?.takeIf { isComparison }?.let { match ->
            return Named(one.place) { sameTime(match.groupValues[1], one.days, today, comparedWith) }
        }
        when {
            OTHER_DAYS_BEFORE.containsMatchIn(before) || OTHER_DAYS_AFTER.containsMatchIn(after) -> unclear()
            // "Late yesterday" is still yesterday: the apps count whole days.
            one.days.length > 1 && !from && !since && PART_BEFORE.containsMatchIn(before) -> unclear()
            !compares && UNIT_BEFORE_NEXT.containsMatchIn(after) -> unclear()
        }

        val other = named(text, one.place.last + 1, today)
        val between = if (other == null) "" else text.substring(one.place.last + 1, other.place.first)
        // "How did it change from October to November?", but not "from October 1st to October 15th"
        val areCompared = isComparison && from && other != null && one.days.length > 1 && other.days.length > 1
        val both = one.place.first..(other ?: one).place.last
        val whole = when {
            other == null || areCompared -> one
            (TO_NEXT.matches(between) && !comparesTo) || (from && AND_NEXT.matches(between)) -> return Named(both) { range(one.days, other.days) }
            compares -> one
            AND_NEXT.matches(between) -> Named(both) { both(one.days, other.days) }
            OTHER_DAYS_BEFORE.containsMatchIn(between) -> unclear()
            else -> one
        }
        val isUpToNow = (since && !(CHANGED_SINCE.containsMatchIn(before) && whole.days.isUnitBefore(today))) || UP_TO_NOW.containsMatchIn(after)
        return if (isUpToNow) Named(whole.place) { Days(whole.days.first, today) } else whole
    }

    /** The first period from [start] on, together with one that it lies in: "Monday last week". */
    private fun named(text: String, start: Int, today: LocalDate): Named? {
        val one = next(text, start, today) ?: return null
        val other = next(text, one.place.last + 1, today) ?: return one
        val isWithin = WITHIN_NEXT.matches(text.substring(one.place.last + 1, other.place.first))
        // "October, November and December"
        val isList = isWithin && one.days.length > 1 && one.days.unit != null && one.days.unit == other.days.unit
        return if (isWithin && !isList) Named(one.place.first..other.place.last) { within(one.days, other.days) } else one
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

    private fun Days.isSameAs(other: Days): Boolean = first == other.first && last == other.last

    /** Yesterday, or an earlier week, month, quarter or year. */
    private fun Days.isUnitBefore(today: LocalDate): Boolean = unit != null && last < today && (length > 1 || last == today.minusDays(1))

    private val Days.isWeekend: Boolean get() = length == 2L && first.dayOfWeek == DayOfWeek.SATURDAY && !rolling

    /** The current day, week, month, quarter or year, and the earlier one to compare it with. */
    private fun current(days: Days, today: LocalDate): List<Days> {
        val current = when {
            days.isWeekend && today.dayOfWeek >= DayOfWeek.SATURDAY -> weekend(false, today)
            days.unit != null -> calendar(0, days.unit, today)
            else -> null
        }
        return when {
            current != null && days.last < current.first -> listOf(current, days)
            // "Compared with the last 30 days" leaves open what is compared. The 30 days before them say most.
            days.rolling || current != null -> listOf(days, before(days, today))
            else -> unclear()
        }
    }

    /** What comes directly before: the week before, October before November, or as many days. */
    private fun before(days: Days, today: LocalDate): Days {
        val last = minOf(days.last, today)
        return when {
            days.unit != null && days.last >= today -> calendar(1, days.unit, today)
            days.unit != null -> calendar(1, days.unit, days.first)
                .copy(words = if (days.unit == "month" || days.unit == "year") null else Words("", "the ${days.unit} before"))
            days.isWeekend -> Days(days.first.minusWeeks(1), days.last.minusWeeks(1), words = Words("", "the weekend before"))
            days.first == last -> day(last.minusDays(1))
            else -> {
                val count = ChronoUnit.DAYS.between(days.first, last) + 1
                Days(days.first.minusDays(count), days.first.minusDays(1), words = Words("in ", "the $count days before"))
            }
        }
    }

    /**
     * "This time" or "the same month", in an [earlier] week, month, quarter or year. It means the same part
     * as [comparedWith], or as much as has passed of the current one.
     */
    private fun sameTime(what: String, earlier: Days, today: LocalDate, comparedWith: Days?): Days {
        val unit = earlier.unit ?: unclear()
        val step = step(unit)
        val count = step.between(earlier.first, calendar(0, unit, today).first)
        val part = comparedWith?.takeIf { it.length < earlier.length }
        val first = (part?.first ?: today).minus(count, step)
        val last = minOf(part?.last ?: today, today).minus(count, step)
        return when {
            what == "week" || what == "month" || what == "quarter" -> calendar(0, what, first).copy(words = null)
            what.startsWith("da") -> day(last)
            part != null -> Days(first, last, unit = part.unit)
            else -> Days(earlier.first, last, unit = unit)
        }
    }

    private fun name(days: Days, today: LocalDate): NamedPeriod {
        val (preposition, name) = days.words ?: words(days, today)
        return NamedPeriod(period(days, today), preposition, name)
    }

    private fun words(days: Days, today: LocalDate): Words {
        val last = minOf(days.last, today)
        val soFar = if (days.last >= today) "so far in " else "in "
        val isWhole = days.unit != null && calendar(0, days.unit, days.first).isSameAs(days)
        // The most recent November needs no year.
        val isLongAgo = days.first.plusYears(1) <= today.withDayOfMonth(if (days.unit == "month") 1 else today.dayOfMonth)
        fun date(date: LocalDate, withYear: Boolean = isLongAgo) = date.format(if (withYear) DATE_AND_YEAR else DATE)
        return when {
            days.first == today -> Words("so far ", "today")
            last == today.minusDays(1) && days.first == last -> Words("", "yesterday")
            days.first == last -> Words("on ", date(last))
            isWhole && days.unit == "week" -> Words("in ", "the week of ${date(days.first)}")
            isWhole && days.unit == "month" -> Words(soFar, days.first.format(if (isLongAgo) MONTH_AND_YEAR else MONTH_NAME))
            isWhole && days.unit == "year" -> Words(soFar, days.first.year.toString())
            last == today -> Words("since ", date(days.first))
            days.first.year != last.year -> Words("from ", "${date(days.first, withYear = true)} to ${date(last, withYear = true)}")
            days.first.month != last.month -> Words("from ", "${date(days.first, withYear = false)} to ${date(last)}")
            else -> Words("from ", "${date(days.first, withYear = false)} to ${last.dayOfMonth}" + if (isLongAgo) ", ${last.year}" else "")
        }
    }

    private val DATE = DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH)
    private val DATE_AND_YEAR = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)
    private val MONTH_NAME = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH)
    private val MONTH_AND_YEAR = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH)

    private fun day(date: LocalDate) = Days(date, date, unit = "day")

    /** The day, week, month, quarter or year that is [count] before the current one. */
    private fun calendar(count: Long, unit: String, today: LocalDate): Days {
        val step = step(unit)
        val (name, current) = when (step) {
            ChronoUnit.DAYS -> "day" to today
            ChronoUnit.WEEKS -> "week" to today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            ChronoUnit.MONTHS -> "month" to today.withDayOfMonth(1)
            ChronoUnit.YEARS -> "year" to today.withDayOfYear(1)
            else -> "quarter" to today.with(IsoFields.DAY_OF_QUARTER, 1)
        }
        val first = current.minus(count, step)
        val words = when {
            name == "day" || count > 1 -> null
            count == 0L -> Words("so far ", "this $name")
            else -> Words("", "last $name")
        }
        return Days(first, first.plus(1, step).minusDays(1), unit = name, words = words)
    }

    private fun step(unit: String): TemporalUnit = when (unit.first()) {
        'd' -> ChronoUnit.DAYS
        'w' -> ChronoUnit.WEEKS
        'm' -> ChronoUnit.MONTHS
        'q' -> IsoFields.QUARTER_YEARS
        'y' -> ChronoUnit.YEARS
        else -> unclear()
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
        if (days <= 0) unclear()
        return Days(today.minusDays(days - 1), today, rolling = true, words = Words("in ", "the last $days days").takeIf { days > 1 })
    }

    private fun date(day: String, month: String, year: String, today: LocalDate): Days {
        val date = LocalDate.of(year(year, today), monthNumber(month), day.toInt())
        return if (year.isEmpty()) yearly(if (date > today) date.minusYears(1) else date) else day(date)
    }

    private fun yearly(date: LocalDate): Days = day(date).copy(earlier = { yearly(date.minusYears(1)) })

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

    private fun month(month: YearMonth): Days =
        Days(month.atDay(1), month.atEndOfMonth(), earlier = { month(month.minusYears(1)) }, unit = "month")

    private fun dayOfMonth(day: Int, month: YearMonth): Days =
        day(month.atDay(day)).copy(earlier = { dayOfMonth(day, month.minusMonths(1)) })

    private fun weekday(name: String, today: LocalDate): Days =
        weekly(today.with(TemporalAdjusters.previous(DayOfWeek.valueOf(name.uppercase(Locale.ROOT)))))
            .copy(words = Words("on ", name.replaceFirstChar { it.uppercaseChar() }))

    private fun weekly(date: LocalDate): Days = day(date).copy(earlier = { weekly(date.minusWeeks(1)) })

    /** On a Saturday or Sunday, "last weekend" is not the current one. */
    private fun weekend(last: Boolean, today: LocalDate): Days {
        val saturday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SATURDAY))
        val isNow = !last && today.dayOfWeek >= DayOfWeek.SATURDAY
        val first = if (last && today.dayOfWeek >= DayOfWeek.SATURDAY) saturday.minusWeeks(1) else saturday
        return Days(first, first.plusDays(1), words = if (isNow) Words("so far ", "this weekend") else Words("", "last weekend"))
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
