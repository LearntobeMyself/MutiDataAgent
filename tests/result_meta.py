"""Fields every scorecard result must carry: split, model, date, git commit."""

import os
import subprocess
from datetime import date
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]


def stamp(report, spec=None, split=None, model=None):
    if split is None and isinstance(spec, dict):
        split = spec.get("split")
    report["split"] = split or "unspecified"
    report["model"] = model or os.environ.get("LLM_MODEL") or model_from_dotenv() or "unknown"
    report["date"] = date.today().isoformat()
    report["gitCommit"] = git_commit()
    return report


def model_from_dotenv():
    env = REPO / ".env"
    if not env.exists():
        return None
    for line in env.read_text(encoding="utf-8").splitlines():
        if line.startswith("LLM_MODEL="):
            value = line.split("=", 1)[1].strip().strip('"').strip("'")
            return value or None
    return None


def git_commit():
    try:
        return subprocess.check_output(
            ["git", "rev-parse", "HEAD"],
            cwd=REPO,
            text=True,
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"
