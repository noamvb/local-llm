package com.noamv.localllm.orchestrator

import com.noamv.localllm.contract.v2.FactEvidence
import java.util.Locale

internal val SECONDS_PER_UNIT = mapOf("seconds" to 1, "minutes" to 60, "hours" to 60 * 60, "days" to 24 * 60 * 60)

/**
 * "5 minutes". The apps send a length of time as a plain number and its unit, and a "5" alone says nothing.
 * "Active logging days" has the unit in its name already.
 */
internal fun FactEvidence.valueWithTimeUnit(): String {
    val name = unit?.takeIf { it in SECONDS_PER_UNIT && it !in displayLabel.lowercase(Locale.ROOT) } ?: return displayValue
    return "$displayValue ${if (displayValue == "1") name.removeSuffix("s") else name}"
}
