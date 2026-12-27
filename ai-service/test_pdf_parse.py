import unittest
import zipfile
from io import BytesIO
from pathlib import Path

from app.pdf_parse import _join_positioned_fragments, parse_document, parse_pdf, validate_resource_limits, ResourceLimitError
from unittest.mock import patch


def docx_bytes(paragraphs: list[str]) -> bytes:
    body = []
    for text in paragraphs:
        if text == "\f":
            body.append(
                '<w:p><w:r><w:br w:type="page"/></w:r></w:p>'
            )
        else:
            escaped = (
                text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
            )
            body.append(f"<w:p><w:r><w:t>{escaped}</w:t></w:r></w:p>")
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{''.join(body)}</w:body></w:document>"
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>'
        "</Relationships>"
    )
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("_rels/.rels", rels)
        archive.writestr("word/document.xml", document)
    return buffer.getvalue()


def table_docx_bytes() -> bytes:
    def cell(text, span=1):
        escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        span_xml = f'<w:tcPr><w:gridSpan w:val="{span}"/></w:tcPr>' if span > 1 else ""
        return f"<w:tc>{span_xml}<w:p><w:r><w:t>{escaped}</w:t></w:r></w:p></w:tc>"

    rows = [
        "<w:tr>" + cell("区域") + cell("销售额", 2) + cell("退货额") + "</w:tr>",
        "<w:tr>" + cell("区域") + cell("线上") + cell("线下") + cell("合计") + "</w:tr>",
        "<w:tr>" + cell("华东") + cell("18420") + cell("9600") + cell("310") + "</w:tr>",
        "<w:tr>" + cell("华南") + cell("14210") + cell("8800") + cell("270") + "</w:tr>",
    ]
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        "<w:body>"
        "<w:p><w:r><w:t>门店季度经营表。下表是各区域的经营记录。</w:t></w:r></w:p>"
        f"<w:tbl>{''.join(rows)}</w:tbl>"
        "<w:p><w:r><w:t>阅读时请同时看行名和表头。</w:t></w:r></w:p>"
        "</w:body></w:document>"
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>'
        "</Relationships>"
    )
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("_rels/.rels", rels)
        archive.writestr("word/document.xml", document.encode("utf-8"))
    return buffer.getvalue()


def styled_docx_bytes(paragraphs: list) -> bytes:
    body = []
    for spec in paragraphs:
        text = spec if isinstance(spec, str) else spec.get("text", "")
        escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        pPr_parts = []
        rPr_parts = []
        if isinstance(spec, dict):
            if spec.get("style"):
                pPr_parts.append(f'<w:pStyle w:val="{spec["style"]}"/>')
            if spec.get("outline") is not None:
                pPr_parts.append(f'<w:outlineLvl w:val="{spec["outline"]}"/>')
            if spec.get("bold"):
                rPr_parts.append("<w:b/>")
            if spec.get("size"):
                rPr_parts.append(f'<w:sz w:val="{int(spec["size"] * 2)}"/>')
        pPr = f"<w:pPr>{''.join(pPr_parts)}</w:pPr>" if pPr_parts else ""
        rPr = f"<w:rPr>{''.join(rPr_parts)}</w:rPr>" if rPr_parts else ""
        body.append(f"<w:p>{pPr}<w:r>{rPr}<w:t>{escaped}</w:t></w:r></w:p>")
    document = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">'
        f"<w:body>{''.join(body)}</w:body></w:document>"
    )
    content_types = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">'
        '<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>'
        '<Default Extension="xml" ContentType="application/xml"/>'
        '<Override PartName="/word/document.xml" '
        'ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>'
        "</Types>"
    )
    rels = (
        '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
        '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'
        '<Relationship Id="rId1" '
        'Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" '
        'Target="word/document.xml"/>'
        "</Relationships>"
    )
    buffer = BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        archive.writestr("[Content_Types].xml", content_types)
        archive.writestr("_rels/.rels", rels)
        archive.writestr("word/document.xml", document)
    return buffer.getvalue()


def text_pdf(pages: list[str]) -> bytes:
    objects = []

    def add(body: str) -> int:
        objects.append(body)
        return len(objects)

    font_id = add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    content_ids = []
    for text in pages:
        escaped = text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        stream = f"BT /F1 12 Tf 72 720 Td ({escaped}) Tj ET"
        content_ids.append(add(f"<< /Length {len(stream)} >>\nstream\n{stream}\nendstream"))
    page_ids = []
    for content_id in content_ids:
        page_ids.append(add(
            "<< /Type /Page /Parent PAGES 0 R /MediaBox [0 0 612 792] "
            f"/Contents {content_id} 0 R /Resources << /Font << /F1 {font_id} 0 R >> >> >>"
        ))
    kids = " ".join(f"{page_id} 0 R" for page_id in page_ids)
    pages_id = add(f"<< /Type /Pages /Kids [{kids}] /Count {len(page_ids)} >>")
    catalog_id = add(f"<< /Type /Catalog /Pages {pages_id} 0 R >>")
    objects[pages_id - 1] = objects[pages_id - 1]  # keep order stable
    rendered = []
    for index, body in enumerate(objects, start=1):
        if index == pages_id:
            body = body.replace("PAGES 0 R", f"{pages_id} 0 R")
        else:
            body = body.replace("PAGES 0 R", f"{pages_id} 0 R")
        rendered.append(body)
    objects = rendered
    out = bytearray(b"%PDF-1.4\n")
    offsets = [0]
    for index, body in enumerate(objects, start=1):
        offsets.append(len(out))
        out.extend(f"{index} 0 obj\n{body}\nendobj\n".encode("ascii"))
    xref = len(out)
    out.extend(f"xref\n0 {len(objects) + 1}\n".encode("ascii"))
    out.extend(b"0000000000 65535 f \n")
    for offset in offsets[1:]:
        out.extend(f"{offset:010d} 00000 n \n".encode("ascii"))
    out.extend(
        f"trailer << /Size {len(objects) + 1} /Root {catalog_id} 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode("ascii")
    )
    return bytes(out)


class PdfParseTest(unittest.TestCase):
    def test_reads_real_pages(self):
        pdf = text_pdf([
            "Scenic guide page one.",
            "",
            "SQL query page three.",
        ])
        pages = parse_pdf(pdf)
        self.assertEqual(len(pages), 3)
        self.assertEqual(pages[0]["page"], 1)
        self.assertIn("Scenic guide", pages[0]["text"])
        self.assertEqual(pages[1]["text"].strip(), "")
        self.assertEqual(pages[2]["page"], 3)
        self.assertIn("SQL query", pages[2]["text"])

    def test_reads_docx_paragraphs_and_page_break(self):
        data = docx_bytes(["Loading dock.", "\f", "Second page."])
        pages = parse_document(data, "notes.docx")
        self.assertEqual(pages, [
            {"page": 1, "text": "Loading dock.", "headings": []},
            {"page": 2, "text": "Second page.", "headings": []},
        ])

    def test_keeps_table_header_with_each_cell(self):
        pages = parse_document(table_docx_bytes(), "store-quarters.docx")
        text = pages[0]["text"]
        self.assertIn("华南 | 销售额/线上 | 销售额线上 线上销售额 = 14210", text)
        self.assertIn("华东 | 销售额/线下 | 销售额线下 线下销售额 = 9600", text)
        self.assertIn("华东 | 退货额/合计 | 退货额合计 合计退货额 = 310", text)
        self.assertEqual(text.count("18420"), 1)
        self.assertEqual(text.count("14210"), 1)
        self.assertNotIn("18420", text.split("华东 |")[0])
        self.assertTrue(text.strip().endswith("阅读时请同时看行名和表头。"))

    def test_rejects_legacy_doc(self):
        with self.assertRaises(ValueError):
            parse_document(b"\xd0\xcf\x11\xe0", "notes.doc")

    def test_rejects_empty_bytes(self):
        with self.assertRaises(ValueError):
            parse_pdf(b"")

    def test_inserts_space_between_positioned_latin_words(self):
        text = _join_positioned_fragments([
            (307, 1695, 42.5, "Four"),
            (427, 1695, 34.3, "score"),
            (551, 1695, 41.7, "and"),
            (645, 1695, 37.3, "seven"),
            (776, 1695, 36.0, "years"),
            (900, 1695, 40.0, "ago"),
        ])
        self.assertEqual(text, "Four score and seven years ago")

    def test_repairs_a_fully_glued_latin_line(self):
        from app.pdf_parse import _repair_glued_words

        plain = "Fourscoreandsevenyearsago"
        text = _repair_glued_words(plain, [
            (307, 1695, 42.5, "Four"),
            (427, 1695, 34.3, "score"),
            (551, 1695, 41.7, "and"),
            (645, 1695, 37.3, "seven"),
            (776, 1695, 36.0, "years"),
            (900, 1695, 40.0, "ago"),
        ])
        self.assertEqual(text, "Four score and seven years ago")

    def test_repairs_a_glue_that_starts_with_a_quotation_mark(self):
        from app.pdf_parse import _repair_glued_words

        plain = 'dedicatedtothepropositionthat"allmenarecreatedequal"'
        text = _repair_glued_words(plain, [
            (340.0, 1538.0, 32.5, "that"),
            (434.0, 1539.0, 28.75, '"all'),
            (523.0, 1539.0, 47.22, "men"),
            (629.0, 1538.0, 35.56, "are"),
            (713.0, 1538.0, 35.48, "created"),
            (883.0, 1538.0, 38.06, 'equal"'),
        ])
        self.assertIn('"all men are created equal"', text)
        self.assertNotIn("allmenarecreatedequal", text)

    def test_repairs_a_line_wrap_that_pypdf_joined(self):
        from app.pdf_parse import _repair_glued_words

        plain = "publishedinTheCenturyMagazine"
        text = _repair_glued_words(plain, [
            (1200.0, 1926.0, 42.4, "published"),
            (180.0, 1864.0, 39.2, "in"),
            (280.0, 1864.0, 39.2, "The"),
            (400.0, 1864.0, 39.2, "Century"),
            (700.0, 1864.0, 39.2, "Magazine"),
        ])
        self.assertIn("published in", text)
        self.assertNotIn("publishedin", text)

    def test_repairs_a_one_letter_word_between_longer_words(self):
        from app.pdf_parse import _repair_glued_words

        plain = "onagreatbattlefield"
        text = _repair_glued_words(plain, [
            (400.0, 1304.0, 38.3, "on"),
            (539.0, 1304.0, 38.3, "a"),
            (583.0, 1305.0, 33.7, "great"),
            (702.0, 1304.0, 31.7, "battle"),
            (900.0, 1304.0, 31.7, "field"),
        ])
        self.assertIn("on a great battle field", text)
        self.assertNotIn("onagreat", text)

    def test_does_not_split_a_short_glue_inside_a_longer_word(self):
        from app.pdf_parse import _repair_glued_words

        plain = "Original Mariuscript. We havecome to dedicate."
        text = _repair_glued_words(plain, [
            (100, 10, 30, "in"),
            (160, 10, 30, "a"),
            (300, 10, 40, "have"),
            (420, 10, 40, "come"),
        ])
        self.assertIn("Original", text)
        self.assertNotIn("Origin al", text)
        self.assertIn("have come", text)

    def test_keeps_newline_already_present_in_fragment(self):
        text = _join_positioned_fragments([
            (0, 4, 14, "The United States Constitution\n"),
            (0, 15, 9, "Public domain"),
        ])
        self.assertEqual(text, "The United States Constitution\nPublic domain")

    def test_keeps_cjk_glyphs_together(self):
        text = _join_positioned_fragments([
            (10, 100, 20, "春"),
            (32, 100, 20, "晓"),
            (54, 100, 20, "不"),
            (76, 100, 20, "觉"),
        ])
        self.assertEqual(text, "春晓不觉")

    def test_gettysburg_text_layer_keeps_word_spaces(self):
        pdf = Path(__file__).resolve().parents[1] / "data" / "kb" / "real" / "gettysburg-address-scan.pdf"
        pages = parse_pdf(pdf.read_bytes())
        text = "\n".join(page["text"] for page in pages)
        self.assertIn("Four score and seven years ago", text)
        self.assertNotIn("Fourscoreandsevenyearsago", text)
        self.assertIn("Copied from", text)
        self.assertNotIn("Copiedfrom", text)
        self.assertNotIn("theFinal", text)
        self.assertNotIn("picblishedin", text)

    def test_text_quality_metrics_on_clean_text(self):
        from app.pdf_parse import _text_quality

        quality = _text_quality("Four score and seven years ago. Copied from a public source.")
        self.assertGreater(quality["printableRatio"], 0.9)
        self.assertEqual(quality["replacementRatio"], 0.0)
        self.assertEqual(quality["gluedWordRatio"], 0.0)
        self.assertGreater(quality["alphaHanRatio"], 0.9)
        self.assertEqual(quality["repeatedLineRatio"], 0.0)

    def test_text_quality_flags_replacement_chars(self):
        from app.pdf_parse import _is_suspicious_page, _text_quality

        text = "Broken \ufffd\ufffd text layer \ufffd from a bad scan."
        quality = _text_quality(text)
        self.assertGreater(quality["replacementRatio"], 0.0)
        self.assertTrue(_is_suspicious_page(text, quality))

    def test_text_quality_flags_glued_words(self):
        from app.pdf_parse import _is_suspicious_page, _text_quality

        text = "Fourscoreandsevenyearsagoourfathersbroughtforth"
        quality = _text_quality(text)
        self.assertGreater(quality["gluedWordRatio"], 0.0)

    def test_pdf_page_dto_keeps_native_source_and_quality(self):
        pages = parse_pdf(text_pdf(["Scenic guide page one."]))
        page = pages[0]
        self.assertEqual(page["page"], 1)
        self.assertEqual(page["pageLabel"], "1")
        self.assertEqual(page["sourceType"], "native")
        self.assertEqual(page["selectedText"], page["text"])
        self.assertIn("Scenic guide", page["text"])
        self.assertEqual(page["ocrConfidence"], 0.0)
        self.assertIn("printableRatio", page["textQuality"])
        self.assertIn("replacementRatio", page["textQuality"])
        self.assertIn("gluedWordRatio", page["textQuality"])
        self.assertIn("spaceNewlineScore", page["textQuality"])
        self.assertIn("alphaHanRatio", page["textQuality"])
        self.assertIn("repeatedLineRatio", page["textQuality"])
        self.assertIn("ocrConfidence", page["textQuality"])
        self.assertEqual(page["headings"], [])
        self.assertEqual(page["tables"], [])

    def test_docx_heading_metadata_from_styles(self):
        data = styled_docx_bytes([
            {"text": "1 概述", "style": "Heading1", "bold": True, "size": 18},
            {"text": "正文内容。", "size": 12},
            {"text": "1.1 背景", "style": "Heading2", "bold": True, "size": 14},
            {"text": "更多内容。", "size": 12},
        ])
        pages = parse_document(data, "headings.docx")
        self.assertEqual(len(pages), 1)
        headings = pages[0]["headings"]
        self.assertEqual(len(headings), 2)
        first = headings[0]
        self.assertEqual(first["text"], "1 概述")
        self.assertEqual(first["id"], "p1-h1")
        self.assertEqual(first["wordHeading"], "Heading1")
        self.assertTrue(first["bold"])
        self.assertEqual(first["fontSize"], 18.0)
        self.assertEqual(first["numbering"], "1")
        second = headings[1]
        self.assertEqual(second["id"], "p1-h2")
        self.assertEqual(second["wordHeading"], "Heading2")
        self.assertEqual(second["numbering"], "1.1")

    def test_docx_outline_level_without_heading_style(self):
        data = styled_docx_bytes([
            {"text": "第1章 总则", "outline": 0},
            {"text": "内容。", "size": 12},
        ])
        pages = parse_document(data, "outline.docx")
        self.assertEqual(pages[0]["headings"][0]["outlineLevel"], 0)

    def test_docx_skips_toc_dot_leaders(self):
        data = styled_docx_bytes([
            {"text": "1 概述……3", "style": "TOC1"},
            {"text": "正文。", "size": 12},
        ])
        pages = parse_document(data, "toc.docx")
        self.assertEqual(pages[0]["headings"], [])

    def test_pdf_heading_numbering_and_coordinates(self):
        pages = parse_pdf(text_pdf(["1 Overview here is content."]))
        headings = pages[0]["headings"]
        self.assertEqual(len(headings), 1)
        heading = headings[0]
        self.assertEqual(heading["id"], "p1-h1")
        self.assertEqual(heading["numbering"], "1")
        self.assertEqual(heading["page"], 1)
        self.assertEqual(heading["fontSize"], 12.0)
        self.assertEqual(heading["x"], 72.0)
        self.assertEqual(heading["y"], 720.0)

    def test_detect_numbering_variants(self):
        from app.pdf_parse import _detect_numbering

        self.assertEqual(_detect_numbering("1.2 附件清单"), "1.2")
        self.assertEqual(_detect_numbering("一、概述"), "一、")
        self.assertEqual(_detect_numbering("（二）背景"), "（二）")
        self.assertEqual(_detect_numbering("Article I Scope"), "Article I")
        self.assertEqual(_detect_numbering("Section 2 Terms"), "Section 2")

    def test_validate_limits_rejects_oversized_compressed_file(self):
        from app.pdf_parse import RESOURCE_LIMITS

        data = b"\x00" * (RESOURCE_LIMITS["max_compressed_bytes"] + 1)
        with self.assertRaises(ResourceLimitError) as ctx:
            validate_resource_limits(data, "huge.pdf")
        self.assertEqual(ctx.exception.code, "FILE_TOO_LARGE")
        self.assertEqual(ctx.exception.status_code, 413)

    def test_validate_limits_rejects_too_many_pdf_pages(self):
        pdf = text_pdf(["page"] * 151)
        with self.assertRaises(ResourceLimitError) as ctx:
            validate_resource_limits(pdf, "many.pdf")
        self.assertEqual(ctx.exception.code, "PDF_TOO_MANY_PAGES")
        self.assertEqual(ctx.exception.status_code, 422)

    def test_validate_limits_rejects_oversized_image_pixels(self):
        from PIL import Image

        from app.pdf_parse import RESOURCE_LIMITS

        buffer = BytesIO()
        Image.new("RGB", (8, 8), "white").save(buffer, format="PNG")
        with patch.dict(RESOURCE_LIMITS, {"max_image_pixels": 32}):
            with self.assertRaises(ResourceLimitError) as ctx:
                validate_resource_limits(buffer.getvalue(), "small.png")
            self.assertEqual(ctx.exception.code, "IMAGE_TOO_LARGE")

    def test_validate_limits_rejects_oversized_docx_xml(self):
        from app.pdf_parse import RESOURCE_LIMITS

        docx = docx_bytes(["hello"])
        with patch.dict(RESOURCE_LIMITS, {"max_docx_xml_bytes": 8}):
            with self.assertRaises(ResourceLimitError) as ctx:
                validate_resource_limits(docx, "big.docx")
            self.assertEqual(ctx.exception.code, "DOCX_XML_TOO_LARGE")

    def test_validate_limits_accepts_normal_documents(self):
        validate_resource_limits(text_pdf(["Scenic guide page one."]), "ok.pdf")
        validate_resource_limits(docx_bytes(["hello"]), "ok.docx")


if __name__ == "__main__":
    unittest.main()
