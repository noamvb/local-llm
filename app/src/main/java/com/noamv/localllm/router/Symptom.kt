package com.noamv.localllm.router

import com.noamv.localllm.contract.v2.AppSource
import com.noamv.localllm.contract.v2.FactEvidence
import com.noamv.localllm.contract.v2.MetricId
import java.util.Locale

/**
 * What Poop Schedule records about symptoms. It rates the first three, and only notes the others as yes or no.
 *
 * [label] is the name of the symptom in a fact, such as "Average pain rating" or "blood symptom". [filter] is
 * Poop Schedule's name for the entries with a rated symptom. It has none for urgency.
 */
internal enum class Symptom(val label: String, val metric: MetricId, words: String, val filter: String? = null) {
    URGENCY("urgency", MetricId.POOP_RATING_AVERAGES, "urgency|urgent(?:ly)?|urges?"),
    PAIN("pain", MetricId.POOP_RATING_AVERAGES, "pain(?:s|ful|fully|less)?|hurt(?:s|ing)?", filter = "pain"),
    STRAINING("straining", MetricId.POOP_RATING_AVERAGES, "strain(?:ed|ing)|$TO_STRAIN", filter = "straining"),
    BLOOD("blood", MetricId.POOP_SYMPTOM_COUNTS, "bloody?|bleed(?:s|ing)?|bled"),
    MUCUS("mucus", MetricId.POOP_SYMPTOM_COUNTS, "muco?us"),

    // "Incomplete entries" are something else.
    INCOMPLETE_EVACUATION("incomplete evacuation", MetricId.POOP_SYMPTOM_COUNTS, "incomplete(?:ly)?(?! (?:entr|record|data))"),
    ;

    private val words = Regex("\\b(?:$words)\\b")

    fun isIn(fact: FactEvidence): Boolean =
        fact.metricId == metric.wireName && label in fact.displayLabel.lowercase(Locale.ROOT)

    companion object {
        private val ANY = Regex("\\bsymptoms?\\b")

        /** All of them if the question asks for symptoms in general. */
        fun askedIn(question: String): Set<Symptom> {
            val lower = question.lowercase(Locale.ROOT)
            return if (ANY.containsMatchIn(lower)) entries.toSet() else entries.filter { it.words.containsMatchIn(lower) }.toSet()
        }

        /**
         * Poop Schedule gives every symptom of a metric. The ones that the question does not ask for would look like
         * an answer. So would its other facts, such as the number of entries, if it has none about the [asked] ones.
         */
        fun select(facts: List<FactEvidence>, asked: Set<Symptom>): List<FactEvidence> = when {
            asked.isEmpty() -> facts
            facts.none { fact -> asked.any { it.isIn(fact) } } -> facts.filter { it.sourceApp != AppSource.POOP_SCHEDULE }
            else -> facts.filterNot { fact -> (entries - asked).any { it.isIn(fact) } }
        }
    }
}

/** "Did I strain?" or "Did I have to strain?", but not "Which strain did I use?" */
internal const val TO_STRAIN =
    "(?:i (?:(?:\\w+ly|ever|never|not|still|often|always|sometimes|last|even|also) )?|(?:have|had|having|need|needed) to )strain"
