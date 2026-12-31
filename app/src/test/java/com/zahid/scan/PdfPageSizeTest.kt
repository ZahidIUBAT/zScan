package com.zahid.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards the PDF page geometry in [PdfPageSize]: these PostScript-point dimensions
 * (1/72 inch) are printed straight onto every generated PDF page, so a typo here
 * would silently produce off-size documents. Plain JUnit — no Android needed.
 */
class PdfPageSizeTest {

    @Test
    fun `A4 is exactly 595 by 842 points`() {
        assertEquals(595, PdfPageSize.A4.widthPt)
        assertEquals(842, PdfPageSize.A4.heightPt)
    }

    @Test
    fun `Letter is exactly 612 by 792 points`() {
        assertEquals(612, PdfPageSize.LETTER.widthPt)
        assertEquals(792, PdfPageSize.LETTER.heightPt)
    }

    @Test
    fun `labels are the user-facing names shown in the UI`() {
        assertEquals("A4", PdfPageSize.A4.label)
        assertEquals("Letter", PdfPageSize.LETTER.label)
    }

    @Test
    fun `both sizes are portrait with positive area`() {
        for (size in PdfPageSize.entries) {
            assertTrue("$size width", size.widthPt > 0)
            assertTrue("$size height must exceed width (portrait)", size.heightPt > size.widthPt)
        }
    }

    @Test
    fun `there are exactly the two sizes the UI offers`() {
        assertEquals(2, PdfPageSize.entries.size)
    }
}
