package com.macedonga.visor.presentation.home

import android.content.Context
import android.content.res.Resources
import android.text.format.DateUtils
import com.macedonga.visor.R

/** When a moment was: "Yesterday, 18:42". */
fun momentDay(context: Context, at: Long, now: Long = System.currentTimeMillis()): String =
    (DateUtils.getRelativeTimeSpanString(at, now, DateUtils.DAY_IN_MILLIS).toString() +
            ", " + DateUtils.formatDateTime(
        context,
        at,
        DateUtils.FORMAT_SHOW_TIME
    )).replaceFirstChar { it.titlecase() }

/** "3 photos", "2 videos": the counts that are not zero. */
fun countWords(resources: Resources, photos: Int, videos: Int): List<String> = listOfNotNull(
    photos.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_photos, it, it) },
    videos.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.home_videos, it, it) },
)
