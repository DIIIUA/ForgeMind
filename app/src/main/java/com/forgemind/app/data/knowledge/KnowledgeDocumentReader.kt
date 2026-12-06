package com.forgemind.app.data.knowledge

import com.forgemind.app.bridge.InAppDocumentParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipInputStream

/** Extraction is local and bounded; unsupported, empty or oversized input never replaces an index. */
object KnowledgeDocumentReader {
    fun extract(name: String, bytes: ByteArray, checkCancelled: () -> Unit = {}): String {
        require(bytes.size in 1..KnowledgePolicy.MAX_SOURCE_BYTES) { "Source must have 1 byte to 8 MiB" }
        checkCancelled()
        val extension = name.substringAfterLast('.', "").lowercase()
        val text = when (extension) {
            "pdf" -> PDDocument.load(bytes).use { document ->
                require(document.numberOfPages in 1..500) { "PDF must have 1–500 pages" }
                val out = StringBuilder()
                val stripper = PDFTextStripper()
                for (page in 1..document.numberOfPages) {
                    checkCancelled()
                    stripper.startPage = page; stripper.endPage = page
                    val fragment = stripper.getText(document)
                    require(out.length.toLong() + fragment.length <= KnowledgePolicy.MAX_TEXT_CHARS)
                    out.append(fragment)
                }
                out.toString()
            }
            "docx", "xlsx", "pptx", "odt", "ods", "odp" -> {
                preflightOffice(bytes, checkCancelled)
                if (extension in setOf("odt", "ods", "odp")) extractOdf(bytes, checkCancelled)
                else InAppDocumentParser.parseOfficeOrStructuredDocument(name, bytes, checkCancelled).text
            }
            "doc", "xls", "ppt", "rtf", "zip", "apk", "jar", "png", "jpg", "jpeg", "webp", "mp3", "mp4", "litertlm", "gguf" ->
                error("Unsupported knowledge format. Export readable text, PDF, DOCX, XLSX, PPTX or ODF; no OCR is performed")
            else -> {
                val decoded = decodeText(bytes)
                if (extension in setOf("html", "htm")) Jsoup.parse(decoded).apply {
                    select("script,style,noscript").remove()
                }.wholeText() else decoded
            }
        }
        checkCancelled()
        require(text.isNotBlank() && text.length <= KnowledgePolicy.MAX_TEXT_CHARS && '\u0000' !in text) {
            "No readable text, binary data, or extracted text exceeds 4 Mi characters. OCR is not performed; original index retained"
        }
        return text
    }
    private fun extractOdf(bytes: ByteArray, checkCancelled: () -> Unit = {}): String {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                checkCancelled()
                if (entry.name == "content.xml") {
                    val data = KnowledgeSourceStore.readBounded(zip, 16 * 1024 * 1024)
                    val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
                        isNamespaceAware = false
                        isExpandEntityReferences = false
                        runCatching { setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                        runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                        runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                        runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                    }
                    val root = factory.newDocumentBuilder()
                        .parse(ByteArrayInputStream(data)).documentElement
                    val elements = root.getElementsByTagName("*")
                    return (0 until elements.length).map { elements.item(it) }
                        .filter { it.nodeName in setOf("text:p", "text:h") }.joinToString("\n") { it.textContent }
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
        return ""
    }
    internal fun decodeText(bytes: ByteArray): String {
        val (charset, skip) = when {
            bytes.size >= 3 && bytes.take(3) == listOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) -> Charsets.UTF_8 to 3
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> Charsets.UTF_16LE to 2
            bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte() -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip)).toString()
    }
    internal fun preflightOffice(bytes: ByteArray, checkCancelled: () -> Unit = {}) {
        var expanded = 0L
        val names = hashSetOf<String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                checkCancelled()
                require(names.add(entry.name) && names.size <= 2000) { "Duplicate ZIP entry or too many document parts" }
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(65536)
                while (true) {
                    checkCancelled()
                    val count = zip.read(buffer)
                    if (count < 0) break
                    expanded += count
                    require(expanded <= 16L * 1024 * 1024) { "Expanded office document exceeds 16 MiB" }
                    if (entry.name.endsWith(".xml", true)) out.write(buffer, 0, count)
                }
                if (out.size() > 0) {
                    val xml = decodeText(out.toByteArray())
                    require('\u0000' !in xml && !Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(xml)) { "DTD/entities are not accepted in knowledge documents" }
                    val factory = javax.xml.parsers.SAXParserFactory.newInstance()
                    factory.isValidating = false
                    factory.newSAXParser().parse(ByteArrayInputStream(out.toByteArray()), object : org.xml.sax.helpers.DefaultHandler() {
                        var depth = 0; var nodes = 0
                        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: org.xml.sax.Attributes?) {
                            checkCancelled()
                            require(++depth <= 128 && ++nodes <= 200000) { "Document XML is too deeply nested or complex" }
                        }
                        override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
                        override fun resolveEntity(publicId: String?, systemId: String?): org.xml.sax.InputSource {
                            error("External XML entities are not accepted")
                        }
                    })
                }
                zip.closeEntry(); entry = zip.nextEntry
            }
        }
    }
}
