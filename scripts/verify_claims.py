"""Verify that every formal claim in claims.yaml is reproducible from this repo.

A claim marked formal-with-limits may be quoted in submission documents, so it
must point at a tracked result file inside the repository, record a full
40-character commit SHA, and carry a limits statement. Every [[CLAIMS-...]]
marker in the sibling Markdown sources must name a formal claim. README
must keep the preliminary baseline, the current HEAD, and an unfrozen
finals package distinct. Pass --zip to reject a package that contains
.env, an API key, or a private absolute path. Exit code 1 lists every
violation; nothing is fixed automatically.
"""

from __future__ import annotations

import argparse
import hashlib
import importlib.util
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path, PurePosixPath

ROOT = Path(__file__).resolve().parents[1]
CLAIMS = ROOT / "submission" / "sources" / "claims.yaml"
PUBLICATIONS = ("formal-with-limits", "internal", "forbidden")
SHA40 = re.compile(r"^[0-9a-f]{40}$")
DRIVE = re.compile(r"^[A-Za-z]:")
MARKER = re.compile(r"\[\[CLAIMS-[A-Z]+:([^\]]+)\]\]")
PRIVATE_PATH = re.compile(
    r"(?i)(?:[A-Za-z]:[\\/][^\s\"'<>|]+|/(?:Users|home|workspace)/[^\s\"'<>|]*)"
)
ZIP_TEXT_SUFFIXES = {
    ".md", ".json", ".yml", ".yaml", ".txt", ".py", ".java", ".properties",
    ".xml", ".ps1", ".example", ".env", ".csv", ".sql", ".vue", ".js", ".ts",
}


def load_claims(path: Path) -> list[dict[str, str]]:
    claims: list[dict[str, str]] = []
    current: dict[str, str] | None = None
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("  - id:"):
            current = {"id": line.split(":", 1)[1].strip()}
            claims.append(current)
        elif current is not None and line.startswith("    ") and ":" in line:
            key, value = line.strip().split(":", 1)
            current[key] = value.strip()
    return claims


def tracked_files(root: Path) -> set[str]:
    output = subprocess.check_output(
        ["git", "ls-files", "-z"],
        cwd=root,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    return {item for item in output.split("\0") if item}


def evidence_errors(evidence: str, root: Path, tracked: set[str]) -> list[str]:
    if not evidence:
        return ["evidence 为空"]
    normalized = evidence.replace("\\", "/")
    if DRIVE.match(normalized) or normalized.startswith("/") or ".." in PurePosixPath(normalized).parts:
        return [f"evidence 不在仓库内: {evidence}"]
    if not (root / normalized).is_file():
        return [f"evidence 文件不存在: {evidence}"]
    if normalized not in tracked:
        return [f"evidence 未被 Git 跟踪: {evidence}"]
    return []


def claim_errors(claim: dict[str, str], root: Path, tracked: set[str]) -> list[str]:
    publication = claim.get("publication", "")
    if publication not in PUBLICATIONS:
        return [f"publication 必须是 {'/'.join(PUBLICATIONS)}，实际为「{publication}」"]
    if publication != "formal-with-limits":
        return []
    errors: list[str] = []
    if not claim.get("limits"):
        errors.append("formal 声明缺少 limits")
    commit = claim.get("commit", "")
    if not SHA40.fullmatch(commit):
        errors.append(f"commit 必须是 40 位小写 SHA，实际为「{commit}」")
    errors.extend(evidence_errors(claim.get("evidence", ""), root, tracked))
    errors.extend(repeat_score_errors(claim, root))
    errors.extend(dataset_binding_errors(claim, root, tracked))
    errors.extend(embedded_dataset_errors(claim, root))
    errors.extend(score_count_errors(claim, root))
    return errors


def _whole_number(value: Any) -> str | None:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        return None
    if isinstance(value, float) and not value.is_integer():
        return None
    return str(int(value))


def repeat_score_errors(claim: dict[str, str], root: Path) -> list[str]:
    """Reject a formal claim that quotes only the best repeat.

    Applies when the evidence JSON records correct.min and correct.max.
    The result text must include the minimum. When the minimum is lower
    than the maximum, it must not say every run reached the maximum.
    """
    evidence = claim.get("evidence", "").replace("\\", "/")
    path = root / evidence
    if not path.is_file() or path.suffix.lower() != ".json":
        return []
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError:
        return ["evidence 不是合法 JSON"]
    if not isinstance(data, dict) or not isinstance(data.get("correct"), dict):
        return []
    low = _whole_number(data["correct"].get("min"))
    high = _whole_number(data["correct"].get("max"))
    if low is None or high is None:
        return []
    result = claim.get("result", "")
    errors: list[str] = []
    if f"{low}/" not in result:
        errors.append(f"result 必须写出最低分 {low}，实际为「{result}」")
    if int(low) < int(high) and (f"均为 {high}" in result or f"均为{high}" in result):
        errors.append(f"result 用最高分 {high} 覆盖了最低分 {low}")
    return errors


def _read_json(path: Path) -> tuple[Any, str | None]:
    try:
        return json.loads(path.read_text(encoding="utf-8")), None
    except json.JSONDecodeError:
        return None, "不是合法 JSON"


def _evidence_object(claim: dict[str, str], root: Path) -> dict[str, Any] | None:
    evidence = claim.get("evidence", "").replace("\\", "/")
    path = root / evidence
    if not path.is_file() or path.suffix.lower() != ".json":
        return None
    data, error = _read_json(path)
    if error is not None or not isinstance(data, dict):
        return None
    return data


def _require_fraction(result: str, numerator: int, denominator: int, label: str) -> str | None:
    fraction = f"{numerator}/{denominator}"
    if fraction not in result:
        return f"result 必须包含{label} {fraction}，实际为「{result}」"
    return None


def dataset_binding_errors(claim: dict[str, str], root: Path, tracked: set[str]) -> list[str]:
    """Bind a formal claim to the question file named by its result JSON."""
    data = _evidence_object(claim, root)
    if data is None:
        return []
    source = data.get("sourceQuestions")
    if not isinstance(source, str) or not source.strip():
        return []
    normalized = source.replace("\\", "/")
    if DRIVE.match(normalized) or normalized.startswith("/") or ".." in PurePosixPath(normalized).parts:
        return [f"sourceQuestions 不在仓库内: {source}"]
    question_path = root / normalized
    if not question_path.is_file():
        return [f"sourceQuestions 文件不存在: {source}"]
    if normalized not in tracked:
        return [f"sourceQuestions 未被 Git 跟踪: {source}"]
    digest = hashlib.sha256(question_path.read_bytes()).hexdigest()
    given = claim.get("datasetSha256", "")
    errors = []
    if given != digest:
        errors.append(f"datasetSha256 必须等于 {normalized} 的 SHA-256 {digest}，实际为「{given}」")
    questions, error = _read_json(question_path)
    if error is not None:
        errors.append(f"sourceQuestions {error}")
        return errors
    recorded = _whole_number(data.get("total"))
    runs = data.get("runs")
    if recorded is None and isinstance(runs, list) and runs and isinstance(runs[0], dict):
        recorded = _whole_number(runs[0].get("total"))
    if isinstance(questions, list) and recorded is not None and len(questions) != int(recorded):
        errors.append(f"题集有 {len(questions)} 题，结果 JSON 记为 {recorded} 题")
    return errors


def embedded_dataset_errors(claim: dict[str, str], root: Path) -> list[str]:
    """Hash the evidence file when it is also the dataset.

    A separate question file named by sourceQuestions keeps its own hash.
    Otherwise datasetSha256 must be the SHA-256 of the evidence bytes.
    """
    data = _evidence_object(claim, root)
    if data is None:
        return []
    source = data.get("sourceQuestions")
    if isinstance(source, str) and source.strip():
        return []
    evidence = claim.get("evidence", "").replace("\\", "/")
    path = root / evidence
    digest = hashlib.sha256(path.read_bytes()).hexdigest()
    given = claim.get("datasetSha256", "")
    if given != digest:
        return [f"datasetSha256 必须等于证据文件 {evidence} 的 SHA-256 {digest}，实际为「{given}」"]
    return []


def score_count_errors(claim: dict[str, str], root: Path) -> list[str]:
    """Require the result text to quote the success counts stored in JSON."""
    data = _evidence_object(claim, root)
    if data is None:
        return []
    result = claim.get("result", "")
    total = _whole_number(data.get("total"))
    errors: list[str] = []

    def add(numerator: int | None, denominator: int | None, label: str) -> None:
        if numerator is None or denominator is None:
            return
        message = _require_fraction(result, numerator, denominator, label)
        if message is not None:
            errors.append(message)

    passed = _whole_number(data.get("passed"))
    correct = data.get("correct")
    correct_count = _whole_number(correct)
    if passed is not None and total is not None:
        add(int(passed), int(total), "通过数")
    elif correct_count is not None and total is not None:
        add(int(correct_count), int(total), "正确数")
    if total is not None:
        add(_as_int(data.get("rowCorrect")), int(total), "SQL 行正确数")
        add(_as_int(data.get("answerCorrect")), int(total), "回答正确数")
        add(_as_int(data.get("linked")), int(total), "链接数")
        add(_as_int(data.get("executed")), int(total), "执行数")

    runs = data.get("runs")
    run_total = None
    if isinstance(runs, list) and runs and isinstance(runs[0], dict):
        run_total = _as_int(runs[0].get("total"))
    if isinstance(correct, dict) and run_total is not None:
        add(_as_int(correct.get("min")), run_total, "最低正确数")
    executed = data.get("executed")
    if isinstance(executed, dict) and run_total is not None:
        add(_as_int(executed.get("min")), run_total, "最低执行正确数")

    if all(_as_int(data.get(name)) is not None for name in (
        "truePositive", "incomplete", "falsePositive", "complete", "answeredCorrect", "answered"
    )):
        add(_as_int(data["truePositive"]), _as_int(data["incomplete"]), "缺槽位澄清")
        add(_as_int(data["falsePositive"]), _as_int(data["complete"]), "误澄清")
        add(_as_int(data["answeredCorrect"]), _as_int(data["answered"]), "补全后正确")

    linked = data.get("linked")
    full = data.get("full")
    if isinstance(linked, dict) and isinstance(full, dict):
        add(_as_int(linked.get("correct")), _as_int(linked.get("questions")), "链接子集")
        add(_as_int(full.get("correct")), _as_int(full.get("questions")), "全量 Schema")
    return errors


def _as_int(value: Any) -> int | None:
    text = _whole_number(value)
    return None if text is None else int(text)


def marker_errors(sources: Path, claims: list[dict[str, str]]) -> dict[str, list[str]]:
    publication = {claim["id"]: claim.get("publication", "") for claim in claims}
    problems: dict[str, list[str]] = {}
    for document in sorted(sources.glob("*.md")):
        for match in MARKER.finditer(document.read_text(encoding="utf-8")):
            for claim_id in (item.strip() for item in match.group(1).split(",")):
                if claim_id not in publication:
                    error = f"{document.name} 引用了不存在的声明"
                elif publication[claim_id] != "formal-with-limits":
                    error = f"{document.name} 引用了 {publication[claim_id]} 声明"
                else:
                    continue
                problems.setdefault(claim_id, []).append(error)
    return problems


def _secret_patterns() -> list[tuple[re.Pattern[str], str]]:
    path = ROOT / "scripts" / "scan-secrets.py"
    spec = importlib.util.spec_from_file_location("scan_secrets", path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"无法加载密钥规则: {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.PATTERNS


def zip_errors(path: Path) -> list[str]:
    """Reject a submission archive that leaks secrets or private paths."""
    if not path.is_file():
        return [f"ZIP 不存在: {path}"]
    try:
        archive = zipfile.ZipFile(path)
    except zipfile.BadZipFile:
        return [f"不是合法 ZIP: {path}"]
    errors: list[str] = []
    patterns = _secret_patterns()
    for info in archive.infolist():
        if info.is_dir():
            continue
        name = info.filename.replace("\\", "/")
        if ".env" in PurePosixPath(name).parts:
            errors.append(f"ZIP 含有 .env: {name}")
        suffix = PurePosixPath(name).suffix.lower()
        if suffix not in ZIP_TEXT_SUFFIXES and not name.endswith(".env"):
            continue
        text = archive.read(info).decode("utf-8", errors="replace")
        for pattern, label in patterns:
            if pattern.search(text):
                errors.append(f"ZIP 含有{label}: {name}")
                break
        for private in PRIVATE_PATH.finditer(text):
            errors.append(f"ZIP 含有私人绝对路径 {private.group(0)}: {name}")
    return errors


def version_contrast_errors(text: str, root: Path) -> list[str]:
    """Keep the preliminary baseline, current HEAD, and finals package apart."""
    section = text.split("## 版本对照", 1)
    if len(section) == 1:
        return ["README 缺少版本对照"]
    body = section[1].split("\n## ", 1)[0]
    errors: list[str] = []
    for label in ("初赛材料版", "当前代码版", "决赛提交版"):
        if label not in body:
            errors.append(f"版本对照缺少{label}")
    if "未冻结" not in body:
        errors.append("决赛提交版必须写明未冻结")
    if "git rev-parse HEAD" not in body:
        errors.append("当前代码版必须指向 git rev-parse HEAD")
    shas = re.findall(r"\b[0-9a-f]{40}\b", body)
    if shas != ["dca75a14d121b6cff674383aa9165eb7ba27fd22"]:
        errors.append("初赛材料版只能记录账本基线 dca75a14d121b6cff674383aa9165eb7ba27fd22")
        return errors
    try:
        subprocess.check_output(
            ["git", "merge-base", "--is-ancestor", shas[0], "HEAD"],
            cwd=root,
            stderr=subprocess.DEVNULL,
        )
    except subprocess.CalledProcessError:
        errors.append("初赛材料版不是当前 HEAD 的祖先")
    except OSError as exc:
        errors.append(f"无法核对初赛材料版: {exc}")
    return errors


def verify(claims: list[dict[str, str]], root: Path, tracked: set[str]) -> dict[str, list[str]]:
    problems: dict[str, list[str]] = {}
    seen: set[str] = set()
    for claim in claims:
        claim_id = claim["id"]
        errors = claim_errors(claim, root, tracked)
        if claim_id in seen:
            errors.insert(0, "id 重复")
        seen.add(claim_id)
        if errors:
            problems.setdefault(claim_id, []).extend(errors)
    return problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--claims", type=Path, default=CLAIMS)
    parser.add_argument("--zip", type=Path, help="同时检查这个提交 ZIP")
    parser.add_argument("--json", action="store_true", help="以 JSON 输出汇总与违规明细")
    args = parser.parse_args()
    sys.stdout.reconfigure(encoding="utf-8")

    if not args.claims.is_file():
        print(f"找不到声明账本: {args.claims}", file=sys.stderr)
        return 2
    claims = load_claims(args.claims)
    problems = verify(claims, ROOT, tracked_files(ROOT))
    for claim_id, errors in marker_errors(args.claims.parent, claims).items():
        problems.setdefault(claim_id, []).extend(errors)
    if args.zip is not None:
        found = zip_errors(args.zip)
        if found:
            problems.setdefault("ZIP", []).extend(found)
    readme = ROOT / "README.md"
    contrast = version_contrast_errors(
        readme.read_text(encoding="utf-8") if readme.is_file() else "",
        ROOT,
    )
    if contrast:
        problems.setdefault("VERSION", []).extend(contrast)
    formal = sum(1 for claim in claims if claim.get("publication") == "formal-with-limits")
    summary = {
        "claims": len(claims),
        "formal": formal,
        "failedClaims": len(problems),
        "violations": sum(len(errors) for errors in problems.values()),
        "problems": problems,
    }
    if args.json:
        print(json.dumps(summary, ensure_ascii=False, indent=2))
    else:
        for claim_id, errors in problems.items():
            print(claim_id)
            for error in errors:
                print(f"  - {error}")
        print(
            f"claims={summary['claims']} formal={formal} "
            f"failedClaims={summary['failedClaims']} violations={summary['violations']}"
        )
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
