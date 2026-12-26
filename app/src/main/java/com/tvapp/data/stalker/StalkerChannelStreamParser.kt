package com.tvapp.data.stalker

import java.io.BufferedReader
import java.io.Reader

/**
 * Pure-Kotlin, zero-dependency streaming JSON parser for Stalker's `get_all_channels`
 * response (which can exceed 11 MB / 10,900+ channels on real providers like GloTV).
 * Uses O(1) memory per channel and works identically on Android and JVM unit tests.
 */
object StalkerChannelStreamParser {

    fun parse(reader: Reader, portalOrigin: String = ""): List<StalkerChannel> {
        val br = if (reader is BufferedReader) reader else BufferedReader(reader, 16 * 1024)
        val scanner = JsonStreamScanner(br)
        val channels = mutableListOf<StalkerChannel>()

        // Advance to `"js"` or directly into a `"data"` array of channel objects
        scanner.skipWhitespace()
        if (scanner.peek() != '{'.code) return emptyList()
        scanner.readChar() // '{'

        while (true) {
            scanner.skipWhitespace()
            val c = scanner.peek()
            if (c == -1 || c == '}'.code) break
            if (c == ','.code) {
                scanner.readChar()
                continue
            }
            val key = scanner.readString() ?: break
            scanner.expectColon()
            if (key == "js") {
                parseJsValue(scanner, channels, portalOrigin)
            } else {
                scanner.skipValue()
            }
        }
        return channels
    }

    private fun parseJsValue(
        scanner: JsonStreamScanner,
        out: MutableList<StalkerChannel>,
        portalOrigin: String
    ) {
        scanner.skipWhitespace()
        when (scanner.peek()) {
            '['.code -> parseChannelArray(scanner, out, portalOrigin)
            '{'.code -> {
                scanner.readChar()
                while (true) {
                    scanner.skipWhitespace()
                    val c = scanner.peek()
                    if (c == -1 || c == '}'.code) {
                        if (c == '}'.code) scanner.readChar()
                        break
                    }
                    if (c == ','.code) {
                        scanner.readChar()
                        continue
                    }
                    val key = scanner.readString() ?: break
                    scanner.expectColon()
                    if (key == "data") {
                        parseChannelArray(scanner, out, portalOrigin)
                    } else {
                        scanner.skipValue()
                    }
                }
            }
            else -> scanner.skipValue()
        }
    }

    private fun parseChannelArray(
        scanner: JsonStreamScanner,
        out: MutableList<StalkerChannel>,
        portalOrigin: String
    ) {
        scanner.skipWhitespace()
        if (scanner.peek() != '['.code) {
            scanner.skipValue()
            return
        }
        scanner.readChar() // '['
        while (true) {
            scanner.skipWhitespace()
            val c = scanner.peek()
            if (c == -1 || c == ']'.code) {
                if (c == ']'.code) scanner.readChar()
                break
            }
            if (c == ','.code) {
                scanner.readChar()
                continue
            }
            if (c == '{'.code) {
                parseChannelObject(scanner, portalOrigin)?.let { out.add(it) }
            } else {
                scanner.skipValue()
            }
        }
    }

    private fun parseChannelObject(
        scanner: JsonStreamScanner,
        portalOrigin: String
    ): StalkerChannel? {
        scanner.readChar() // '{'
        var id = ""
        var name = ""
        var number = 0
        var cmd = ""
        var genreId = ""
        var logo = ""
        var archive = false

        while (true) {
            scanner.skipWhitespace()
            val c = scanner.peek()
            if (c == -1 || c == '}'.code) {
                if (c == '}'.code) scanner.readChar()
                break
            }
            if (c == ','.code) {
                scanner.readChar()
                continue
            }
            val key = scanner.readString() ?: break
            scanner.expectColon()
            when (key) {
                "id" -> id = scanner.readScalarAsString()
                "name" -> name = scanner.readScalarAsString()
                "number" -> number = scanner.readScalarAsString().toIntOrNull() ?: 0
                "cmd" -> cmd = scanner.readScalarAsString()
                "tv_genre_id" -> genreId = scanner.readScalarAsString()
                "logo" -> logo = scanner.readScalarAsString()
                "enable_tv_archive" -> {
                    val v = scanner.readScalarAsString().trim().lowercase()
                    archive = v == "1" || v == "true"
                }
                else -> scanner.skipValue()
            }
        }

        if (id.isBlank() || name.isBlank()) return null
        return StalkerChannel(
            id = id,
            name = name,
            number = number,
            cmd = cmd,
            genreId = genreId,
            logoUrl = StreamUrlCleaner.resolvePosterUrl(logo, portalOrigin),
            hasArchive = archive
        )
    }

    private class JsonStreamScanner(private val br: BufferedReader) {
        private var pushed: Int = -2

        fun peek(): Int {
            if (pushed == -2) pushed = br.read()
            return pushed
        }

        fun readChar(): Int {
            if (pushed != -2) {
                val c = pushed
                pushed = -2
                return c
            }
            return br.read()
        }

        fun skipWhitespace() {
            while (true) {
                val c = peek()
                if (c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code) {
                    readChar()
                } else {
                    break
                }
            }
        }

        fun expectColon() {
            skipWhitespace()
            if (peek() == ':'.code) readChar()
        }

        fun readString(): String? {
            skipWhitespace()
            if (peek() != '"'.code) return null
            readChar() // opening '"'
            val sb = StringBuilder(32)
            while (true) {
                val c = readChar()
                if (c == -1 || c == '"'.code) break
                if (c == '\\'.code) {
                    val esc = readChar()
                    if (esc == -1) break
                    when (esc) {
                        '"'.code -> sb.append('"')
                        '\\'.code -> sb.append('\\')
                        '/'.code -> sb.append('/')
                        'b'.code -> sb.append('\b')
                        'f'.code -> sb.append('\u000C')
                        'n'.code -> sb.append('\n')
                        'r'.code -> sb.append('\r')
                        't'.code -> sb.append('\t')
                        'u'.code -> {
                            val hex = CharArray(4)
                            var ok = true
                            for (i in 0..3) {
                                val hc = readChar()
                                if (hc == -1) {
                                    ok = false
                                    break
                                }
                                hex[i] = hc.toChar()
                            }
                            if (ok) {
                                String(hex).toIntOrNull(16)?.let { sb.append(it.toChar()) }
                            }
                        }
                        else -> sb.append(esc.toChar())
                    }
                } else {
                    sb.append(c.toChar())
                }
            }
            return sb.toString()
        }

        fun readScalarAsString(): String {
            skipWhitespace()
            return when (peek()) {
                '"'.code -> readString().orEmpty()
                '{'.code, '['.code -> {
                    skipValue()
                    ""
                }
                else -> {
                    val sb = StringBuilder(16)
                    while (true) {
                        val c = peek()
                        if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code ||
                            c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code
                        ) break
                        sb.append(readChar().toChar())
                    }
                    val s = sb.toString()
                    if (s == "null") "" else s
                }
            }
        }

        fun skipValue() {
            skipWhitespace()
            when (peek()) {
                '"'.code -> skipString()
                '{'.code -> skipContainer('{'.code, '}'.code)
                '['.code -> skipContainer('['.code, ']'.code)
                else -> {
                    while (true) {
                        val c = peek()
                        if (c == -1 || c == ','.code || c == '}'.code || c == ']'.code ||
                            c == ' '.code || c == '\t'.code || c == '\n'.code || c == '\r'.code
                        ) break
                        readChar()
                    }
                }
            }
        }

        private fun skipString() {
            readChar() // opening '"'
            while (true) {
                val c = readChar()
                if (c == -1 || c == '"'.code) break
                if (c == '\\'.code) readChar()
            }
        }

        private fun skipContainer(open: Int, close: Int) {
            readChar() // open
            var depth = 1
            while (depth > 0) {
                val c = readChar()
                if (c == -1) break
                when (c) {
                    '"'.code -> {
                        // Consume quoted string inside skipped container
                        while (true) {
                            val sc = readChar()
                            if (sc == -1 || sc == '"'.code) break
                            if (sc == '\\'.code) readChar()
                        }
                    }
                    open -> depth++
                    close -> depth--
                }
            }
        }
    }
}
