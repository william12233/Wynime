package tw.wynime.sources.huangguo

/**
 * Minimal JSON reader for the site API responses. Values map to
 * `Map<String, Any?>`, `List<Any?>`, `String`, `Double`, `Boolean` or null.
 * The plugin artifact carries no JSON library, so responses are parsed here
 * instead of being matched with field regexes (nested objects reuse field
 * names such as `id`).
 */
internal object HuangguoJson {
    fun parse(text: String): Any? {
        val parser = Parser(text)
        val value = parser.readValue()
        parser.skipWhitespace()
        require(parser.atEnd()) { "Trailing characters after JSON value" }
        return value
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index] in " \t\r\n") index++
        }

        fun readValue(): Any? {
            skipWhitespace()
            require(index < text.length) { "Unexpected end of JSON" }
            return when (val char = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> {
                    require(char == '-' || char.isDigit()) { "Unexpected character '$char' in JSON" }
                    readNumber()
                }
            }
        }

        private fun readObject(): Map<String, Any?> {
            expect('{')
            val result = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (consume('}')) return result
            while (true) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                expect(':')
                result[key] = readValue()
                skipWhitespace()
                if (consume('}')) return result
                expect(',')
            }
        }

        private fun readArray(): List<Any?> {
            expect('[')
            val result = mutableListOf<Any?>()
            skipWhitespace()
            if (consume(']')) return result
            while (true) {
                result += readValue()
                skipWhitespace()
                if (consume(']')) return result
                expect(',')
            }
        }

        private fun readString(): String {
            expect('"')
            val builder = StringBuilder()
            while (index < text.length) {
                when (val char = text[index++]) {
                    '"' -> return builder.toString()
                    '\\' -> {
                        require(index < text.length) { "Unterminated JSON escape" }
                        when (val escape = text[index++]) {
                            '"' -> builder.append('"')
                            '\\' -> builder.append('\\')
                            '/' -> builder.append('/')
                            'b' -> builder.append('\b')
                            'f' -> builder.append('\u000C')
                            'n' -> builder.append('\n')
                            'r' -> builder.append('\r')
                            't' -> builder.append('\t')
                            'u' -> {
                                require(index + 4 <= text.length) { "Truncated JSON unicode escape" }
                                builder.append(text.substring(index, index + 4).toInt(16).toChar())
                                index += 4
                            }
                            else -> throw IllegalArgumentException("Invalid JSON escape '\\$escape'")
                        }
                    }
                    else -> builder.append(char)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun readNumber(): Double {
            val start = index
            while (index < text.length && text[index] in "-+0123456789.eE") index++
            return text.substring(start, index).toDouble()
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            require(text.startsWith(literal, index)) { "Invalid JSON literal" }
            index += literal.length
            return value
        }

        private fun expect(char: Char) {
            require(index < text.length && text[index] == char) { "Expected '$char' in JSON" }
            index++
        }

        private fun consume(char: Char): Boolean {
            if (index < text.length && text[index] == char) {
                index++
                return true
            }
            return false
        }
    }
}

internal fun Any?.asObject(): Map<String, Any?> =
    (this as? Map<*, *>)?.entries?.associate { (key, value) -> key.toString() to value } ?: emptyMap()

internal fun Any?.asArray(): List<Any?> = this as? List<*> ?: emptyList()

internal fun Any?.asString(): String? = (this as? String)?.takeIf(String::isNotBlank)

internal fun Any?.asInt(): Int? = when (this) {
    is Double -> toInt()
    is String -> trim().toIntOrNull() ?: trim().toDoubleOrNull()?.toInt()
    else -> null
}
