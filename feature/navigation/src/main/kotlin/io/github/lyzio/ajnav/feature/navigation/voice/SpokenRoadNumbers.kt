package io.github.lyzio.ajnav.feature.navigation.voice

/**
 * T1 (design §4.7 C): rewrites road and junction numbers before they are spoken, so text-to-speech
 * doesn't read them as dates or decimals ("E6.01" was read as "6th January").
 *
 * Swedish: "E6.01" → "E sex noll ett", "E6" → "E sex", "väg 108" → "väg hundraåtta".
 * English: "E6.01" → "E six zero one", "E22" → "E twenty-two", "road 108" stays a number.
 *
 * Works on plain text and on SSML: only the text between tags is changed.
 */
object SpokenRoadNumbers {

    /** European/national road numbers with an optional junction part: E6, E6.01, E 22, N 4. */
    private val roadRef = Regex("""(?<![\p{L}\p{N}.])([EN])\s?(\d{1,3})(?:\.(\d{1,3}))?(?![\p{L}\p{N}]|\.\d)""")

    /** Swedish "väg 108", "riksväg 40", "länsväg 1050", "Väg 27". */
    private val swedishRoad = Regex("""(?i)\b(väg|riksväg|länsväg|rv|lv)\s+(\d{1,4})\b""")

    private val tag = Regex("<[^>]*>")

    fun rewrite(text: String, languageTag: String?): String {
        val swedish = languageTag?.lowercase()?.startsWith("sv") == true
        val out = StringBuilder()
        var last = 0
        for (m in tag.findAll(text)) {
            out.append(rewritePlain(text.substring(last, m.range.first), swedish))
            out.append(m.value)
            last = m.range.last + 1
        }
        out.append(rewritePlain(text.substring(last), swedish))
        return out.toString()
    }

    private fun rewritePlain(s: String, swedish: Boolean): String {
        var r = roadRef.replace(s) { m ->
            val letter = m.groupValues[1]
            val number = m.groupValues[2].toInt()
            val junction = m.groupValues[3]
            buildString {
                append(letter).append(' ')
                append(if (swedish) SwedishNumbers.say(number) else EnglishNumbers.say(number))
                if (junction.isNotEmpty()) {
                    junction.forEach { d -> append(' ').append(if (swedish) SwedishNumbers.digit(d) else EnglishNumbers.digit(d)) }
                }
            }
        }
        if (swedish) {
            r = swedishRoad.replace(r) { m ->
                val word = when (m.groupValues[1].lowercase()) {
                    "rv" -> "riksväg"
                    "lv" -> "länsväg"
                    else -> m.groupValues[1]
                }
                "$word ${SwedishNumbers.say(m.groupValues[2].toInt())}"
            }
        }
        return r
    }
}

/** Swedish number words, 0–9999 ("hundraåtta", "tusenfemtio", "tjugotvå"). */
object SwedishNumbers {
    private val ones = listOf("noll", "ett", "två", "tre", "fyra", "fem", "sex", "sju", "åtta", "nio")
    private val teens = listOf("tio", "elva", "tolv", "tretton", "fjorton", "femton", "sexton", "sjutton", "arton", "nitton")
    private val tens = listOf("", "", "tjugo", "trettio", "fyrtio", "femtio", "sextio", "sjuttio", "åttio", "nittio")

    fun digit(c: Char): String = ones[c - '0']

    fun say(n: Int): String {
        require(n in 0..9999)
        if (n < 10) return ones[n]
        if (n < 20) return teens[n - 10]
        if (n < 100) return tens[n / 10] + if (n % 10 == 0) "" else ones[n % 10]
        if (n < 1000) {
            val h = n / 100
            val rest = n % 100
            return (if (h == 1) "hundra" else ones[h] + "hundra") + if (rest == 0) "" else say(rest)
        }
        val t = n / 1000
        val rest = n % 1000
        return (if (t == 1) "tusen" else ones[t] + "tusen") + if (rest == 0) "" else say(rest)
    }
}

/** English number words, 0–9999. */
object EnglishNumbers {
    private val ones = listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
    private val teens = listOf("ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen")
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    fun digit(c: Char): String = ones[c - '0']

    fun say(n: Int): String {
        require(n in 0..9999)
        if (n < 10) return ones[n]
        if (n < 20) return teens[n - 10]
        if (n < 100) return tens[n / 10] + if (n % 10 == 0) "" else "-" + ones[n % 10]
        if (n < 1000) return ones[n / 100] + " hundred" + if (n % 100 == 0) "" else " " + say(n % 100)
        return say(n / 1000) + " thousand" + if (n % 1000 == 0) "" else " " + say(n % 1000)
    }
}
