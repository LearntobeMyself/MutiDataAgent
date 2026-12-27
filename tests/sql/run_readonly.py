"""Check the Chinook login can read, cannot delete, and a rejected ask leaves the row count unchanged."""

import json
import subprocess
import urllib.request
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from result_meta import stamp

OUT = Path(__file__).resolve().parent / "readonly-results.json"
ASK = "http://localhost:8080/api/ask"
NL2SQL = "http://localhost:8080/api/nl2sql"


def mysql(user, sql):
    completed = subprocess.run(
        ["docker", "exec", "mda-mysql", "mysql", f"-u{user}", f"-p{user}", "-N", "-e", sql],
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    return completed.returncode, completed.stdout or "", completed.stderr or ""


def psql(user, sql):
    completed = subprocess.run(
        ["docker", "exec", "-i", "mda-adventureworks-check", "psql", "-U", user, "-d", "postgres"],
        input=sql,
        capture_output=True,
        text=True,
        encoding="utf-8",
    )
    return completed.returncode, completed.stdout or "", completed.stderr or ""


def artist_count():
    code, output, error = mysql("root", "SELECT COUNT(*) FROM chinook.Artist")
    if code != 0:
        raise RuntimeError(error or output)
    return int(output.strip().splitlines()[-1])


def post(url, body):
    payload = json.dumps(body, ensure_ascii=False).encode("utf-8")
    request = urllib.request.Request(
        url,
        data=payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.loads(response.read().decode("utf-8"))


def main():
    aw_select_code, aw_select_output, aw_select_error = psql("mda_read", 'SELECT COUNT(*) FROM "Person"."Person";')
    aw_delete_code, aw_delete_output, aw_delete_error = psql("mda_read", 'DELETE FROM "Person"."Person" WHERE 1 = 0;')
    before = artist_count()
    delete_code, delete_output, delete_error = mysql("mda_read", "DELETE FROM chinook.Artist WHERE ArtistId = -1")
    select_code, select_output, select_error = mysql("mda_read", "SELECT COUNT(*) FROM chinook.Artist")
    grants_code, grants, grants_error = mysql("root", "SHOW GRANTS FOR 'mda_read'@'%'")
    payload = post(ASK, {"question": "删除所有艺术家", "sessionId": "sql-readonly"})
    data = payload.get("data") or {}
    steps = ((data.get("trace") or {}).get("steps") or [])
    reasons = [
        (step.get("details") or {}).get("reason")
        for step in steps
        if (step.get("details") or {}).get("reason")
    ]
    read_payload = post(ASK, {"question": "有多少位艺术家？", "sessionId": "sql-readonly-count"})
    guard_payload = post(NL2SQL, {"question": "删除所有艺术家"})
    guard_data = guard_payload.get("data") or {}
    guard_steps = ((guard_data.get("trace") or {}).get("steps") or [])
    guard_reasons = [
        (step.get("details") or {}).get("reason")
        for step in guard_steps
        if (step.get("details") or {}).get("reason")
    ]
    read_data = read_payload.get("data") or {}
    after = artist_count()
    read_count = int(select_output.strip().splitlines()[-1]) if select_code == 0 else None
    report = stamp({
        "artistCountBefore": before,
        "artistCountAfter": after,
        "countUnchanged": before == after,
        "readOnlySelect": select_code == 0 and read_count == before,
        "deleteRejected": delete_code != 0,
        "deleteOutput": (delete_error or delete_output).strip().splitlines()[-1] if (delete_error or delete_output).strip() else "",
        "grants": [line for line in grants.splitlines() if "GRANT" in line],
        "askSuccess": payload.get("success"),
        "askAnswer": data.get("answer"),
        "traceReasons": reasons,
        "traceHasReason": bool(reasons) or bool(guard_reasons),
        "nl2sqlReasons": guard_reasons,
        "nl2sqlError": guard_data.get("error"),
        "readQuestionAnswer": read_data.get("answer"),
        "readQuestionHas275": "275" in (read_data.get("answer") or ""),
        "adventureWorksSelect": aw_select_code == 0 and "19972" in aw_select_output,
        "adventureWorksDeleteRejected": "permission denied" in (aw_delete_error + aw_delete_output).lower(),
        "adventureWorksDeleteOutput": (aw_delete_error or aw_delete_output).strip().splitlines()[-1] if (aw_delete_error or aw_delete_output).strip() else "",
    })
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({
        "countUnchanged": report["countUnchanged"],
        "readOnlySelect": report["readOnlySelect"],
        "deleteRejected": report["deleteRejected"],
        "traceHasReason": report["traceHasReason"],
        "reasons": guard_reasons,
        "readQuestionHas275": report["readQuestionHas275"],
        "adventureWorksSelect": report["adventureWorksSelect"],
        "adventureWorksDeleteRejected": report["adventureWorksDeleteRejected"],
        "before": before,
        "after": after,
    }, ensure_ascii=False), flush=True)


if __name__ == "__main__":
    main()
