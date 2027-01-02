package com.zahid.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class PdfAWriterTest {

    /** Builds a minimal PDF with a classic xref table, shaped like Skia output. */
    private fun syntheticPdf(): ByteArray {
        val dicts = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>"
        )
        val sb = StringBuilder("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n")
        val offsets = mutableListOf<Int>()
        dicts.forEachIndexed { i, dict ->
            offsets.add(sb.length) // all ISO-8859-1 chars: chars == bytes
            sb.append("${i + 1} 0 obj\n$dict\nendobj\n")
        }
        val xrefPos = sb.length
        sb.append("xref\n0 4\n")
        sb.append("0000000000 65535 f \n")
        offsets.forEach { sb.append(String.format("%010d 00000 n \n", it)) }
        sb.append(
            "trailer\n<< /Size 4 /Root 1 0 R " +
                "/ID [<0123456789ABCDEF0123456789ABCDEF><0123456789ABCDEF0123456789ABCDEF>] >>\n"
        )
        sb.append("startxref\n$xrefPos\n%%EOF\n")
        return sb.toString().toByteArray(Charsets.ISO_8859_1)
    }

    private fun upgrade(pdf: ByteArray, title: String = "My Document"): String {
        val out = PdfAWriter.upgrade(
            pdf, title, 1798800000000L, PdfAWriter.SRGB_ICC_PROFILE
        )
        return String(out, Charsets.ISO_8859_1)
    }

    @Test
    fun addsPdfAIdentificationAndOutputIntent() {
        val result = upgrade(syntheticPdf())
        assertTrue(result.contains("/GTS_PDFA1"))
        assertTrue(result.contains("pdfaid:part>1<"))
        assertTrue(result.contains("pdfaid:conformance>B<"))
        assertTrue(result.contains("/OutputIntents"))
        assertTrue(result.contains("/DestOutputProfile 5 0 R"))
        assertTrue(result.contains("(sRGB IEC61966-2.1)"))
        assertTrue(result.contains("/Subtype /XML"))
        assertTrue(result.contains("<dc:title>"))
        assertTrue(result.contains("My Document"))
    }

    @Test
    fun addsInfoDictionaryWithPdfDates() {
        val result = upgrade(syntheticPdf())
        assertTrue(result.contains("/Title (My Document)"))
        assertTrue(result.contains("/Creator (zScan)"))
        assertTrue(result.contains("/Producer (zScan)"))
        assertTrue(
            Regex("""/CreationDate \(D:\d{14}[+-]\d{2}'\d{2}'\)""").containsMatchIn(result)
        )
    }

    @Test
    fun newCatalogKeepsPagesAndGainsMetadata() {
        val result = upgrade(syntheticPdf())
        val catalogStart = result.lastIndexOf("1 0 obj")
        val catalog = result.substring(catalogStart, result.indexOf("endobj", catalogStart))
        assertTrue(catalog.contains("/Type /Catalog"))
        assertTrue(catalog.contains("/Pages 2 0 R"))
        assertTrue(catalog.contains("/Metadata 7 0 R"))
        assertTrue(catalog.contains("/OutputIntents [6 0 R]"))
    }

    @Test
    fun iccStreamEmbeddedWithCorrectLength() {
        val result = upgrade(syntheticPdf())
        val icc = PdfAWriter.SRGB_ICC_PROFILE
        // ICC v2.1 profile hand-built for the PDF/A-1 version<3.0 rule (6.2.2)
        assertEquals(1016, icc.size)
        assertTrue(result.contains("/N 3 /Alternate /DeviceRGB /Length ${icc.size}"))
        assertTrue(result.contains(String(icc, Charsets.ISO_8859_1)))
    }

    @Test
    fun xrefEntriesPointAtObjectHeaders() {
        val original = syntheticPdf()
        val result = upgrade(original)
        val sx = result.lastIndexOf("startxref")
        val newXref = result.substring(sx).trim().split(Regex("\\s+"))[1].toInt()
        assertTrue(result.startsWith("xref", newXref))

        val lines = result.substring(newXref).lines()
        assertEquals("xref", lines[0])
        var idx = 1
        var entries = 0
        while (lines[idx] != "trailer") {
            val (first, count) = lines[idx].trim().split(Regex("\\s+")).map { it.toInt() }
            for (k in 0 until count) {
                val entry = lines[idx + 1 + k]
                assertEquals(20, entry.length + 1) // 19 chars + newline in raw bytes
                val off = entry.substring(0, 10).toInt()
                val num = first + k
                assertTrue(
                    "object $num should start at $off",
                    result.startsWith("$num ", off) && result.indexOf(" obj", off) >= 0
                )
                entries++
            }
            idx += 1 + count
        }
        assertEquals(5, entries) // catalog, info, icc, output intent, metadata
    }

    @Test
    fun trailerChainsToPreviousRevision() {
        val original = syntheticPdf()
        val result = upgrade(original)
        val originalXref = String(original, Charsets.ISO_8859_1)
            .substringAfter("startxref").trim().split(Regex("\\s+")).first()
        val trailerStart = result.lastIndexOf("trailer")
        val newTrailer = result.substring(trailerStart, result.indexOf(">>", trailerStart))
        assertTrue(newTrailer.contains("/Size 8"))
        assertTrue(newTrailer.contains("/Root 1 0 R"))
        assertTrue(newTrailer.contains("/Info 4 0 R"))
        assertTrue(newTrailer.contains("/Prev $originalXref"))
        assertTrue(newTrailer.contains("/ID [<0123456789ABCDEF0123456789ABCDEF>"))
    }

    @Test
    fun titleIsSanitizedAndEscaped() {
        val result = upgrade(syntheticPdf(), title = "My (Doc) <draft> \\ final")
        assertTrue(result.contains("/Title (My \\(Doc\\) draft \\\\ final)"))
        assertTrue(result.contains("<rdf:li xml:lang='x-default'>My (Doc) draft \\ final</rdf:li>"))
    }

    /**
     * Upgrades the realistic fixture (app/src/test/resources/pdfa-base.pdf: a
     * Skia-shaped PDF 1.4 file with a JPEG image and an embedded subset font)
     * and writes it to `build/pdfa-sample.pdf` relative to the module dir, so
     * the CI job in .github/workflows/pdfa-validation.yml can run veraPDF on
     * exactly the bytes PdfAWriter produces in the app.
     */
    @Test
    fun upgradedFixtureIsWrittenForVeraPdf() {
        val fixture = javaClass.getResourceAsStream("/pdfa-base.pdf")
        assertTrue("pdfa-base.pdf test resource missing", fixture != null)
        val baseBytes = fixture!!.readBytes()

        val upgraded = PdfAWriter.upgrade(
            baseBytes, "zScan PDF/A sample", 1798800000000L, PdfAWriter.SRGB_ICC_PROFILE
        )
        val text = String(upgraded, Charsets.ISO_8859_1)
        assertTrue(text.contains("/GTS_PDFA1"))
        assertTrue(text.contains("pdfaid:conformance>B<"))

        val outFile = File("build/pdfa-sample.pdf")
        outFile.parentFile.mkdirs()
        outFile.writeBytes(upgraded)
        assertTrue(outFile.length() > baseBytes.size)
    }

    @Test
    fun rejectsNonPdfInput() {
        assertThrows(IllegalArgumentException::class.java) {
            PdfAWriter.upgrade("not a pdf at all".toByteArray(), "t", 0L, byteArrayOf(1))
        }
        try {
            PdfAWriter.upgrade("not a pdf at all".toByteArray(), "t", 0L, PdfAWriter.SRGB_ICC_PROFILE)
            fail("expected exception")
        } catch (expected: Exception) {
            // no startxref -> IllegalArgumentException
        }
    }
}
