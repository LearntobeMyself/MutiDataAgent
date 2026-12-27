"""Same rule as the Spring filter: an empty token stays anonymous.

When API_TOKEN is set, only /health and CORS preflight are anonymous.
Percent-encoded paths are decoded before that decision. A bad encoding is denied.
"""

from urllib.parse import unquote


def allows_anonymous(method: str, path: str, raw_path: str, token: str) -> bool:
    if not token or (method or "").upper() == "OPTIONS":
        return True
    paths = []
    for value in (path, raw_path):
        if value is None or value == "":
            continue
        once = _decode(value)
        if once is None:
            return False
        normalized = _normalize(once)
        if normalized is None:
            return False
        paths.append(normalized)
        if "%" in once:
            twice = _decode(once)
            if twice is None:
                return False
            twice_path = _normalize(twice)
            if twice_path is None:
                return False
            paths.append(twice_path)
    if not paths:
        return False
    return all(item == "/health" for item in paths)


def _decode(value: str) -> str | None:
    text = value.split("?", 1)[0].replace("+", "%2B")
    try:
        return unquote(text, errors="strict")
    except UnicodeDecodeError:
        return None


def _normalize(decoded: str) -> str | None:
    path = decoded.replace("\\", "/")
    if not path.startswith("/"):
        path = "/" + path
    segments = []
    for raw in path.split("/"):
        segment = raw.split(";", 1)[0]
        if segment == "" or segment == ".":
            continue
        if segment == "..":
            if not segments:
                return None
            segments.pop()
            continue
        if "\x00" in segment:
            return None
        segments.append(segment)
    if not segments:
        return "/"
    return "/" + "/".join(segments)
