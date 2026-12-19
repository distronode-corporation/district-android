// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

package com.distronode.districtai

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/**
 * Plain JVM unit test: reads the app's own manifest and backup rules as XML.
 *
 * Nothing the app keeps leaves the device, by any route Android offers: `allowBackup="false"`
 * for cloud backup, and for device-to-device transfer from API 31 the data extraction rules,
 * which some manufacturers' devices follow instead of the attribute. Each set of rules must
 * exclude every storage domain and include nothing. Gradle runs unit tests from the module
 * directory.
 */
class BackupRulesTest {

    private val android = "http://schemas.android.com/apk/res/android"

    private fun xml(path: String): Element {
        val file = File(path)
        assertTrue("run from the app module: ${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return factory.newDocumentBuilder().parse(file).documentElement
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    /** Every rule under [section]: each excludes a whole domain, and every domain is excluded. */
    private fun assertExcludesEverything(section: Element) {
        val rules = section.children()
        assertTrue(
            "<${section.tagName}> includes nothing",
            rules.all { it.tagName == "exclude" },
        )
        assertTrue(
            "<${section.tagName}> excludes whole domains",
            rules.all { it.getAttribute("path") == "." },
        )
        assertEquals(
            "<${section.tagName}> excludes every domain",
            DOMAINS,
            rules.map { it.getAttribute("domain") }.toSet(),
        )
    }

    @Test
    fun `the manifest turns backup off and names both sets of rules`() {
        val application = xml("src/main/AndroidManifest.xml")
            .getElementsByTagName("application").item(0) as Element
        assertEquals("false", application.getAttributeNS(android, "allowBackup"))
        assertEquals(
            "@xml/data_extraction_rules",
            application.getAttributeNS(android, "dataExtractionRules"),
        )
        assertEquals("@xml/backup_rules", application.getAttributeNS(android, "fullBackupContent"))
    }

    @Test
    fun `api 31 and higher take nothing to a cloud backup, another device or an ios migration`() {
        val rules = xml("src/main/res/xml/data_extraction_rules.xml")
        assertEquals("data-extraction-rules", rules.tagName)
        val sections = rules.children()
        assertEquals(
            listOf("cloud-backup", "device-transfer", "cross-platform-transfer"),
            sections.map { it.tagName },
        )
        sections.forEach { assertExcludesEverything(it) }
    }

    @Test
    fun `api 30 and lower back up nothing`() {
        val rules = xml("src/main/res/xml/backup_rules.xml")
        assertEquals("full-backup-content", rules.tagName)
        assertExcludesEverything(rules)
    }

    private companion object {
        /** Every domain the backup rule formats name, per-user and device-protected. */
        val DOMAINS = setOf(
            "root",
            "file",
            "database",
            "sharedpref",
            "external",
            "device_root",
            "device_file",
            "device_database",
            "device_sharedpref",
        )
    }
}
