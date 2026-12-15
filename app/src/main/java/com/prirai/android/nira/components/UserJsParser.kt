package com.prirai.android.nira.components

/**
 * Minimal reader/writer for Mozilla `user.js` files: `user_pref("name", value);` statements.
 * Comments (`//`, `/* */`) are skipped; string contents are never mistaken for comments.
 */
object UserJsParser {

    /** [prefs] holds the last value per key; [repeated] every distinct value seen for keys declared more than once. */
    class Result(
        val prefs: LinkedHashMap<String, String>,
        val repeated: Map<String, List<String>>,
    )

    fun parse(text: String): Result {
        val seen = LinkedHashMap<String, MutableList<String>>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                text.startsWith("//", i) -> i = text.indexOf('\n', i).let { if (it < 0) n else it + 1 }
                text.startsWith("/*", i) -> i = text.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                c == '"' || c == '\'' -> i = skipString(text, i)
                text.startsWith("user_pref", i) -> {
                    val end = readPref(text, i + "user_pref".length, seen)
                    i = if (end > i) end else i + 1
                }
                else -> i++
            }
        }
        val prefs = LinkedHashMap<String, String>()
        val repeated = LinkedHashMap<String, List<String>>()
        for ((k, values) in seen) {
            prefs[k] = values.last()
            val distinct = values.distinct()
            if (distinct.size > 1) repeated[k] = distinct
        }
        return Result(prefs, repeated)
    }

    fun render(prefs: Map<String, String>): String = buildString {
        for ((k, v) in prefs) {
            append("user_pref(\"").append(escape(k)).append("\", ").append(v).append(");\n")
        }
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun skipString(text: String, start: Int): Int {
        val quote = text[start]
        var i = start + 1
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i += 2
                quote -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return text.length
    }

    /** Reads `("key", value)` after the `user_pref` keyword. Returns the end index, or -1 if malformed. */
    private fun readPref(text: String, from: Int, out: MutableMap<String, MutableList<String>>): Int {
        var i = skipSpace(text, from)
        if (i >= text.length || text[i] != '(') return -1
        i = skipSpace(text, i + 1)
        if (i >= text.length || (text[i] != '"' && text[i] != '\'')) return -1
        val keyEnd = skipString(text, i)
        val key = unquote(text.substring(i, keyEnd))
        i = skipSpace(text, keyEnd)
        if (i >= text.length || text[i] != ',') return -1
        val valueStart = i + 1
        i = valueStart
        var depth = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '"' || c == '\'') {
                i = skipString(text, i)
                continue
            }
            if (c == '(') depth++
            if (c == ')') {
                if (depth == 0) break
                depth--
            }
            i++
        }
        if (i >= text.length) return -1
        val value = text.substring(valueStart, i).trim()
        if (value.isEmpty()) return -1
        out.getOrPut(key) { mutableListOf() }.add(value)
        return i + 1
    }

    private fun skipSpace(text: String, from: Int): Int {
        var i = from
        while (i < text.length && text[i].isWhitespace()) i++
        return i
    }

    private fun unquote(quoted: String): String {
        val body = quoted.removeSurrounding(quoted.take(1))
        return body.replace("\\\"", "\"").replace("\\'", "'").replace("\\\\", "\\")
    }
}
