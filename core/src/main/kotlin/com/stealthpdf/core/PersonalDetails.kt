package com.stealthpdf.core

/** Kinds of thing the redaction finder looks for. */
enum class DetailKind(val label: String) {
    WORDS("Your words"),
    EMAIL("Email address"),
    PHONE("Phone number"),
    CARD("Card number"),
    BANK_ACCOUNT("Bank account (IBAN)"),
    DATE("Date"),
    WEB_ADDRESS("Web address"),
}

/** A stretch of text that matched: where it starts, how long it is and what it is. */
data class DetailHit(val start: Int, val length: Int, val kind: DetailKind) {
    val end get() = start + length
}

/**
 * Finds personal details in plain text: email and web addresses, phone numbers, card numbers
 * (checked with Luhn), IBANs (checked with mod 97) and dates, plus any words the person typed.
 * Idea borrowed from Darkline's pattern finder; written fresh for StealthPDF.
 */
object PersonalDetails {
    private val email = Regex("""(?<![\w.+-])[A-Za-z0-9][A-Za-z0-9._%+-]*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\.[A-Za-z]{2,}""")
    private val url = Regex("""(?<![\w@])(?:https?://|www\.)[^\s<>"]+""", RegexOption.IGNORE_CASE)
    // Digits split by single spaces, dashes, dots or brackets; at most 24 characters, so columns of
    // figures don't join into one "number".
    private val digitRun = Regex("""(?<![\w])\+?\(?\d(?:[\d().\-]| (?=[\d(])){5,22}\d(?![\w])""")
    private val iban = Regex("""(?<![A-Za-z0-9])[A-Z]{2}\d{2}(?:[ ]?[A-Z0-9]){11,30}(?![A-Za-z0-9])""")
    private const val MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"
    private val date = Regex(
        "(?<![\\w])(?:" +
            "\\d{4}-\\d{1,2}-\\d{1,2}" +
            "|\\d{1,2}[/.\\-]\\d{1,2}[/.\\-](?:\\d{4}|\\d{2})" +
            "|\\d{1,2}(?:st|nd|rd|th)?\\s+$MONTH\\.?,?\\s+\\d{4}" +
            "|$MONTH\\.?\\s+\\d{1,2}(?:st|nd|rd|th)?,?\\s+\\d{4}" +
            ")(?![\\w])", RegexOption.IGNORE_CASE)

    /** Every match of the kinds asked for. Overlaps are settled by keeping the longest. */
    fun find(text: String, kinds: Set<DetailKind>, words: Collection<String> = emptyList()): List<DetailHit> {
        val hits = ArrayList<DetailHit>()
        if (text.isEmpty()) return hits
        if (DetailKind.WORDS in kinds) {
            // Whole words only ("Ram" doesn't match inside "program"), any spacing between them.
            for (w in words.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }) {
                val pattern = w.split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
                Regex("(?<![\\p{L}\\d])$pattern(?![\\p{L}\\d])", RegexOption.IGNORE_CASE)
                    .findAll(text).forEach { hits += DetailHit(it.range.first, it.value.length, DetailKind.WORDS) }
            }
        }
        if (DetailKind.EMAIL in kinds) email.findAll(text).forEach { hits += DetailHit(it.range.first, it.value.length, DetailKind.EMAIL) }
        if (DetailKind.WEB_ADDRESS in kinds) url.findAll(text).forEach {
            val len = trimEnd(text, it.range.first, it.value.length)
            if (len > 4) hits += DetailHit(it.range.first, len, DetailKind.WEB_ADDRESS)
        }
        if (DetailKind.BANK_ACCOUNT in kinds) iban.findAll(text).forEach {
            // The pattern can run on into a following word in capitals, so drop trailing groups until it checks out.
            var v = it.value
            while (!isIban(v)) {
                val sp = v.lastIndexOf(' ')
                if (sp < 15) { v = ""; break }
                v = v.substring(0, sp)
            }
            if (v.isNotEmpty()) hits += DetailHit(it.range.first, v.length, DetailKind.BANK_ACCOUNT)
        }
        if (DetailKind.DATE in kinds) date.findAll(text).forEach {
            if (plausibleDate(it.value)) hits += DetailHit(it.range.first, it.value.length, DetailKind.DATE)
        }
        if (DetailKind.CARD in kinds || DetailKind.PHONE in kinds) digitRun.findAll(text).forEach {
            val len = trimEnd(text, it.range.first, it.value.length)
            val run = text.substring(it.range.first, it.range.first + len)
            val digits = run.filter(Char::isDigit)
            if (DetailKind.CARD in kinds && digits.length in 13..19 && isLuhn(digits) && '(' !in run && !run.startsWith("+"))
                hits += DetailHit(it.range.first, len, DetailKind.CARD)
            else if (DetailKind.PHONE in kinds && looksLikePhone(run, digits))
                hits += DetailHit(it.range.first, len, DetailKind.PHONE)
        }
        return settle(hits)
    }

    private fun settle(hits: List<DetailHit>): List<DetailHit> {
        val kept = ArrayList<DetailHit>()
        for (h in hits.sortedWith(compareByDescending<DetailHit> { it.length }.thenBy { it.start }))
            if (kept.none { h.start < it.end && it.start < h.end }) kept += h
        return kept.sortedBy { it.start }
    }

    private fun trimEnd(text: String, start: Int, length: Int): Int {
        var len = length
        while (len > 0 && ".,;:!?)]}'\"-".indexOf(text[start + len - 1]) >= 0) {
            if (text[start + len - 1] == ')' && text.indexOf('(', start) in start until start + len) break
            len--
        }
        return len
    }

    private fun looksLikePhone(run: String, digits: String): Boolean {
        if (digits.length !in 7..15) return false
        if (date.containsMatchIn(run)) return false
        // Money in columns (1 500.00 2 300.00) rather than a phone.
        if (Regex("""\.\d{2}(?: |$)""").containsMatchIn(run)) return false
        val separated = run.any { it == ' ' || it == '-' || it == '.' || it == '(' } || run.startsWith("+")
        if (!separated && digits.length < 10) return false
        if ('.' in run && ' ' !in run && '-' !in run && !run.startsWith("+")) return false
        return true
    }

    /** The Luhn check that payment card numbers pass. */
    fun isLuhn(digits: String): Boolean {
        var sum = 0
        var dbl = false
        for (i in digits.indices.reversed()) {
            var d = digits[i] - '0'
            if (d !in 0..9) return false
            if (dbl) { d *= 2; if (d > 9) d -= 9 }
            sum += d
            dbl = !dbl
        }
        return sum % 10 == 0 && digits.any { it != '0' }
    }

    /** The ISO 13616 mod-97 check that every IBAN passes. */
    fun isIban(value: String): Boolean {
        val s = value.filter { it != ' ' }.uppercase()
        if (s.length !in 15..34) return false
        var rem = 0
        for (c in s.substring(4) + s.substring(0, 4)) {
            rem = when (c) {
                in '0'..'9' -> (rem * 10 + (c - '0')) % 97
                in 'A'..'Z' -> (rem * 100 + (c - 'A' + 10)) % 97
                else -> return false
            }
        }
        return rem == 1
    }

    private fun plausibleDate(value: String): Boolean {
        val parts = value.split('/', '.', '-')
        if (parts.size == 3 && parts.all { p -> p.isNotEmpty() && p.all(Char::isDigit) }) {
            val (a, b, c) = parts.map { it.toInt() }
            if (parts[0].length == 4) return b in 1..12 && c in 1..31
            return (a in 1..31 && b in 1..12) || (a in 1..12 && b in 1..31)
        }
        return true
    }
}
