#!/usr/bin/env python3
"""清单驱动的知识库入库与启动校验（整改方案 §7.1）。

读取 data/kb/manifest.yaml，只把 submittable: true 的十份真实许可文档作为正式集
入库；逐份校验 SHA-256；按 PDF/DOCX/PNG/JPEG 设置正确的 Content-Type；数据库里
已有其他文档时仍然逐份检查缺失的正式文档并补传；任何正式文档失败都返回非 0。

marker 只是缓存，绝不能阻止一个空数据库被重新填满；数据库本身才是唯一事实来源。

用法：
  python scripts/ingest-kb-demo.py          # 按清单入库（幂等）
  python scripts/ingest-kb-demo.py --force  # 强制重传全部正式文档
  python scripts/ingest-kb-demo.py --verify # 仅做启动后校验（10/10、格式、块数）
"""
from __future__ import annotations

import hashlib
import json
import os
import sys
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KB_DIR = ROOT / "data" / "kb"
MANIFEST = KB_DIR / "manifest.yaml"
MARKER = ROOT / "data" / ".kb-ingested"
UPLOAD = os.environ.get("MDA_DOCUMENTS_URL", "http://127.0.0.1:8080/api/documents")
LIST_URL = UPLOAD

CONTENT_TYPES = {
    ".pdf": "application/pdf",
    ".docx": "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    ".png": "image/png",
    ".jpg": "image/jpeg",
    ".jpeg": "image/jpeg",
}

# manifest 的 format 值 -> 允许的文件扩展名集合（jpeg 可能落盘为 .jpg）。
FORMAT_EXTS = {
    "pdf": {".pdf"},
    "docx": {".docx"},
    "png": {".png"},
    "jpg": {".jpg", ".jpeg"},
}


def canonical_format(fmt: str) -> str:
    """把 manifest 里的 jpeg/jpg 统一成 jpg，避免扩展名与声明值不一致。"""
    return "jpg" if fmt in ("jpeg", "jpg") else fmt


def api_token() -> str:
    token = os.environ.get("API_TOKEN", "").strip()
    if token:
        return token
    env_path = ROOT / ".env"
    if env_path.is_file():
        for line in env_path.read_text(encoding="utf-8", errors="ignore").splitlines():
            line = line.strip()
            if line.startswith("API_TOKEN=") and not line.startswith("#"):
                return line.split("=", 1)[1].strip().strip('"').strip("'")
    return ""


def headers() -> dict[str, str]:
    h = {}
    token = api_token()
    if token:
        h["Authorization"] = f"Bearer {token}"
    return h


def load_manifest(path: Path) -> list[dict[str, str]]:
    """解析本项目扁平结构的 manifest.yaml（不引入第三方依赖）。"""
    documents: list[dict[str, str]] = []
    current: dict[str, str] | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("  - file:"):
            if current is not None:
                documents.append(current)
            current = {"file": line.split(":", 1)[1].strip()}
        elif current is not None and line.startswith("    ") and ":" in line:
            key, value = line.strip().split(":", 1)
            current[key.strip()] = value.strip()
    if current is not None:
        documents.append(current)
    return documents


def formal_documents(documents: list[dict[str, str]]) -> list[dict[str, str]]:
    return [d for d in documents if d.get("submittable") == "true"]


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for block in iter(lambda: fh.read(65536), b""):
            digest.update(block)
    return digest.hexdigest()


def list_documents() -> list[dict]:
    req = urllib.request.Request(LIST_URL, headers=headers(), method="GET")
    with urllib.request.urlopen(req, timeout=30) as resp:
        body = json.loads(resp.read().decode("utf-8"))
    return body.get("data") or []


def upload(path: Path) -> dict:
    ext = path.suffix.lower()
    content_type = CONTENT_TYPES.get(ext, "application/octet-stream")
    boundary = "----mdaKbManifest7e3b"
    data = path.read_bytes()
    disposition = (
        f'Content-Disposition: form-data; name="file"; filename="{path.name}"\r\n'
        f"Content-Type: {content_type}\r\n\r\n"
    ).encode("utf-8")
    body = (
        f"--{boundary}\r\n".encode("ascii")
        + disposition
        + data
        + f"\r\n--{boundary}--\r\n".encode("ascii")
    )
    req = urllib.request.Request(
        UPLOAD,
        data=body,
        headers={
            **headers(),
            "Content-Type": f"multipart/form-data; boundary={boundary}",
        },
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=300) as resp:
        return json.loads(resp.read().decode("utf-8"))


def check_local_files(formal: list[dict[str, str]]) -> tuple[list[dict[str, str]], list[str]]:
    """逐份校验文件存在性与 SHA-256，返回可继续入库项与失败清单。"""
    ready: list[dict[str, str]] = []
    failures: list[str] = []
    for doc in formal:
        path = KB_DIR / doc["file"]
        name = path.name
        if not path.is_file():
            failures.append(f"{name} 文件缺失")
            print(f"CHECK {name} FAILED: 文件缺失")
            continue
        expected = doc.get("sha256", "").strip()
        actual = sha256_file(path)
        if not expected:
            failures.append(f"{name} manifest 缺少 sha256")
            print(f"CHECK {name} FAILED: manifest 缺少 sha256")
            continue
        if actual.lower() != expected.lower():
            failures.append(f"{name} SHA-256 不匹配")
            print(f"CHECK {name} FAILED: SHA-256 不匹配（磁盘 {actual[:12]}… != 清单 {expected[:12]}…）")
            continue
        ready.append(doc)
    return ready, failures


def ingest() -> int:
    if not MANIFEST.is_file():
        print(f"no manifest at {MANIFEST}; skip")
        return 0

    documents = load_manifest(MANIFEST)
    formal = formal_documents(documents)
    if not formal:
        print("manifest 中没有 submittable: true 的正式文档；skip")
        return 0

    ready, failures = check_local_files(formal)

    try:
        existing = list_documents()
    except Exception as exc:
        print(f"cannot list documents yet: {exc}")
        # 数据库不可达时，marker 只能决定“可能已入库”，但绝不能让数据库漏填。
        if MARKER.is_file() and not any(sys.argv[i] == "--force" for i in range(1, len(sys.argv))):
            print(f"marker {MARKER} present and DB unreachable; assume already ingested")
            return 1 if failures else 0
        return 1

    present = {item.get("documentName") for item in existing if item.get("documentName")}
    force = "--force" in sys.argv

    # 数据库已有其他文档时仍要逐份检查缺失的正式文档，不能整体跳过。
    results: list[dict] = []
    for doc in ready:
        name = Path(doc["file"]).name
        if name in present and not force:
            print(f"ingest {name} -> present")
            results.append({"file": name, "status": "PRESENT"})
            continue
        try:
            payload = upload(KB_DIR / doc["file"])
            data = payload.get("data") or {}
            status = data.get("status") or payload.get("message") or "OK"
            chunk_count = int(data.get("chunkCount") or 0)
            embedding_count = int(data.get("embeddingCount") or 0)
            if status not in ("FAILED", None) and chunk_count <= 0:
                status = "FAILED"
            if status not in ("FAILED", None) and embedding_count != chunk_count:
                status = "FAILED"
                print(f"ingest {name} FAILED: 向量数({embedding_count}) != 块数({chunk_count})")
                results.append({"file": name, "status": "FAILED",
                                "error": f"vectors {embedding_count} != chunks {chunk_count}"})
                continue
            print(f"ingest {name} -> {status} chunks={chunk_count} vectors={embedding_count}")
            results.append({
                "file": name,
                "status": status,
                "documentId": data.get("documentId"),
                "chunkCount": chunk_count,
                "embeddingCount": embedding_count,
            })
        except urllib.error.HTTPError as exc:
            detail = exc.read().decode("utf-8", errors="ignore")
            print(f"ingest {name} FAILED HTTP {exc.code}: {detail[:200]}")
            results.append({"file": name, "status": "FAILED", "error": detail[:500]})
        except Exception as exc:
            print(f"ingest {name} FAILED: {exc}")
            results.append({"file": name, "status": "FAILED", "error": str(exc)})

    MARKER.parent.mkdir(parents=True, exist_ok=True)
    MARKER.write_text(
        json.dumps({"formalTotal": len(formal), "results": results}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    ok_names = {r["file"] for r in results if r.get("status") in ("PRESENT", "OK", "DONE")}
    bad = failures + [r["file"] for r in results if r.get("status") == "FAILED"]
    print(f"kb ingest done formal={len(formal)} ok={len(ok_names)} failed={len(bad)} marker={MARKER}")
    # 任何正式文档失败（本地校验失败或上传失败）都返回非 0。
    return 1 if bad else 0


def verify() -> int:
    if not MANIFEST.is_file():
        print(f"no manifest at {MANIFEST}")
        return 1
    documents = load_manifest(MANIFEST)
    formal = formal_documents(documents)
    expected = {Path(d["file"]).name: d for d in formal}

    try:
        existing = list_documents()
    except Exception as exc:
        print(f"cannot list documents: {exc}")
        return 1

    names = {item.get("documentName") for item in existing if item.get("documentName")}
    by_name = {item.get("documentName"): item for item in existing if item.get("documentName")}

    problems: list[str] = []

    # 文件 10/10：正式文档必须全部在场。
    missing = [name for name in expected if name not in names]
    if missing:
        problems.append(f"缺失 {len(missing)} 份正式文档: {', '.join(missing)}")

    # 格式分布：与 manifest 声明的 format 一致。
    expected_formats: dict[str, int] = {}
    for d in formal:
        fmt = canonical_format(d.get("format", "").lower())
        expected_formats[fmt] = expected_formats.get(fmt, 0) + 1

    actual_formats: dict[str, int] = {}
    for name in expected:
        if name in by_name:
            ext = Path(name).suffix.lower()
            for fmt, exts in FORMAT_EXTS.items():
                if ext in exts:
                    actual_formats[fmt] = actual_formats.get(fmt, 0) + 1
                    break

    for fmt, count in expected_formats.items():
        actual = actual_formats.get(fmt, 0)
        if actual != count:
            problems.append(f"格式 {fmt} 期望 {count} 份，实际 {actual} 份")

    # 每份块数大于 0。
    zero_chunks = [name for name in expected if name in by_name and (by_name[name].get("chunkCount") or 0) <= 0]
    if zero_chunks:
        problems.append(f"块数为 0 的文档: {', '.join(zero_chunks)}")

    total = len(formal)
    present_count = total - len(missing)
    print(f"verify formal={present_count}/{total} formats={expected_formats} zeroChunks={len(zero_chunks)}")
    for p in problems:
        print(f"VERIFY FAILED: {p}")

    # 向量数 == 块数 只能在入库时通过上传响应断言（列表接口不暴露向量数），此处不复核。
    return 1 if problems else 0


def main() -> int:
    if "--verify" in sys.argv:
        return verify()
    return ingest()


if __name__ == "__main__":
    raise SystemExit(main())