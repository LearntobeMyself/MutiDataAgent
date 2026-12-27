import logging
import os
import re
import tempfile
import threading
import time
from io import BytesIO

from pypdf import PdfReader, PdfWriter

logger = logging.getLogger("app.pdf_parse")
if not logger.handlers:
    _handler = logging.StreamHandler()
    _handler.setFormatter(logging.Formatter("%(levelname)s %(name)s %(message)s"))
    logger.addHandler(_handler)
logger.setLevel(logging.INFO)
logger.propagate = False

# A text layer shorter than this is treated as a scan page.
MIN_NATIVE_TEXT_CHARS = 20

_ocr_engine = None

# ===== 资源限制（整改方案 §7.3）=====
RESOURCE_LIMITS = {
    "max_compressed_bytes": 20 * 1024 * 1024,
    "max_pdf_pages": 150,
    "max_pdf_estimated_pixels": 160_000_000,
    "max_image_pixels": 40_000_000,
    "max_docx_xml_bytes": 50 * 1024 * 1024,
    "max_docx_uncompressed_bytes": 200 * 1024 * 1024,
    "max_ocr_concurrency": 2,
    "parse_timeout_seconds": 300.0,
}

# OCR 并发门：限制同时占用 PaddleOCR 的解析任务（§7.3）。
_ocr_semaphore = threading.BoundedSemaphore(RESOURCE_LIMITS["max_ocr_concurrency"])


class ResourceLimitError(Exception):
    """解析资源超限时抛出，附带 HTTP 状态码与错误码，供 FastAPI 层映射。"""

    def __init__(self, code: str, message: str, status_code: int = 422):
        super().__init__(message)
        self.code = code
        self.message = message
        self.status_code = status_code


def validate_resource_limits(data: bytes, filename: str = "") -> None:
    """在真正解析前做轻量资源校验，避免超大/炸弹文件拖垮解析进程。"""
    if len(data) > RESOURCE_LIMITS["max_compressed_bytes"]:
        raise ResourceLimitError(
            "FILE_TOO_LARGE", f"压缩后大小 {len(data)} 字节超过限制 {RESOURCE_LIMITS['max_compressed_bytes']}", 413
        )
    kind = _upload_kind(data, filename)
    if kind == "pdf":
        _validate_pdf_resources(data)
    elif kind == "image":
        _validate_image_resources(data)
    elif kind == "docx":
        _validate_docx_resources(data)


def _validate_pdf_resources(data: bytes) -> None:
    try:
        reader = PdfReader(BytesIO(data))
    except Exception:
        # 非法 PDF 交由解析阶段报错；这里不做资源判定。
        return
    page_count = len(reader.pages)
    if page_count > RESOURCE_LIMITS["max_pdf_pages"]:
        raise ResourceLimitError(
            "PDF_TOO_MANY_PAGES",
            f"PDF 页数 {page_count} 超过限制 {RESOURCE_LIMITS['max_pdf_pages']}",
            422,
        )
    total_pixels = 0.0
    for page in reader.pages:
        box = page.mediabox
        total_pixels += abs(float(box.width)) * abs(float(box.height))
    if total_pixels > RESOURCE_LIMITS["max_pdf_estimated_pixels"]:
        raise ResourceLimitError("PDF_TOO_LARGE", "PDF 版面总像素估算超过限制", 422)


def _validate_image_resources(data: bytes) -> None:
    try:
        from PIL import Image

        with Image.open(BytesIO(data)) as image:
            width, height = image.size
    except Exception:
        return
    if width * height > RESOURCE_LIMITS["max_image_pixels"]:
        raise ResourceLimitError(
            "IMAGE_TOO_LARGE", f"图片像素 {width}x{height} 超过限制", 422
        )


def _validate_docx_resources(data: bytes) -> None:
    import zipfile

    try:
        archive = zipfile.ZipFile(BytesIO(data))
    except zipfile.BadZipFile:
        return
    names = set(archive.namelist())
    xml_info = archive.getinfo("word/document.xml") if "word/document.xml" in names else None
    if xml_info is not None and xml_info.file_size > RESOURCE_LIMITS["max_docx_xml_bytes"]:
        raise ResourceLimitError("DOCX_XML_TOO_LARGE", "DOCX 的 document.xml 解压后超过限制", 422)
    total_uncompressed = sum(member.file_size for member in archive.infolist())
    if total_uncompressed > RESOURCE_LIMITS["max_docx_uncompressed_bytes"]:
        raise ResourceLimitError("DOCX_TOO_LARGE", "DOCX 解压后总大小超过限制", 422)


def parse_document(data: bytes, filename: str = "") -> list[dict]:
    kind = _upload_kind(data, filename)
    if kind == "pdf":
        return parse_pdf(data)
    if kind == "image":
        text = _ocr_image(data)
        return [{"page": 1, "text": text, "headings": []}]
    if kind == "docx":
        return parse_docx(data)
    if kind == "doc":
        raise ValueError("legacy .doc files cannot be parsed")
    raise ValueError("only PDF, PNG, JPEG and DOCX files can be parsed")


def parse_pdf(data: bytes) -> list[dict]:
    if not data:
        raise ValueError("PDF is empty")
    reader = PdfReader(BytesIO(data))
    pages = []
    deadline = time.monotonic() + RESOURCE_LIMITS["parse_timeout_seconds"]
    for index, page in enumerate(reader.pages, start=1):
        if time.monotonic() > deadline:
            raise ResourceLimitError("PARSE_TIMEOUT", "整文档解析超时", 422)
        native_text = _extract_page_text(page)
        quality = _text_quality(native_text)
        selected_text = native_text
        source_type = "native"
        ocr_text = ""
        ocr_conf = 0.0
        selection_reason = "原生文字层质量合格，未启用 OCR"

        if _is_suspicious_page(native_text, quality):
            logger.info("page %s native text is suspicious, running OCR", index)
            ocr_text, ocr_conf = _ocr_page(page)
            ocr_quality = _text_quality(ocr_text)
            if not native_text.strip():
                source_type = "ocr"
                selection_reason = "原生文字层为空/近乎扫描页，直接采用 OCR 结果"
                selected_text = ocr_text
                quality = ocr_quality
            elif _alnum_count(ocr_text) > _alnum_count(native_text) * 1.2:
                source_type = "hybrid"
                selection_reason = "原生文字层可疑，OCR 回收了更多有效字符，采用 OCR 结果"
                selected_text = ocr_text
                quality = ocr_quality
            else:
                selection_reason = "原生文字层可疑但 OCR 未回收更多内容，保留原生文字"
        else:
            logger.info("page %s uses pypdf", index)

        headings = _pdf_headings(index, page)
        pages.append(
            _page_dto(index, native_text, ocr_text, ocr_conf, quality, selected_text, source_type, selection_reason, headings)
        )
    return pages


def _page_dto(
    page_index: int,
    native_text: str,
    ocr_text: str,
    ocr_conf: float,
    quality: dict,
    selected_text: str,
    source_type: str,
    selection_reason: str,
    headings: list[dict] | None = None,
) -> dict:
    quality = dict(quality)
    quality["ocrConfidence"] = round(float(ocr_conf or 0.0), 4)
    return {
        "page": page_index,
        "pageLabel": str(page_index),
        "sourceType": source_type,
        "nativeText": native_text,
        "ocrText": ocr_text,
        "ocrConfidence": round(float(ocr_conf or 0.0), 4),
        "textQuality": quality,
        "selectedText": selected_text,
        "selectionReason": selection_reason,
        "headings": headings or [],
        "tables": [],
        # 兼容后端 PageText(page, text)：仍提供 text 作为最终选中文本。
        "text": selected_text,
    }


def _is_suspicious_page(text: str, quality: dict) -> bool:
    """只有质量可疑的页才进入双路 OCR，控制时延。"""
    if len(text.strip()) < MIN_NATIVE_TEXT_CHARS:
        return True
    if quality.get("printableRatio", 1.0) < 0.80:
        return True
    if quality.get("replacementRatio", 0.0) > 0.01:
        return True
    if quality.get("gluedWordRatio", 0.0) > 0.15:
        return True
    if quality.get("repeatedLineRatio", 0.0) > 0.5:
        return True
    return False


def _text_quality(text: str) -> dict:
    """文字层质量指标（整改方案 §7.2），全部归一化到 0~1。"""
    if not text:
        return {
            "printableRatio": 0.0,
            "replacementRatio": 0.0,
            "gluedWordRatio": 0.0,
            "spaceNewlineScore": 0.0,
            "alphaHanRatio": 0.0,
            "repeatedLineRatio": 0.0,
        }
    total = len(text)
    # 1) 可打印字符比例（含空白控制字符）。
    printable = sum(1 for ch in text if ch.isprintable() or ch in "\t\n\r")
    printable_ratio = printable / total if total else 0.0
    # 2) Unicode 替换字符比例。
    replacement_ratio = text.count("\ufffd") / total if total else 0.0
    # 3) 超长粘连词比例（拉丁/文字超长，判定为粘连）。
    words = re.findall(r"[A-Za-z0-9\u4e00-\u9fff]+", text)
    glued = sum(1 for w in words if len(w) > 25)
    glued_ratio = glued / len(words) if words else 0.0
    # 4) 空格与换行合理性。
    space_newline = _space_newline_score(text)
    # 5) 字母/汉字比例（非空白字符中字母或汉字的占比）。
    non_blank = sum(1 for ch in text if not ch.isspace())
    alpha_han = sum(1 for ch in text if ch.isalnum() or "\u4e00" <= ch <= "\u9fff")
    alpha_han_ratio = alpha_han / non_blank if non_blank else 0.0
    # 6) 重复行比例。
    lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
    repeated_lines = (len(lines) - len(set(lines))) if lines else 0
    repeated_ratio = repeated_lines / len(lines) if lines else 0.0
    return {
        "printableRatio": round(printable_ratio, 4),
        "replacementRatio": round(replacement_ratio, 4),
        "gluedWordRatio": round(glued_ratio, 4),
        "spaceNewlineScore": round(space_newline, 4),
        "alphaHanRatio": round(alpha_han_ratio, 4),
        "repeatedLineRatio": round(repeated_ratio, 4),
    }


def _space_newline_score(text: str) -> float:
    """空格与换行合理性：空格/换行占比异常（逐字空格、无换行巨段）时降低得分。"""
    if not text:
        return 0.0
    space_ratio = text.count(" ") / len(text)
    newline_ratio = text.count("\n") / len(text)
    score = 0.0
    if space_ratio <= 0.35:
        score += 0.5
    if newline_ratio <= 0.08:
        score += 0.5
    if len(text) > 2000 and newline_ratio == 0.0:
        score -= 0.3
    return max(0.0, min(1.0, score))


# ===== 标题候选元数据（整改方案 §7.4）=====

_DECIMAL_HEAD = re.compile(r"^(\d+(?:\.\d+)*)\s*[\.、．]?\s+")
_CN_HEAD = re.compile(r"^(第[一二三四五六七八九十百\d]+[章节篇条]|[一二三四五六七八九十]+、|（[一二三四五六七八九十]+）)\s*")
_LEGAL_HEAD = re.compile(r"(?i)^(Article|Section|Chapter|Part|Clause|Rule)\s+([IVXLCDM]+|\d+)\s*")


def _detect_numbering(text: str) -> str | None:
    """识别标题前导编号，返回规范化 token；无编号返回 None。"""
    stripped = (text or "").strip()
    if not stripped:
        return None
    match = _DECIMAL_HEAD.match(stripped)
    if match:
        return match.group(1)
    match = _CN_HEAD.match(stripped)
    if match:
        return match.group(1)
    match = _LEGAL_HEAD.match(stripped)
    if match:
        return f"{match.group(1)} {match.group(2).upper()}"
    return None


def _looks_like_toc_entry(text: str) -> bool:
    """目录点线（“……”或英文点线）不作为标题。"""
    stripped = (text or "").strip()
    return bool(re.search(r"…{2,}", stripped) or re.search(r"\.{5,}", stripped))


def _median(values: list[float]) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    n = len(ordered)
    mid = n // 2
    if n % 2:
        return ordered[mid]
    return (ordered[mid - 1] + ordered[mid]) / 2.0


def _font_name(font) -> str:
    if font is None:
        return ""
    if hasattr(font, "get"):
        base = font.get("/BaseFont")
        if base is not None:
            return str(base)
    return ""


def _font_is_bold(name: str) -> bool:
    lowered = name.lower()
    return "bold" in lowered or "black" in lowered or "heavy" in lowered


def _extract_font_fragments(page) -> list[tuple[float, float, float, str, str]]:
    """收集 (x, y, font_size, font_name, text)，用于 PDF 标题判定。"""
    fragments = []

    def visit(text, cm, tm, font, size):
        if not text:
            return
        try:
            fragments.append((float(tm[4]), float(tm[5]), float(size or 0), _font_name(font), text))
        except (TypeError, ValueError, IndexError):
            return

    page.extract_text(visitor_text=visit)
    return fragments


def _group_fragments_by_line(fragments):
    """按 y 坐标把 fragment 聚成行，返回 (text, x, y, font_size, bold)。"""
    ordered = sorted(fragments, key=lambda f: (-f[1], f[0]))
    lines = []
    for x, y, size, name, text in ordered:
        placed = False
        for line in lines:
            if abs(line["y"] - y) <= 0.8 * max(size, line["size"], 1.0):
                line["parts"].append((x, text))
                line["size"] = max(line["size"], size)
                line["x"] = min(line["x"], x)
                line["bold"] = line["bold"] or _font_is_bold(name)
                placed = True
                break
        if not placed:
            lines.append({
                "y": y,
                "size": size,
                "x": x,
                "bold": _font_is_bold(name),
                "parts": [(x, text)],
            })
    result = []
    for line in lines:
        parts = sorted(line["parts"], key=lambda p: p[0])
        text = "".join(p[1] for p in parts)
        result.append((text, line["x"], line["y"], line["size"], line["bold"]))
    return result


def _pdf_headings(page_index: int, page) -> list[dict]:
    """PDF 页标题候选：编号命中或字号显著加粗的行。"""
    fragments = _extract_font_fragments(page)
    if not fragments:
        return []
    lines = _group_fragments_by_line(fragments)
    sizes = [line[3] for line in lines]
    median = _median(sizes)
    headings = []
    for text, x, y, size, bold in lines:
        stripped = text.strip()
        if not stripped or _looks_like_toc_entry(stripped):
            continue
        numbering = _detect_numbering(stripped)
        is_styled = bool(bold) or (median > 0 and size > median * 1.2)
        if not (numbering is not None or is_styled):
            continue
        if len(stripped) > 80:
            continue
        headings.append({
            "id": f"p{page_index}-h{len(headings) + 1}",
            "text": stripped,
            "page": page_index,
            "fontSize": round(float(size), 2),
            "bold": bool(bold),
            "wordHeading": None,
            "outlineLevel": None,
            "numbering": numbering,
            "x": round(float(x), 2),
            "y": round(float(y), 2),
        })
    return headings


def _extract_page_text(page) -> str:
    fragments = []

    def visit(text, cm, tm, font, size):
        if not text:
            return
        try:
            fragments.append((float(tm[4]), float(tm[5]), float(size or 0), text))
        except (TypeError, ValueError, IndexError):
            return

    plain = page.extract_text(visitor_text=visit) or ""
    if plain.strip():
        return _repair_glued_words(plain, fragments)
    restored = _join_positioned_fragments(fragments)
    return restored or plain


def _repair_glued_words(plain: str, fragments: list[tuple[float, float, float, str]]) -> str:
    """Put back a space only where pypdf concatenated two positioned Latin words.

    The rest of the page stays as pypdf extracted it, including line breaks.
    """
    text = plain
    previous = None
    for x, y, size, raw in fragments:
        word = raw.strip()
        if not word:
            continue
        if previous is not None:
            prev_x, prev_y, prev_size, prev_word = previous
            line_size = max(prev_size, size, 1.0)
            # pypdf can join the last word of a line to the first word of the next
            # line and drop both the line break and the space. x then jumps backward.
            wrapped = abs(y - prev_y) > 0.8 * line_size or x < prev_x - 0.2 * line_size
            if (
                _latin_chars(prev_word) >= 1
                and _latin_chars(word) >= 1
                and _latin_word_boundary(prev_word, word)
                and (wrapped or _opens_word_gap(prev_x, prev_size, prev_word, x, size))
            ):
                glue = prev_word + word
                spaced = prev_word + " " + word
                text = _glue_pattern(glue).sub(spaced, text, count=1)
        previous = (x, y, size, word)
    return text


def _join_positioned_fragments(fragments: list[tuple[float, float, float, str]]) -> str:
    """Insert a space between Latin words that the PDF drew as separate positioned runs.

    Some scans put each word in its own text object and omit the space character.
    pypdf then keeps the word only when its own gap heuristic fires. CJK glyphs stay
    together: a gap between Han characters is not a word space.
    """
    pieces = []
    previous = None
    for x, y, size, raw in fragments:
        text = _clean_fragment(raw)
        if not text.strip():
            continue
        if previous is None:
            pieces.append(text)
            previous = (x, y, size, text)
            continue
        prev_x, prev_y, prev_size, prev_text = previous
        line_size = max(prev_size, size, 1.0)
        boundary_prev = prev_text.rstrip(" \t")
        boundary_next = text.lstrip(" \t")
        if boundary_prev.endswith("\n") or boundary_next.startswith("\n"):
            pieces.append(text)
        elif abs(y - prev_y) > 0.8 * line_size or x < prev_x - 0.2 * line_size:
            pieces.append("\n")
            pieces.append(text)
        elif _latin_word_boundary(boundary_prev, boundary_next) and _opens_word_gap(
            prev_x, prev_size, boundary_prev, x, size
        ):
            pieces.append(" ")
            pieces.append(text.lstrip(" \t"))
        else:
            pieces.append(text)
        previous = (x, y, size, text)
    return "".join(pieces)


def _clean_fragment(raw: str) -> str:
    text = raw.replace("\r\n", "\n").replace("\r", "\n")
    lines = text.split("\n")
    return "\n".join(line.strip(" \t") for line in lines)


def _glue_pattern(glue: str):
    """Match a positioned concatenation without cutting into a longer Latin word.

    A glue that starts with a letter must not begin inside Original. A glue that
    starts with punctuation, such as a quotation mark, can follow a letter:
    that"allmen is that"all plus men, not a word that happens to contain allmen.
    """
    escaped = re.escape(glue)
    if glue[:1].isascii() and glue[:1].isalnum():
        escaped = r"(?<![A-Za-z])" + escaped
    return re.compile(escaped)


def _latin_chars(text: str) -> int:
    return sum(char.isascii() and char.isalnum() for char in text)


def _latin_word_boundary(previous: str, current: str) -> bool:
    if not previous or not current or previous.endswith("-"):
        return False
    prev_ch = previous[-1]
    next_ch = current[0]
    if not (next_ch.isascii() and next_ch.isalnum()):
        return False
    if prev_ch.isascii() and prev_ch.isalnum():
        return True
    return prev_ch in ",.;:!?)]}\"'”"


def _opens_word_gap(prev_x: float, prev_size: float, prev_text: str, next_x: float, next_size: float) -> bool:
    # 0.50 em underestimates Courier (0.60), so a real word space stays positive
    # and a single glyph advance does not.
    width = max(len(prev_text), 1) * 0.50 * max(prev_size, 1.0)
    gap = next_x - (prev_x + width)
    return gap > 0.45 * max(prev_size, next_size, 1.0)


def _get_ocr_engine():
    global _ocr_engine
    if _ocr_engine is None:
        from paddleocr import PaddleOCR

        # ch selects PP-OCRv6, which reads Chinese and Latin. en selects the same v6 weights.
        _ocr_engine = PaddleOCR(
            lang="ch",
            enable_mkldnn=False,
            use_doc_orientation_classify=True,
            use_doc_unwarping=False,
            use_textline_orientation=True,
        )
    return _ocr_engine


def _upload_kind(data: bytes, filename: str) -> str:
    name = (filename or "").lower()
    if data.startswith(b"%PDF") or name.endswith(".pdf"):
        return "pdf"
    if data.startswith(b"\x89PNG") or data.startswith(b"\xff\xd8"):
        return "image"
    if name.endswith((".png", ".jpg", ".jpeg")):
        return "image"
    if name.endswith(".docx"):
        return "docx"
    if name.endswith(".doc"):
        return "doc"
    return ""


_WORD_NS = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"


def parse_docx(data: bytes) -> list[dict]:
    import zipfile
    from xml.etree import ElementTree

    if not data:
        raise ValueError("Word file is empty")
    try:
        archive = zipfile.ZipFile(BytesIO(data))
    except zipfile.BadZipFile as exc:
        raise ValueError("Word file is not a docx package") from exc
    try:
        if "word/document.xml" not in archive.namelist():
            raise ValueError("Word file has no document.xml")
        root = ElementTree.fromstring(archive.read("word/document.xml"))
    finally:
        archive.close()
    body = root.find(_WORD_NS + "body")
    if body is None:
        raise ValueError("Word file has no body")
    pieces = []
    heading_pieces = []
    for child in list(body):
        if child.tag == _WORD_NS + "p":
            text = _docx_paragraph_text(child)
            pieces.append(text)
            heading_pieces.append(_docx_heading(child, text))
        elif child.tag == _WORD_NS + "tbl":
            lines = _docx_table_lines(child)
            if lines:
                pieces.append("\n".join(lines))
                heading_pieces.append(None)
    # 计算每个 piece 的起始页码，语义与原实现 "\n\n".join(...).split("\f") 一致。
    piece_page = []
    page = 1
    for piece in pieces:
        piece_page.append(page)
        page += piece.count("\f")
    pages = []
    for text in "\n\n".join(pieces).split("\f"):
        cleaned = text.strip()
        if cleaned or not pages:
            pages.append(cleaned)
    if not pages:
        pages = [""]
    headings_by_page: dict[int, list[dict]] = {}
    for piece, heading, page_no in zip(pieces, heading_pieces, piece_page):
        if heading is None:
            continue
        heading = dict(heading)
        heading["page"] = page_no
        page_headings = headings_by_page.setdefault(page_no, [])
        heading["id"] = f"p{page_no}-h{len(page_headings) + 1}"
        page_headings.append(heading)
    return [{"page": index, "text": text, "headings": headings_by_page.get(index, [])}
            for index, text in enumerate(pages, start=1)]


def _docx_table_lines(table) -> list[str]:
    grid = _docx_table_grid(table)
    header_rows = _header_row_count(grid)
    if header_rows == 0:
        return []
    lines = []
    for row in grid[header_rows:]:
        row_label = row[0].strip()
        for col in range(1, len(row)):
            value = row[col].strip()
            if not value:
                continue
            header = _column_header(grid, header_rows, col)
            if not header:
                continue
            label = _header_phrases(header)
            if row_label:
                lines.append(f"{row_label} | {header} | {label} = {value}")
            else:
                lines.append(f"{header} | {label} = {value}")
    return lines


def _docx_table_grid(table) -> list[list[str]]:
    rows = []
    for tr in table.findall(_WORD_NS + "tr"):
        expanded = []
        for tc in tr.findall(_WORD_NS + "tc"):
            text = _cell_text(tc)
            span = 1
            props = tc.find(_WORD_NS + "tcPr")
            if props is not None:
                grid_span = props.find(_WORD_NS + "gridSpan")
                if grid_span is not None:
                    raw = grid_span.attrib.get(_WORD_NS + "val", "1")
                    span = int(raw) if str(raw).isdigit() else 1
            expanded.extend([text] * max(span, 1))
        rows.append(expanded)
    width = max((len(row) for row in rows), default=0)
    return [row + [""] * (width - len(row)) for row in rows]


def _cell_text(cell) -> str:
    return "".join(_docx_paragraph_text(paragraph) for paragraph in cell.findall(_WORD_NS + "p")).strip()


def _header_row_count(grid) -> int:
    if len(grid) < 2:
        return 0
    if len(grid) >= 3 and _is_header_row(grid[1]) and _is_data_row(grid[2]):
        return 2
    return 1


def _is_header_row(row) -> bool:
    return not any(_is_number(cell) for cell in row) and any(cell.strip() for cell in row)


def _is_data_row(row) -> bool:
    return any(_is_number(cell) for cell in row)


def _is_number(text) -> bool:
    cleaned = str(text or "").replace(",", "").replace("，", "").strip()
    return bool(re.fullmatch(r"-?\d+(\.\d+)?", cleaned))


def _column_header(grid, header_rows, col) -> str:
    parts = []
    for row_index in range(header_rows):
        text = grid[row_index][col].strip()
        if text and text not in parts:
            parts.append(text)
    return "/".join(parts)


def _header_phrases(header: str) -> str:
    parts = [part for part in header.split("/") if part]
    phrases = []
    forward = "".join(parts)
    if forward:
        phrases.append(forward)
    if len(parts) > 1:
        backward = "".join(reversed(parts))
        if backward not in phrases:
            phrases.append(backward)
    return " ".join(phrases)


def _docx_style_val(paragraph) -> str:
    pPr = paragraph.find(_WORD_NS + "pPr")
    if pPr is None:
        return ""
    pStyle = pPr.find(_WORD_NS + "pStyle")
    if pStyle is None:
        return ""
    return pStyle.attrib.get(_WORD_NS + "val", "") or ""


def _docx_outline_level(paragraph) -> int | None:
    pPr = paragraph.find(_WORD_NS + "pPr")
    if pPr is None:
        return None
    outline = pPr.find(_WORD_NS + "outlineLvl")
    if outline is None:
        return None
    raw = outline.attrib.get(_WORD_NS + "val")
    if raw is None:
        return None
    try:
        return int(raw)
    except (TypeError, ValueError):
        return None


def _docx_bold(paragraph) -> bool:
    for rPr in paragraph.iter(_WORD_NS + "rPr"):
        b = rPr.find(_WORD_NS + "b")
        if b is not None:
            val = b.attrib.get(_WORD_NS + "val", "1")
            if val in ("0", "false", "False"):
                return False
            return True
    return False


def _docx_font_size(paragraph) -> float | None:
    sizes = []
    for sz in paragraph.iter(_WORD_NS + "sz"):
        raw = sz.attrib.get(_WORD_NS + "val")
        if raw and str(raw).isdigit():
            sizes.append(int(raw) / 2.0)
    return max(sizes) if sizes else None


def _word_heading_level(style: str) -> int | None:
    if not style:
        return None
    match = re.match(r"(?i)heading\s*([1-6])", style)
    if match:
        return int(match.group(1))
    match = re.match(r"标题\s*([1-6])", style)
    if match:
        return int(match.group(1))
    if style.lower() == "title":
        return 1
    return None


def _is_toc_style(style: str) -> bool:
    return bool(re.match(r"(?i)toc\s*\d", style or ""))


def _docx_heading(paragraph, text: str) -> dict | None:
    """判断段落是否为标题，返回标题候选元数据；非标题返回 None。"""
    target = (text or "").strip()
    if not target or _looks_like_toc_entry(target):
        return None
    style = _docx_style_val(paragraph)
    if _is_toc_style(style):
        return None
    outline = _docx_outline_level(paragraph)
    bold = _docx_bold(paragraph)
    font_size = _docx_font_size(paragraph)
    numbering = _detect_numbering(target)
    level = _word_heading_level(style)
    if level is None and outline is not None:
        level = outline + 1
    is_heading = level is not None or numbering is not None
    # 无编号但样式显著的短标题（加粗）。
    if not is_heading and bold and len(target) <= 40:
        is_heading = True
    if not is_heading:
        return None
    return {
        "text": target,
        "fontSize": font_size,
        "bold": bold,
        "wordHeading": style or None,
        "outlineLevel": outline,
        "numbering": numbering,
        "x": None,
        "y": None,
    }


def _docx_paragraph_text(paragraph) -> str:
    parts = []
    for node in paragraph.iter():
        if node.tag == _WORD_NS + "t" and node.text:
            parts.append(node.text)
        elif node.tag == _WORD_NS + "tab":
            parts.append("\t")
        elif node.tag == _WORD_NS + "br":
            kind = node.attrib.get(_WORD_NS + "type", "")
            parts.append("\f" if kind == "page" else "\n")
    return "".join(parts)


def _ocr_image(data: bytes) -> str:
    suffix = ".png" if data.startswith(b"\x89PNG") else ".jpg"
    fd, temp_path = tempfile.mkstemp(suffix=suffix)
    os.close(fd)
    try:
        with open(temp_path, "wb") as handle:
            handle.write(data)
        return _predict_text(temp_path)
    finally:
        try:
            os.remove(temp_path)
        except OSError:
            pass


def _ocr_page(page) -> tuple[str, float]:
    writer = PdfWriter()
    writer.add_page(page)
    fd, temp_path = tempfile.mkstemp(suffix=".pdf")
    os.close(fd)
    try:
        writer.write(temp_path)
        return _predict_with_confidence(temp_path)
    finally:
        try:
            os.remove(temp_path)
        except OSError:
            pass


def _predict_text(path: str) -> str:
    return _predict_with_confidence(path)[0]


def _predict_with_confidence(path: str) -> tuple[str, float]:
    text, confidence = _recognize_with_confidence(path)
    recovered = ""
    if len(text.strip()) < MIN_NATIVE_TEXT_CHARS:
        recovered = _read_circular_arc(path)
        if _alnum_count(recovered) > _alnum_count(text):
            logger.info("circular arc fallback recovered %s alphanumeric characters", _alnum_count(recovered))
            return recovered, confidence
    return text, confidence


def _recognize_file(path: str) -> str:
    return _recognize_with_confidence(path)[0]


def _recognize_with_confidence(path: str) -> tuple[str, float]:
    if not _ocr_semaphore.acquire(timeout=10):
        raise ResourceLimitError("OCR_BUSY", "OCR 并发已满，请稍后重试", 429)
    try:
        lines = []
        scores = []
        for item in _get_ocr_engine().predict(path):
            lines.extend(_recognized_lines(item))
            scores.extend(_recognized_scores(item))
        confidence = (sum(scores) / len(scores)) if scores else 0.0
        return "\n".join(lines), confidence
    finally:
        _ocr_semaphore.release()


def _alnum_count(text: str) -> int:
    return sum(1 for char in text if char.isalnum())


def _read_circular_arc(path: str) -> str:
    try:
        gray = _raster_gray(path)
        strip = _unwrap_circular_arc(gray)
        if strip is None:
            return ""
        forward = _recognize_gray(strip)
        reverse = _recognize_gray(strip[:, ::-1].copy())
    except Exception as exc:
        logger.info("circular arc fallback skipped: %s", exc)
        return ""
    chosen = forward if _alnum_count(forward) >= _alnum_count(reverse) else reverse
    if _alnum_count(chosen) < 8:
        return ""
    return chosen


def _raster_gray(path: str):
    import numpy as np
    from PIL import Image

    if path.lower().endswith(".pdf"):
        import pypdfium2 as pdfium

        document = pdfium.PdfDocument(path)
        try:
            page = document[0]
            width, height = page.get_size()
            scale = min(3.0, 2400.0 / max(width, height, 1.0))
            image = page.render(scale=scale).to_pil().convert("L")
        finally:
            document.close()
        return np.asarray(image)
    return np.asarray(Image.open(path).convert("L"))


def _unwrap_circular_arc(gray):
    import numpy as np

    ys, xs = np.where(gray < 160)
    if len(xs) < 200:
        return None
    step = max(1, len(xs) // 4000)
    points_x = xs[::step].astype(np.float64)
    points_y = ys[::step].astype(np.float64)
    design = np.column_stack([points_x, points_y, np.ones(len(points_x))])
    target = -(points_x * points_x + points_y * points_y)
    solution, _, _, _ = np.linalg.lstsq(design, target, rcond=None)
    center_x = -solution[0] / 2
    center_y = -solution[1] / 2
    radius = float(np.sqrt(max(center_x * center_x + center_y * center_y - solution[2], 0)))
    diagonal = float(np.hypot(*gray.shape))
    if not np.isfinite(radius) or radius < 30 or radius > diagonal * 6:
        return None
    radii = np.hypot(points_x - center_x, points_y - center_y)
    inner, outer = np.percentile(radii, [2, 98])
    if outer - inner > 0.22 * float(np.median(radii)):
        return None
    angles = np.arctan2(points_y - center_y, points_x - center_x)
    angles.sort()
    gaps = np.diff(angles)
    gaps = np.append(gaps, angles[0] + 2 * np.pi - angles[-1])
    cut = int(np.argmax(gaps))
    span = float(2 * np.pi - gaps[cut])
    if span < 0.35 or span > 2.6:
        return None
    start = float(angles[(cut + 1) % len(angles)] - span * 0.04)
    span *= 1.08
    pad = (outer - inner) * 0.8 + 8
    inner -= pad
    outer += pad
    height = int(max(16, min(800, round(outer - inner))))
    width = int(max(16, min(4000, round(span * (inner + outer) / 2))))
    rows, cols = np.mgrid[0:height, 0:width]
    theta = start + (cols + 0.5) / width * span
    sample_radius = outer - (rows + 0.5) / height * (outer - inner)
    sample_x = center_x + sample_radius * np.cos(theta)
    sample_y = center_y + sample_radius * np.sin(theta)
    valid = (sample_x >= 0) & (sample_y >= 0) & (sample_x < gray.shape[1] - 1) & (sample_y < gray.shape[0] - 1)
    strip = np.full((height, width), 255, dtype=np.uint8)
    rounded_x = np.rint(sample_x[valid]).astype(int)
    rounded_y = np.rint(sample_y[valid]).astype(int)
    strip[valid] = gray[rounded_y, rounded_x]
    return strip


def _recognize_gray(gray) -> str:
    from PIL import Image

    fd, temp_path = tempfile.mkstemp(suffix=".png")
    os.close(fd)
    try:
        Image.fromarray(gray).save(temp_path)
        return _recognize_file(temp_path)
    finally:
        try:
            os.remove(temp_path)
        except OSError:
            pass


def _recognized_lines(item) -> list[str]:
    raw = item.json() if callable(getattr(item, "json", None)) else getattr(item, "json", item)
    if isinstance(raw, dict) and isinstance(raw.get("res"), dict):
        raw = raw["res"]
    if not isinstance(raw, dict):
        return []
    texts = raw.get("rec_texts")
    if texts is None:
        return []
    return [str(text) for text in texts if text]


def _recognized_scores(item) -> list[float]:
    raw = item.json() if callable(getattr(item, "json", None)) else getattr(item, "json", item)
    if isinstance(raw, dict) and isinstance(raw.get("res"), dict):
        raw = raw["res"]
    if not isinstance(raw, dict):
        return []
    scores = raw.get("rec_scores")
    if not scores:
        return []
    result = []
    for score in scores:
        try:
            result.append(float(score))
        except (TypeError, ValueError):
            continue
    return result
