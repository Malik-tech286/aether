package com.aether.app.engineeringlab.supply

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseCatalogTest {

    @Test
    fun `permissive licences need no action`() {
        listOf("MIT", "Apache-2.0", "BSD-3-Clause", "ISC", "Zlib").forEach { licence ->
            val classification = LicenseCatalog.classify(licence)
            assertEquals(licence, LicenseCategory.PERMISSIVE, classification.category)
            assertNull(LicenseCatalog.obligation(classification.category, Distribution.PLAY_STORE))
            assertFalse(LicenseCatalog.needsAction(classification.category, Distribution.PLAY_STORE))
        }
    }

    @Test
    fun `lgpl is weak copyleft and not mistaken for gpl`() {
        val classification = LicenseCatalog.classify("LGPL-3.0-only")
        assertEquals(LicenseCategory.WEAK_COPYLEFT, classification.category)
        assertNotNull(LicenseCatalog.obligation(classification.category, Distribution.PLAY_STORE))
    }

    @Test
    fun `gpl is strong copyleft and states the real obligation`() {
        val classification = LicenseCatalog.classify("GPL-3.0")
        assertEquals(LicenseCategory.STRONG_COPYLEFT, classification.category)
        val obligation = LicenseCatalog.obligation(classification.category, Distribution.PLAY_STORE)
        assertNotNull(obligation)
        assertTrue(obligation!!.contains("whole app"))
    }

    @Test
    fun `agpl is network copyleft`() {
        assertEquals(LicenseCategory.NETWORK_COPYLEFT, LicenseCatalog.classify("AGPL-3.0-or-later").category)
    }

    @Test
    fun `unknown and proprietary are separated`() {
        assertEquals(LicenseCategory.UNKNOWN, LicenseCatalog.classify(null).category)
        assertEquals(LicenseCategory.UNKNOWN, LicenseCatalog.classify("See License in LICENSE.txt").category)
        assertEquals(LicenseCategory.PROPRIETARY, LicenseCatalog.classify("UNLICENSED").category)
        assertEquals(LicenseCategory.PUBLIC_DOMAIN, LicenseCatalog.classify("Unlicense").category)
        assertEquals(LicenseCategory.PUBLIC_DOMAIN, LicenseCatalog.classify("CC0-1.0").category)
    }

    @Test
    fun `an open source distribution removes the weak copyleft warning`() {
        assertNull(LicenseCatalog.obligation(LicenseCategory.WEAK_COPYLEFT, Distribution.OPEN_SOURCE))
        assertNotNull(LicenseCatalog.obligation(LicenseCategory.WEAK_COPYLEFT, Distribution.SIDELOAD))
    }

    @Test
    fun `an unknown licence always needs a look`() {
        assertNotNull(LicenseCatalog.obligation(LicenseCategory.UNKNOWN, Distribution.OPEN_SOURCE))
    }
}
