package com.forgemind.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocaleParityContractTests {

    private data class StringEntry(
        val text: String,
        val translatable: Boolean,
        val formatted: Boolean
    )

    private fun locateResDir(): File {
        val candidates = listOf(
            File("src/main/res"),
            File("app/src/main/res"),
            File("../app/src/main/res")
        )
        return candidates.firstOrNull { File(it, "xml/locales_config.xml").isFile }
            ?: error("Could not locate app/src/main/res from ${File(".").canonicalPath}")
    }

    private fun parseLocalesConfig(resDir: File): List<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(resDir, "xml/locales_config.xml"))
        val nodes = doc.getElementsByTagName("locale")
        val locales = mutableListOf<String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val name = el.getAttribute("android:name").trim()
            if (name.isNotEmpty()) locales += name
        }
        return locales
    }

    private fun toValuesFolder(localeTag: String): String {
        if (localeTag == "en") return "values"
        val parts = localeTag.split('-')
        return if (parts.size == 2) "values-${parts[0]}-r${parts[1]}" else "values-$localeTag"
    }

    private fun parseStringXml(file: File): Pair<Map<String, StringEntry>, List<String>> {
        if (!file.isFile) return emptyMap<String, StringEntry>() to emptyList()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val root = doc.documentElement
        val out = linkedMapOf<String, StringEntry>()
        val duplicates = mutableListOf<String>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val el = children.item(i) as? Element ?: continue
            if (el.tagName != "string") continue
            val name = el.getAttribute("name").trim()
            if (name.isEmpty()) continue
            if (name in out) duplicates += name
            out[name] = StringEntry(
                text = el.textContent ?: "",
                translatable = el.getAttribute("translatable") != "false",
                formatted = el.getAttribute("formatted") != "false"
            )
        }
        return out to duplicates
    }

    private fun extractPlaceholders(text: String): List<String> =
        PLACEHOLDER_REGEX.findAll(text).map { it.value }.filter { it != "%%" }.sorted().toList()

    @Test
    fun `all locales in locales_config have full key parity, zero duplicates, and exact format placeholders`() {
        val resDir = locateResDir()
        val locales = parseLocalesConfig(resDir)
        assertTrue("Expected at least 13 bundled locales", locales.size >= 13)
        assertTrue("Default English locale must be declared", "en" in locales)

        val enByFile = XML_FILES.associateWith { xmlFile ->
            val file = File(resDir, "values/$xmlFile")
            assertTrue("Missing base resource file: values/$xmlFile", file.isFile)
            val (entries, dups) = parseStringXml(file)
            assertEquals("Duplicate keys in values/$xmlFile: $dups", emptyList<String>(), dups)
            entries
        }

        val issues = mutableListOf<String>()
        for (localeTag in locales.filter { it != "en" }) {
            val folder = toValuesFolder(localeTag)
            for (xmlFile in XML_FILES) {
                val targetFile = File(resDir, "$folder/$xmlFile")
                if (!targetFile.isFile) {
                    issues += "$folder/$xmlFile: file missing"
                    continue
                }
                val (entries, dups) = parseStringXml(targetFile)
                if (dups.isNotEmpty()) {
                    issues += "$folder/$xmlFile: duplicate keys $dups"
                }
                val enEntries = enByFile.getValue(xmlFile)
                val expectedTranslatable = enEntries.filterValues { it.translatable }.keys
                val missing = expectedTranslatable - entries.keys
                val extra = entries.keys - enEntries.keys
                if (missing.isNotEmpty()) {
                    issues += "$folder/$xmlFile: missing ${missing.size} keys (sample: ${missing.take(5)})"
                }
                if (extra.isNotEmpty()) {
                    issues += "$folder/$xmlFile: extra ${extra.size} orphan keys (sample: ${extra.take(5)})"
                }
                for ((key, entry) in entries) {
                    val base = enEntries[key] ?: continue
                    if (base.formatted) {
                        val expectedPh = extractPlaceholders(base.text)
                        val actualPh = extractPlaceholders(entry.text)
                        if (expectedPh != actualPh) {
                            issues += "$folder/$xmlFile:$key placeholder mismatch EN=$expectedPh vs $localeTag=$actualPh"
                        }
                    }
                }
            }
        }
        assertEquals(
            "Locale parity violations found:\n${issues.take(30).joinToString("\n")}",
            emptyList<String>(),
            issues
        )
    }

    companion object {
        private val XML_FILES = listOf(
            "strings.xml",
            "setup_strings.xml",
            "redesign_strings.xml",
            "adb_setup_strings.xml",
            "settings_disclosure.xml"
        )
        private val PLACEHOLDER_REGEX = Regex("""%(?:\d+\$)?[-+# 0,(]*\d*(?:\.\d+)?[a-zA-Z%]""")
    }
}
