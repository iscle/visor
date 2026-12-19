package com.macedonga.visor.domain.model.display

/** One captions session's turns, named by when it began. */
data class SavedCaptions(val session: Long, val lines: List<CaptionLine>)
