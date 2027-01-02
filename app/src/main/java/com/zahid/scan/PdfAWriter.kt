package com.zahid.scan

import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Upgrades a PDF produced by android.graphics.pdf.PdfDocument (Skia backend,
 * classic xref tables) to PDF/A-1b by appending an incremental update:
 *
 *  - a new catalog object carrying /Metadata and /OutputIntents,
 *  - an XMP Metadata stream declaring pdfaid:part=1 / conformance=B, with
 *    dc:title/creator and xmp create/modify/metadata dates synced to the
 *    Info dictionary,
 *  - an Info dictionary (Title/Creator/Producer/CreationDate/ModDate),
 *  - an OutputIntent (GTS_PDFA1) referencing an embedded sRGB ICC profile.
 *
 * The original bytes are untouched, so anything the base writer produced
 * (embedded JPEG images, subset embedded fonts for the OCR text layer)
 * remains exactly as-is. Pure JVM (no Android APIs) so it is unit-testable.
 *
 * Throws [IllegalArgumentException] if the input does not have the classic
 * xref-table layout this incremental rewrite expects.
 */
object PdfAWriter {

    /**
     * sRGB IEC61966-2.1 matrix profile at **ICC v2.1.0** (1016 bytes,
     * hand-built: D50-adapted sRGB colorants, TRC sampled from the sRGB
     * EOTF, MD5 profile ID computed per spec). PDF/A-1's OutputIntent rule
     * requires an ICC profile with version < 3.0 -- ISO 19005-1 predates
     * ICC v4, and veraPDF enforces exactly that (a v4.2 profile fails
     * clause 6.2.2; found via the CI validation workflow). Verified with
     * LittleCMS (loads; transforms identically to the lcms-built profile)
     * and veraPDF 1.30.4 flavour 1b.
     */
    val SRGB_ICC_PROFILE: ByteArray by lazy {
        Base64.getDecoder().decode(
            "AAAD+HpTY24CEAAAbW50clJHQiBYWVogB+sAAQACABMAAAAAYWNzcAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAPbWAAEAAAAA0y16U2NuTOUJDmIEsWeX+m0UcegEwwAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJZGVzYwAAAPAAAABsY3BydAAAAVwAAABAd3RwdAAAAZwAAAAUclhZWgAAAbAAAAAUZ1hZWgAAAcQAAAAUYlhZWgAAAdgAAAAUclRSQwAAAewAAAIMZ1RSQwAAAewAAAIMYlRSQwAAAewAAAIMZGVzYwAAAAAAAAASc1JHQiBJRUM2MTk2Ni0yLjEAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAdGV4dAAAAABDb3B5cmlnaHQgKGMpIDIwMjYgelNjYW4gY29udHJpYnV0b3JzLiBGcmVlIHByb2ZpbGUuAAAAAFhZWiAAAAAAAAD21gABAAAAANMtWFlaIAAAAAAAAG+gAAA49QAAA5BYWVogAAAAAAAAYpcAALeHAAAY2VhZWiAAAAAAAAAknwAAD4QAALbDY3VydgAAAAAAAAEAAAAAFAAoADwAUABjAHcAiwCfALMAxwDbAPEBCAEgATkBVAFvAYwBqwHKAesCDgIyAlcCfQKlAs4C+QMlA1MDggOzA+UEGARNBIQEvAT2BTIFbwWtBe0GLwZzBrgG/gdHB5EH3QgqCHoIygkdCXIJyAogCnkK1QsyC5EL8gxVDLoNIA2IDfIOXg7MDzwPrhAhEJcRDhGIEgMSgBMAE4EUBBSJFRAVmhYlFrIXQRfTGGYY+xmTGiwayBtmHAYcpx1MHfIemh9EH/EgoCFQIgQiuSNwJCok5SWjJmQnJifrKLEpeypGKxQr4yy2LYouYS86MBUw8jHSMrQzmTSANWk2VTdCODM5JToaOxI8Cz0HPgY/B0AKQRBCGEMjRDBFP0ZRR2VIfEmVSrFLz0zwThNPOVBhUYxSuVPpVRtWUFeHWMFZ/ls9XH5dwl8JYFJhnmLtZD5lkWboaEBpnGr6bFttvm8kcI1x+HNmdNd2SnfAeTl6tHwyfbN/N4C9gkaD0YVfhvCIhIobi7SNUI7vkJCSNZPclYaXMpjimpScSZ4Bn7uheaM5pPymwqiLqlasJa32r8qxobN7tVe3N7kZuv+8577SwMDCscSlxpzIlcqSzJHOlNCZ0qHUrda72Mza4Nz33xHhLuNO5XHnl+nA6+zuG/BN8oL0uvb1+TP7dP24//8="
        )
    }

    fun upgrade(
        pdf: ByteArray,
        title: String,
        createdAtMillis: Long,
        iccProfile: ByteArray
    ): ByteArray {
        require(iccProfile.isNotEmpty()) { "ICC profile must not be empty" }
        val text = String(pdf, Charsets.ISO_8859_1)

        // ---- locate previous xref table & trailer --------------------------
        val sxIndex = text.lastIndexOf("startxref")
        require(sxIndex >= 0) { "no startxref found" }
        val prevXrefOffset = text.substring(sxIndex + "startxref".length)
            .trim().split(Regex("\\s+")).first().toInt()
        require(text.startsWith("xref", prevXrefOffset)) {
            "expected classic xref table at $prevXrefOffset"
        }

        val trailerStart = text.indexOf("trailer", prevXrefOffset)
        require(trailerStart >= 0) { "no trailer found" }
        val trailerDictEnd = text.indexOf(">>", trailerStart)
        require(trailerDictEnd >= 0) { "unterminated trailer dictionary" }
        val trailer = text.substring(trailerStart, trailerDictEnd + 2)

        val size = Regex("""/Size\s+(\d+)""").find(trailer)?.groupValues?.get(1)?.toInt()
            ?: throw IllegalArgumentException("trailer has no /Size")
        val rootMatch = Regex("""/Root\s+(\d+)\s+(\d+)\s+R""").find(trailer)
            ?: throw IllegalArgumentException("trailer has no /Root")
        val rootNum = rootMatch.groupValues[1].toInt()
        val rootGen = rootMatch.groupValues[2].toInt()
        val idMatch = Regex("""/ID\s*\[\s*<([0-9A-Fa-f]+)>\s*<([0-9A-Fa-f]+)>\s*\]""").find(trailer)

        // ---- extract the current catalog dictionary ------------------------
        val head = text.substring(0, prevXrefOffset)
        val objMatch = Regex("""(?<![0-9A-Za-z])$rootNum\s+(\d+)\s+obj\b""")
            .findAll(head).lastOrNull()
            ?: throw IllegalArgumentException("catalog object $rootNum not found")
        val dictStart = head.indexOf("<<", objMatch.range.last)
        val objEnd = head.indexOf("endobj", objMatch.range.last)
        require(dictStart >= 0 && objEnd > dictStart) { "malformed catalog object" }
        val dictEnd = head.lastIndexOf(">>", objEnd)
        require(dictEnd > dictStart) { "malformed catalog dictionary" }
        val catalogDict = head.substring(dictStart, dictEnd) // without closing >>

        // ---- new object numbers --------------------------------------------
        val infoNum = size
        val iccNum = size + 1
        val oiNum = size + 2
        val metaNum = size + 3
        val newSize = size + 4

        val safeTitle = sanitizeTitle(title)
        val date = Date(createdAtMillis)

        val xmpBytes = buildXmp(safeTitle, date).toByteArray(Charsets.UTF_8)
        val infoDict = buildInfoDict(safeTitle, date)
        val iccDict = "<< /N 3 /Alternate /DeviceRGB /Length ${iccProfile.size} >>"
        val metaDict = "<< /Type /Metadata /Subtype /XML /Length ${xmpBytes.size} >>"
        val oiDict = "<< /Type /OutputIntent /S /GTS_PDFA1 " +
            "/OutputConditionIdentifier (sRGB IEC61966-2.1) " +
            "/Info (sRGB IEC61966-2.1) " +
            "/RegistryName (http://www.color.org) " +
            "/DestOutputProfile $iccNum 0 R >>"
        val newCatalogDict = "$catalogDict " +
            "/Metadata $metaNum 0 R /OutputIntents [$oiNum 0 R] >>"

        // ---- append incremental update --------------------------------------
        val out = ByteArrayOutputStream(pdf.size + 8192)
        out.write(pdf)
        val offsets = HashMap<Int, Pair<Int, Int>>() // num -> (offset, gen)

        fun writeObject(num: Int, gen: Int, dict: String, stream: ByteArray? = null) {
            offsets[num] = out.size() to gen
            out.ascii("$num $gen obj\n$dict\n")
            if (stream != null) {
                out.ascii("stream\n")
                out.write(stream)
                out.ascii("\nendstream\n")
            }
            out.ascii("endobj\n")
        }

        writeObject(rootNum, rootGen, newCatalogDict)
        writeObject(infoNum, 0, infoDict)
        writeObject(iccNum, 0, iccDict, iccProfile)
        writeObject(oiNum, 0, oiDict)
        writeObject(metaNum, 0, metaDict, xmpBytes)

        val newXrefOffset = out.size()
        out.ascii("xref\n")
        val sorted = offsets.entries.sortedBy { it.key }
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j + 1 < sorted.size && sorted[j + 1].key == sorted[j].key + 1) j++
            out.ascii("${sorted[i].key} ${j - i + 1}\n")
            for (k in i..j) {
                val (off, gen) = sorted[k].value
                out.ascii(String.format(Locale.US, "%010d %05d n \n", off, gen))
            }
            i = j + 1
        }
        val idPart = if (idMatch != null) {
            " /ID [<${idMatch.groupValues[1]}><${idMatch.groupValues[2]}>]"
        } else {
            ""
        }
        out.ascii(
            "trailer\n<< /Size $newSize /Root $rootNum $rootGen R " +
                "/Info $infoNum 0 R /Prev $prevXrefOffset$idPart >>\n" +
                "startxref\n$newXrefOffset\n%%EOF\n"
        )
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ parts

    private fun ByteArrayOutputStream.ascii(s: String) {
        write(s.toByteArray(Charsets.US_ASCII))
    }

    /** ASCII-safe title shared by Info dict, XMP dc:title and consistency. */
    private fun sanitizeTitle(title: String): String {
        val cleaned = title.map { ch ->
            if (ch.code in 32..126 && ch != '<' && ch != '>') ch else ' '
        }.joinToString("").replace(Regex("\\s+"), " ").trim()
        return cleaned.ifBlank { "zScan document" }.take(120)
    }

    private fun pdfTextString(s: String): String = buildString {
        for (ch in s) {
            when (ch) {
                '\\', '(', ')' -> append('\\').append(ch)
                else -> append(ch)
            }
        }
    }

    private fun pdfDate(date: Date): String {
        val fmt = SimpleDateFormat("yyyyMMddHHmmssZ", Locale.US)
        val raw = fmt.format(date) // e.g. 20270102181200+0600
        val tz = raw.takeLast(5)
        return "D:" + raw.dropLast(5) + tz.substring(0, 3) + "'" + tz.substring(3) + "'"
    }

    private fun xmpDate(date: Date): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        fmt.timeZone = TimeZone.getDefault()
        return fmt.format(date)
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun buildInfoDict(title: String, date: Date): String {
        val d = pdfDate(date)
        return "<< /Title (${pdfTextString(title)}) /Creator (zScan) " +
            "/Producer (zScan) /CreationDate ($d) /ModDate ($d) >>"
    }

    private fun buildXmp(title: String, date: Date): String {
        val iso = xmpDate(date)
        val docId = "urn:uuid:${UUID.randomUUID()}"
        val t = xmlEscape(title)
        // KEEP the packet on few long lines like real-world XMP; the BOM in the
        // begin attribute is required by the XMP spec for UTF-8 streams.
        return "<?xpacket begin='\uFEFF' id='W5M0MpCehiHzreSzNTczkc9g'?>" +
            "<x:xmpmeta xmlns:x='adobe:ns:meta/'>" +
            "<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'>" +
            "<rdf:Description rdf:about='' xmlns:dc='http://purl.org/dc/elements/1.1/'>" +
            "<dc:title><rdf:Alt><rdf:li xml:lang='x-default'>$t</rdf:li></rdf:Alt></dc:title>" +
            "<dc:creator><rdf:Seq><rdf:li>zScan</rdf:li></rdf:Seq></dc:creator>" +
            "</rdf:Description>" +
            "<rdf:Description rdf:about='' xmlns:xmp='http://ns.adobe.com/xap/1.0/' " +
            "xmlns:xmpMM='http://ns.adobe.com/xap/1.0/mm/' " +
            "xmlns:pdf='http://ns.adobe.com/pdf/1.3/' " +
            "xmlns:pdfaid='http://www.aiim.org/pdfa/ns/id/'>" +
            "<xmp:CreateDate>$iso</xmp:CreateDate>" +
            "<xmp:ModifyDate>$iso</xmp:ModifyDate>" +
            "<xmp:MetadataDate>$iso</xmp:MetadataDate>" +
            "<xmp:CreatorTool>zScan</xmp:CreatorTool>" +
            "<xmpMM:DocumentID>$docId</xmpMM:DocumentID>" +
            "<pdf:Producer>zScan</pdf:Producer>" +
            "<pdfaid:part>1</pdfaid:part>" +
            "<pdfaid:conformance>B</pdfaid:conformance>" +
            "</rdf:Description>" +
            "</rdf:RDF></x:xmpmeta>" +
            "<?xpacket end='w'?>"
    }
}
