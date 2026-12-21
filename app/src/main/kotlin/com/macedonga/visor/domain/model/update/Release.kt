package com.macedonga.visor.domain.model.update

import kotlinx.serialization.Serializable

/** A release on GitHub, and where its APK downloads from. */
// Saved under these names: a field renamed is a setting lost.
@Serializable
data class Release(val version: String, val url: String)

/** 1.2.10 against 1.2.9 by number; a release is newer than its own pre-releases (1.2.0-beta.1). */
internal fun String.newerThan(b: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(this)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return '-' !in this && '-' in b
}
