"""Normalize equivalent duration phrases before RAG answer matching."""

import re

_SPACE = re.compile(r"\s+")
_ENGLISH_SECONDS = re.compile(r"(?<!\d)(\d+)\s*seconds?\b", re.IGNORECASE)
_ARABIC_SECONDS = re.compile(r"(?<!\d)(\d+)\s*秒")
_CHINESE_DIGIT = {
    "零": "0",
    "一": "1",
    "二": "2",
    "两": "2",
    "三": "3",
    "四": "4",
    "五": "5",
    "六": "6",
    "七": "7",
    "八": "8",
    "九": "9",
    "十": "10",
}
_CHINESE_SECONDS = re.compile(r"(零|一|二|两|三|四|五|六|七|八|九|十)秒")


def normalize_answer(text):
    collapsed = _SPACE.sub(" ", (text or "").replace("*", " ")).strip().lower()
    collapsed = _ENGLISH_SECONDS.sub(lambda match: f" dur{int(match.group(1))}s ", collapsed)
    collapsed = _ARABIC_SECONDS.sub(lambda match: f" dur{int(match.group(1))}s ", collapsed)
    collapsed = _CHINESE_SECONDS.sub(
        lambda match: f" dur{_CHINESE_DIGIT[match.group(1)]}s ",
        collapsed,
    )
    return _SPACE.sub(" ", collapsed).strip()
