"""Export the two draft contest documents to Word and PDF."""

import html
import os
import re
import subprocess
from pathlib import Path

import markdown

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "submission" / "generated"
SOURCES = [
    (ROOT / "submission" / "sources" / "01-初赛设计报告.md", "初赛设计报告"),
    (ROOT / "submission" / "sources" / "02-技术实现说明书.md", "技术实现说明书"),
]


def load_claims() -> dict[str, dict[str, str]]:
    claims = {}
    current = None
    for line in (ROOT / "submission" / "sources" / "claims.yaml").read_text(encoding="utf-8").splitlines():
        if line.startswith("  - id:"):
            current = {"id": line.split(":", 1)[1].strip()}
            claims[current["id"]] = current
        elif current is not None and line.startswith("    ") and ":" in line:
            key, value = line.strip().split(":", 1)
            current[key] = value.strip()
    return claims


def claims_brief(marker: str) -> str:
    ids = marker.removeprefix("[[CLAIMS-BRIEF:").removesuffix("]]").split(",")
    claims = load_claims()
    rows = ["<table><thead><tr><th>项</th><th>结果</th></tr></thead><tbody>"]
    for claim_id in ids:
        claim = claims.get(claim_id.strip())
        if claim is None:
            raise SystemExit(f"missing claim {claim_id}")
        if claim.get("publication") != "formal-with-limits":
            raise SystemExit(f"{claim_id} is not formal-with-limits")
        rows.append(
            "<tr><td>{}</td><td>{}</td></tr>".format(
                html.escape(claim.get("name", claim_id.strip())),
                html.escape(claim.get("result", "")),
            )
        )
    rows.append("</tbody></table>")
    return "".join(rows)


def claims_table(marker: str) -> str:
    ids = marker.removeprefix("[[CLAIMS-TABLE:").removesuffix("]]").split(",")
    claims = load_claims()
    rows = [
        "<table><thead><tr><th>声明</th><th>结果</th><th>限制</th></tr></thead><tbody>"
    ]
    for claim_id in ids:
        claim = claims.get(claim_id.strip())
        if claim is None:
            raise SystemExit(f"missing claim {claim_id}")
        if claim.get("publication") != "formal-with-limits":
            raise SystemExit(f"{claim_id} is not formal-with-limits")
        rows.append(
            "<tr><td><code>{}</code></td><td>{}</td><td>{}</td></tr>".format(
                html.escape(claim_id.strip()),
                html.escape(claim.get("result", "")),
                html.escape(claim.get("limits", "")),
            )
        )
    rows.append("</tbody></table>")
    return "".join(rows)


def to_html(md_path: Path, title: str) -> Path:
    body = markdown.markdown(
        md_path.read_text(encoding="utf-8"),
        extensions=["tables", "fenced_code", "sane_lists"],
    )
    body = re.sub(
        r"<p>\[\[CLAIMS-BRIEF:[^\]]+\]\]</p>",
        lambda match: claims_brief(match.group(0).removeprefix("<p>").removesuffix("</p>")),
        body,
    )
    body = re.sub(
        r"<p>\[\[CLAIMS-TABLE:[^\]]+\]\]</p>",
        lambda match: claims_table(match.group(0).removeprefix("<p>").removesuffix("</p>")),
        body,
    )
    if "[[CLAIMS-TABLE:" in body or "[[CLAIMS-BRIEF:" in body:
        raise SystemExit("claim marker was not replaced; keep it in its own paragraph")

    page = f"""<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>{html.escape(title)}</title>
<style>
body {{ font-family: "Microsoft YaHei", SimSun, sans-serif; font-size: 12pt; line-height: 1.5; }}
table {{ border-collapse: collapse; width: 100%; }}
td, th {{ border: 1px solid #333; padding: 2px 4px; vertical-align: top; }}
code, pre {{ font-family: Consolas, monospace; font-size: 10pt; }}
</style></head><body>
{body}
</body></html>
"""
    dest = OUT / f"{title}.{os.getpid()}.html"
    dest.write_text(page, encoding="utf-8")
    return dest


def figure_map(html_path: Path) -> dict[str, Path]:
    text = html_path.read_text(encoding="utf-8")
    names = re.findall(r"\[\[FIGURE:([^\]]+)\]\]", text)
    roots = [
        ROOT / "submission" / "assets" / "architecture",
        ROOT / "submission" / "assets" / "screenshots",
    ]
    found = {}
    for name in names:
        matches = [root / name for root in roots if (root / name).is_file()]
        if len(matches) != 1:
            raise SystemExit(f"figure not found once: {name}")
        found[f"[[FIGURE:{name}]]"] = matches[0]
    return found


def word_save(html_path: Path, stem: str) -> str:
    docx = OUT / f"{stem}.docx"
    pdf = OUT / f"{stem}.pdf"
    figures = figure_map(html_path)
    figure_lines = ["$figures = @{"]
    for marker, image in figures.items():
        figure_lines.append(f"  '{marker}' = '{image}'")
    figure_lines.append("}")
    script_path = OUT / "_export_one.ps1"
    script_path.write_text(
        "\n".join(
            [
                "$word = New-Object -ComObject Word.Application",
                "$word.Visible = $false",
                "$word.DisplayAlerts = 0",
                f"$doc = $word.Documents.Open('{html_path}')",
                *figure_lines,
                "foreach ($marker in @($figures.Keys)) {",
                "  while ($true) {",
                "    $range = $doc.Content",
                "    $find = $range.Find",
                "    $find.ClearFormatting()",
                "    $find.MatchWildcards = $false",
                "    $find.Text = $marker",
                "    if (-not $find.Execute()) { break }",
                "    $range.Text = ''",
                "    $shape = $doc.InlineShapes.AddPicture($figures[$marker], $false, $true, $range)",
                "    $shape.LockAspectRatio = $true",
                "    $shape.Width = 400",
                "  }",
                "}",
                "while ($true) {",
                "  $range = $doc.Content",
                "  $find = $range.Find",
                "  $find.ClearFormatting()",
                "  $find.Text = '[[PAGEBREAK]]'",
                "  $find.MatchWildcards = $false",
                "  if (-not $find.Execute()) { break }",
                "  $range.Text = ''",
                "  $range.InsertBreak(7)",
                "}",
                "if ($doc.Content.Text.Contains('[[FIGURE:')) { throw 'figure marker left in document' }",
                "if ($doc.Content.Text.Contains('[[PAGEBREAK]]')) { throw 'page break marker left in document' }",
                f"$doc.SaveAs([ref]'{docx}', [ref]16)",
                f"$doc.ExportAsFixedFormat('{pdf}', 17)",
                "$pages = $doc.ComputeStatistics(2)",
                "$doc.Close($false)",
                "$word.Quit()",
                "Write-Output $pages",
            ]
        ),
        encoding="utf-8-sig",
    )
    completed = subprocess.run(
        ["powershell", "-NoProfile", "-File", str(script_path)],
        check=False,
        capture_output=True,
        text=True,
        encoding="utf-8",
        errors="replace",
    )
    script_path.unlink(missing_ok=True)
    if completed.returncode != 0:
        raise SystemExit(completed.stderr or completed.stdout)
    return completed.stdout.strip().splitlines()[-1]


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for source, stem in SOURCES:
        html_path = to_html(source, stem)
        pages = word_save(html_path, stem)
        html_path.unlink(missing_ok=True)
        print(stem, "pages", pages)


if __name__ == "__main__":
    main()
