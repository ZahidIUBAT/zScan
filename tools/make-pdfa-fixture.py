#!/usr/bin/env python3
"""Regenerates app/src/test/resources/pdfa-base.pdf (the PDF/A validation fixture).

The fixture mimics what android PdfDocument (Skia) writes: PDF 1.4 header,
classic xref table, one page with a DCTDecode JPEG image and an embedded
subset TrueType font. It is the *base* PDF fed to PdfAWriter in
PdfAWriterTest, which writes the upgraded sample that CI validates with
veraPDF (see .github/workflows/pdfa-validation.yml).

Requires: reportlab + Pillow + pikepdf (pip), and a DejaVuSans.ttf
(Debian/Ubuntu: fonts-dejavu-core). ReportLab writes a %PDF-1.3 header; we
patch the same-length version string to 1.4 (all offsets stay valid) because
Skia — and PDF/A-1 — use 1.4. ReportLab also writes stream data immediately
followed by `endstream` with no preceding EOL, which veraPDF flags under
PDF/A-1 rule 6.1.7 (Skia does emit the EOL), so we finish with a pikepdf/qpdf
pass that rewrites every stream with compliant framing while keeping the
classic xref table layout PdfAWriter expects.
"""
import io
import os
import sys

from PIL import Image, ImageDraw
from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

FONT_CANDIDATES = [
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
]
OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "test", "resources", "pdfa-base.pdf")


def find_font() -> str:
    for path in FONT_CANDIDATES:
        if os.path.exists(path):
            return path
    sys.exit("DejaVuSans.ttf not found; install fonts-dejavu-core or extend FONT_CANDIDATES")


def main() -> None:
    img = Image.new("RGB", (420, 594), (248, 246, 240))
    draw = ImageDraw.Draw(img)
    for y in range(60, 560, 28):
        draw.rectangle([50, y, 370, y + 8], fill=(120, 130, 140))
    draw.rectangle([50, 30, 250, 46], fill=(40, 48, 60))
    jpg = io.BytesIO()
    img.save(jpg, format="JPEG", quality=88)
    jpg_path = "/tmp/zscan-fixture.jpg"
    with open(jpg_path, "wb") as fh:
        fh.write(jpg.getvalue())

    pdfmetrics.registerFont(TTFont("DejaVu", find_font()))
    c = canvas.Canvas("/tmp/zscan-fixture-raw.pdf", pagesize=A4,
                      title="zScan sample (raw)", author="fixture",
                      initialFontName="DejaVu", initialFontSize=13)
    c.setFillColorRGB(1, 1, 1)
    c.rect(0, 0, A4[0], A4[1], fill=1, stroke=0)
    c.drawImage(jpg_path, 40, 60, width=A4[0] - 80, height=A4[1] - 160,
                preserveAspectRatio=True)
    c.setFillColorRGB(0.05, 0.05, 0.08)
    c.setFont("DejaVu", 13)
    c.drawString(48, A4[1] - 42, "zScan sample page - fixture text 123")
    c.showPage()
    c.save()

    with open("/tmp/zscan-fixture-raw.pdf", "rb") as fh:
        raw = bytearray(fh.read())
    assert raw[:9] == b"%PDF-1.3\n", raw[:9]
    raw[:9] = b"%PDF-1.4\n"  # same length: xref offsets stay valid

    # Normalize stream framing (EOL before endstream) via pikepdf/qpdf.
    # Writing each stream back marks it modified so qpdf rewrites its framing
    # instead of copying ReportLab's non-compliant bytes verbatim.
    import pikepdf

    with open("/tmp/zscan-fixture-14.pdf", "wb") as fh:
        fh.write(bytes(raw))
    pdf = pikepdf.open("/tmp/zscan-fixture-14.pdf")
    for obj in pdf.objects:
        if isinstance(obj, pikepdf.Stream):
            obj.write(obj.read_raw_bytes(), filter=obj.get("/Filter"))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    pdf.save(OUT, compress_streams=False,
             object_stream_mode=pikepdf.ObjectStreamMode.disable)
    size = os.path.getsize(OUT)
    with open(OUT, "rb") as fh:
        head = fh.read()
    assert head[:9] == b"%PDF-1.4\n", head[:9]
    assert b"\nxref\n" in head, "fixture must keep a classic xref table"
    print(f"wrote {OUT} ({size} bytes)")


if __name__ == "__main__":
    main()
