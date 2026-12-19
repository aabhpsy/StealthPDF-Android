package com.stealthpdf.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDetailsTest {
    private fun found(text: String, vararg kinds: DetailKind, words: List<String> = emptyList()) =
        PersonalDetails.find(text, kinds.toSet(), words).map { text.substring(it.start, it.end) }

    @Test fun emailAndWebAddresses() {
        assertEquals(listOf("jane.doe+work@mail.example.org", "https://example.com/help"),
            found("Write to jane.doe+work@mail.example.org or see https://example.com/help.", DetailKind.EMAIL, DetailKind.WEB_ADDRESS))
    }

    @Test fun cardsMustPassLuhn() {
        assertEquals(listOf("4111 1111 1111 1111"), found("Card 4111 1111 1111 1111 ok", DetailKind.CARD))
        assertTrue(found("Card 4111 1111 1111 1112 ok", DetailKind.CARD).isEmpty())
    }

    @Test fun ibansMustPassMod97() {
        assertEquals(listOf("GB82 WEST 1234 5698 7654 32"), found("Pay GB82 WEST 1234 5698 7654 32 REF", DetailKind.BANK_ACCOUNT))
        assertEquals(listOf("DE89370400440532013000"), found("IBAN DE89370400440532013000.", DetailKind.BANK_ACCOUNT))
        assertTrue(found("Pay GB82 WEST 1234 5698 7654 33 now", DetailKind.BANK_ACCOUNT).isEmpty())
    }

    @Test fun phonesButNotAmountsOrDates() {
        assertEquals(listOf("+977 1 4412345", "(01) 441-2345"),
            found("Call +977 1 4412345 or (01) 441-2345. Total 1.234.567 and 98765.", DetailKind.PHONE))
        assertTrue(found("Signed 2026-12-19 here", DetailKind.PHONE).isEmpty())
    }

    @Test fun dates() {
        assertEquals(listOf("2026-12-19", "19 December 2026", "Dec 19, 2026", "19/12/2026"),
            found("2026-12-19, 19 December 2026, Dec 19, 2026 and 19/12/2026", DetailKind.DATE))
        assertTrue(found("Version 45/67/89", DetailKind.DATE).isEmpty())
    }

    @Test fun typedWordsIgnoreCase() {
        assertEquals(listOf("Ghimire", "GHIMIRE"), found("Mr Ghimire and GHIMIRE", DetailKind.WORDS, words = listOf("ghimire")))
    }

    @Test fun typedWordsAreWholeWordsWithAnySpacing() {
        assertTrue(found("a program here", DetailKind.WORDS, words = listOf("ram")).isEmpty())
        assertEquals(listOf("Aabhash  Ghimire"), found("By Aabhash  Ghimire.", DetailKind.WORDS, words = listOf("aabhash ghimire")))
    }

    @Test fun statementColumnsAreNotPhones() {
        assertTrue(found("1 500.00 2 300.00", DetailKind.PHONE).isEmpty())
        assertTrue(found("Paid 2026-12-19 12:30 today", DetailKind.PHONE).isEmpty())
    }

    @Test fun overlapsKeepTheLongest() {
        val hits = PersonalDetails.find("4111-1111-1111-1111", setOf(DetailKind.CARD, DetailKind.PHONE))
        assertEquals(1, hits.size)
        assertEquals(DetailKind.CARD, hits[0].kind)
    }
}
