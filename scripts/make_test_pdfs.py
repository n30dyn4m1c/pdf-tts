#!/usr/bin/env python3
"""Generates the PDF fixtures used by app/src/test/.../PdfPipelineTest.

Requires reportlab (pip install reportlab). Output: app/src/test/resources/pdf/
  two_column_paper.pdf  - 2 columns, running header, page numbers, hyphenated words,
                          citation markers, abbreviations
  long_book.pdf         - 40 pages of single-column justified prose
  scanned.pdf           - image-only page (no text layer), like a scanned document
"""
import os
import sys

from reportlab.lib.pagesizes import A4
from reportlab.pdfgen import canvas

OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(__file__), "..", "app", "src", "test", "resources", "pdf")
os.makedirs(OUT, exist_ok=True)
W, H = A4

PARAGRAPHS = [
    "Neural text-to-speech systems have improved dramatically in recent years [1, 2]. "
    "Dr. Smith showed that a well-trained model running on a phone can sound almost "
    "as natural as a human narrator, e.g. when reading long-form prose.",
    "The efficient approach described here reads documents sentence by sentence. Each sentence "
    "is converted into phonemes and then into a waveform, as illustrated in Fig. 2 of the "
    "original work by Jones et al. on mobile inference.",
    "Our evaluation used forty documents. Listeners rated the output on a five-point scale; "
    "the average score was 4.2, compared with 4.5 for recorded speech.",
]


def wrap(text, width_chars):
    """Greedy wrap that hyphenates long words at the margin, like typeset PDFs do."""
    lines, line = [], ""
    for word in text.split(" "):
        candidate = (line + " " + word).strip()
        if len(candidate) <= width_chars:
            line = candidate
        elif len(word) >= 8 and len(line) + 5 < width_chars:
            cut = width_chars - len(line) - 2
            lines.append((line + " " + word[:cut] + "-").strip())
            line = word[cut:]
        else:
            lines.append(line)
            line = word
    if line:
        lines.append(line)
    return lines


def two_column_paper(path):
    c = canvas.Canvas(path, pagesize=A4)
    c.setTitle("On-Device Speech for Documents")
    col_w_chars = 42
    for page in range(1, 4):
        c.setFont("Helvetica", 8)
        c.drawString(72, H - 40, "Journal of Mobile Speech, Vol. 7")  # running header
        c.drawCentredString(W / 2, 30, str(page))  # page number
        c.setFont("Helvetica", 10)
        for col in range(2):
            x = 72 + col * (W - 144) / 2 + (10 if col else 0)
            y = H - 80
            for p in PARAGRAPHS:
                for line in wrap(f"[p{page}c{col}] " + p, col_w_chars):
                    c.drawString(x, y, line)
                    y -= 13
                y -= 13  # blank line between paragraphs
        c.showPage()
    c.save()


def long_book(path):
    c = canvas.Canvas(path, pagesize=A4)
    sentence = ("It was a quiet evening in the small harbour town, and the lamps were "
                "being lit one by one along the water. ")
    for page in range(1, 41):
        c.setFont("Times-Roman", 11)
        y = H - 72
        for para in range(4):
            text = f"Page {page}, paragraph {para + 1}. " + sentence * 4
            for line in wrap(text.strip(), 85):
                c.drawString(72, y, line)
                y -= 14
            y -= 10
        c.setFont("Times-Roman", 9)
        c.drawCentredString(W / 2, 30, f"Page {page} of 40")
        c.showPage()
    c.save()


def scanned(path):
    c = canvas.Canvas(path, pagesize=A4)
    # Draw "text" as vector shapes only: there is no text layer, like a scan.
    for i in range(30):
        c.rect(72, H - 80 - i * 18, 300 + (i * 37) % 150, 8, fill=1, stroke=0)
    c.showPage()
    c.save()


two_column_paper(os.path.join(OUT, "two_column_paper.pdf"))
long_book(os.path.join(OUT, "long_book.pdf"))
scanned(os.path.join(OUT, "scanned.pdf"))
print("written to", os.path.abspath(OUT))
