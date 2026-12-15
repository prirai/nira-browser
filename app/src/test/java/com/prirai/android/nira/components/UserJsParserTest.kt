package com.prirai.android.nira.components

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class UserJsParserTest {
    @Test
    fun parsesCommentsStringsAndRepeats() {
        val r = UserJsParser.parse(
            """
            // user_pref("ignored", 1);
            /* user_pref("ignored2", 1); */
            user_pref("a.b", "http://x//y");
            user_pref('c', true); // trailing
            user_pref("a.b", "z");
            """.trimIndent()
        )
        assertEquals(listOf("a.b", "c"), r.prefs.keys.toList())
        assertEquals("\"z\"", r.prefs["a.b"])
        assertEquals(listOf("\"http://x//y\"", "\"z\""), r.repeated["a.b"])
    }

    @Test
    fun parsesBundledFile() {
        val r = UserJsParser.parse(File("src/main/assets/user.js").readText())
        assertEquals(488, r.prefs.size)
        assertEquals(r.prefs, UserJsParser.parse(UserJsParser.render(r.prefs)).prefs)
    }
}
