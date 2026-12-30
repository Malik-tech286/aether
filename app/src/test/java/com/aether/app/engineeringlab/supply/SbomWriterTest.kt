package com.aether.app.engineeringlab.supply

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SbomWriterTest {

    private val inventory = DependencyInventory(
        dependencies = listOf(
            Dependency(Ecosystem.GRADLE, "com.squareup.okhttp3:okhttp", "5.2.1", DependencyScope.DIRECT, "app/build.gradle.kts", 12),
            Dependency(Ecosystem.NPM, "react", "18.3.1", DependencyScope.DIRECT, "package.json", 4, license = "MIT"),
            Dependency(Ecosystem.PYTHON, "requests", null, DependencyScope.DIRECT, "requirements.txt", 2),
        ),
        filesRead = listOf("app/build.gradle.kts", "package.json", "requirements.txt"),
    )

    @Test
    fun `cyclonedx has the required envelope and one component per dependency`() {
        val json = SbomWriter.toCycloneDx(inventory, "Aether", generatedAtMillis = 1_700_000_000_000)

        assertTrue(json.contains("\"bomFormat\": \"CycloneDX\""))
        assertTrue(json.contains("\"specVersion\": \"1.5\""))
        assertTrue(json.contains("\"serialNumber\": \"urn:uuid:"))
        assertTrue(json.contains("\"timestamp\": \"2023-11-14T22:13:20Z\""))
        assertTrue(json.contains("\"bom-ref\": \"pkg:maven/com.squareup.okhttp3:okhttp@5.2.1\""))
        assertTrue(json.contains("\"group\": \"com.squareup.okhttp3\""))
        assertTrue(json.contains("\"name\": \"okhttp\""))
        assertTrue(json.contains("\"name\": \"react\""))
        assertTrue(json.contains("\"licenses\": [{\"license\": {\"id\": \"MIT\"}}]"))
        assertEquals(3, Regex("\"type\": \"library\"").findAll(json).count())
    }

    @Test
    fun `spdx has the required envelope and a purl reference per package`() {
        val json = SbomWriter.toSpdx(inventory, "Aether", generatedAtMillis = 1_700_000_000_000)

        assertTrue(json.contains("\"spdxVersion\": \"SPDX-2.3\""))
        assertTrue(json.contains("\"SPDXID\": \"SPDXRef-DOCUMENT\""))
        assertTrue(json.contains("\"dataLicense\": \"CC0-1.0\""))
        assertTrue(json.contains("\"referenceType\": \"purl\""))
        assertTrue(json.contains("\"SPDXID\": \"SPDXRef-Package-1\""))
        assertTrue(json.contains("\"licenseDeclared\": \"NOASSERTION\""))
        assertEquals(3, Regex("\"SPDXID\": \"SPDXRef-Package-").findAll(json).count())
    }

    @Test
    fun `the same inventory produces the same document twice`() {
        assertEquals(
            SbomWriter.toCycloneDx(inventory, generatedAtMillis = 5),
            SbomWriter.toCycloneDx(inventory, generatedAtMillis = 5),
        )
        val changed = inventory.copy(dependencies = inventory.dependencies.drop(1))
        assertNotEquals(SbomWriter.serial(inventory), SbomWriter.serial(changed))
    }

    @Test
    fun `an empty inventory still produces a valid document`() {
        val empty = DependencyInventory(emptyList(), emptyList())
        val cyclone = SbomWriter.toCycloneDx(empty)
        val spdx = SbomWriter.toSpdx(empty)
        assertTrue(cyclone.contains("\"components\": []"))
        assertTrue(spdx.contains("\"packages\": []"))
        assertTrue(cyclone.trimEnd().endsWith("}"))
        assertTrue(spdx.trimEnd().endsWith("}"))
    }

    @Test
    fun `quotes in a coordinate cannot break the document`() {
        val nasty = DependencyInventory(
            listOf(Dependency(Ecosystem.NPM, "weird\"name", "1.0", DependencyScope.DIRECT, "package.json")),
            emptyList(),
        )
        val json = SbomWriter.toCycloneDx(nasty)
        assertTrue(json.contains("weird\\\"name"))
        assertFalse(json.contains("\"name\": \"weird\"name\""))
    }

    @Test
    fun `no file path from the project reaches the document`() {
        val json = SbomWriter.toCycloneDx(inventory)
        assertFalse(json.contains("app/build.gradle.kts"))
        assertFalse(json.contains("requirements.txt"))
    }
}
