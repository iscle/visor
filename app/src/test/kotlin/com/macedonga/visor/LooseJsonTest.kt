package com.macedonga.visor

import com.macedonga.visor.domain.util.LooseBoolean
import com.macedonga.visor.domain.util.LooseInt
import com.macedonga.visor.domain.util.LooseList
import com.macedonga.visor.domain.util.LooseLong
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

class LooseJsonTest {
    @Serializable
    private data class Entry(val id: String)

    @Serializable
    private data class Reply(
        @Serializable(LooseString::class) val text: String = "-",
        @Serializable(LooseString::class) val maybe: String? = null,
        @Serializable(LooseInt::class) val count: Int = 7,
        @Serializable(LooseLong::class) val at: Long? = null,
        @Serializable(LooseBoolean::class) val on: Boolean = true,
        @Serializable(LooseList::class) val list: List<Entry> = emptyList(),
    )

    private fun read(json: String) = VisorJson.decodeFromString<Reply>(json)

    @Test fun `values of another type are read as what was meant`() {
        assertEquals(Reply("12", "true", 12, 1, false), read("""{"text":12,"maybe":true,"count":"12","at":1.9,"on":"FALSE"}"""))
        assertEquals(Reply("""{"a":1}""", count = 0), read("""{"text":{"a":1},"count":"many"}"""))
    }

    @Test fun `a null is what a missing value is`() {
        assertEquals(Reply(), read("""{"text":null,"maybe":null,"count":null,"at":null,"on":null,"list":null,"unknown":1}"""))
    }

    @Test fun `a list loses only what does not read`() {
        assertEquals(listOf(Entry("a"), Entry("b")), read("""{"list":[{"id":"a"},null,3,{},{"id":"b"}]}""").list)
        assertEquals(emptyList<Entry>(), read("""{"list":{"id":"a"}}""").list)
    }

    @Test fun `nulls are left out, defaults are written`() {
        assertEquals("""{"text":"-","count":7,"on":true,"list":[]}""", VisorJson.encodeToString(Reply()))
    }
}
