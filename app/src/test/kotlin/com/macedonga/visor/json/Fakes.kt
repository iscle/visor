package com.macedonga.visor.json

import com.macedonga.visor.data.assistant.Handset
import com.macedonga.visor.data.assistant.HandsetDone
import com.macedonga.visor.data.assistant.NowPlaying
import com.macedonga.visor.data.assistant.Phone
import com.macedonga.visor.data.assistant.PhoneDone
import com.macedonga.visor.domain.model.assistant.MediaControl

/** A phone that does nothing but write down what it was asked, as "name|argument|...". */
class FakePhone(val asked: MutableList<String> = ArrayList()) : Phone, Handset {
    private fun note(vararg what: Any) { asked += what.joinToString("|") }

    override suspend fun directions(destination: String, mode: String) = PhoneDone.Played("Maps").also { note("directions", destination, mode) }
    override suspend fun play(query: String, app: String) = PhoneDone.Played("Music", "A song").also { note("play", query, app) }
    override suspend fun control(control: MediaControl) = PhoneDone.Played("Music").also { note("control", control) }
    override fun nowPlaying() = NowPlaying.Known("Music", "A song", "Someone", true)
    override suspend fun call(who: String, kind: String, whatsApp: Boolean) = HandsetDone("Calling $who.").also { note("call", who, kind, whatsApp) }
    override suspend fun text(who: String, kind: String, message: String) = HandsetDone("Sent.").also { note("text", who, kind, message) }
    override suspend fun recentCalls(count: Int, missed: Boolean) = HandsetDone("No calls.").also { note("recentCalls", count, missed) }
    override suspend fun findPhone(stop: Boolean) = HandsetDone("Ringing.").also { note("findPhone", stop) }
    override suspend fun location() = HandsetDone("Via Roma 1").also { note("location") }
    override fun status() = HandsetDone("80%").also { note("status") }
    override suspend fun calendar(from: Int, days: Int) = HandsetDone("Nothing.").also { note("calendar", from, days) }
    override suspend fun weather(place: String, days: Int) = HandsetDone("Sunny.").also { note("weather", place, days) }
    override fun remind(what: String, at: Long?) = HandsetDone("Set.").also { note("remind", what, at ?: "none") }
    override fun reminders() = HandsetDone("None.").also { note("reminders") }
    override fun forgetReminder(what: String) = HandsetDone("Deleted.").also { note("forgetReminder", what) }
}
