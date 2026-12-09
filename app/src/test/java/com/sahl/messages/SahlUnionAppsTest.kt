package com.sahl.messages

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class SahlUnionAppsTest {
    @Test fun excludesSelfDeduplicatesAndSorts() {
        val self = SahlUnionApps.Member("self", "Messages", 30)
        val dynamic = SahlUnionApps.Member("new", "New", 10)
        val fallback = SahlUnionApps.Member("new", "Old", 99)
        val b = SahlUnionApps.Member("b", "Beta", 20)
        val a = SahlUnionApps.Member("a", "Alpha", 20)
        assertEquals(listOf(dynamic, a, b), SahlUnionApps.sortedMembers(
            listOf(self, b, dynamic), listOf(fallback, a), "self", Locale.ENGLISH
        ))
    }

    @Test fun tiesHaveStablePackageOrder() {
        val a = SahlUnionApps.Member("a", "Same", 10)
        val b = SahlUnionApps.Member("b", "Same", 10)
        assertEquals(listOf(a, b), SahlUnionApps.sortedMembers(listOf(b, a), emptyList(), "self", Locale.ENGLISH))
    }
}
