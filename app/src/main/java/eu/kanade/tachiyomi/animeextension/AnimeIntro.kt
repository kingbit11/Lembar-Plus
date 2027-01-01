package eu.kanade.tachiyomi.animeextension

import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.TimeStamp

private val introName = Regex("""\b(op|opening|intro)\b""", RegexOption.IGNORE_CASE)

internal fun TimeStamp.isIntro() = when (type) {
    ChapterType.Opening, ChapterType.MixedOp, ChapterType.Recap -> true
    ChapterType.Ending -> false
    ChapterType.Other -> introName.containsMatchIn(name)
}

internal operator fun TimeStamp.contains(position: Long) = position >= start * 1000 && position < end * 1000
