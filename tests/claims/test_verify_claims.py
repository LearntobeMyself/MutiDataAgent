import hashlib
import json
import zipfile
import importlib.util
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("verify_claims", ROOT / "scripts" / "verify_claims.py")
verify_claims = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(verify_claims)

SHA = "a" * 40


def formal(**overrides):
    claim = {
        "id": "C-OK",
        "publication": "formal-with-limits",
        "commit": SHA,
        "evidence": "tests/result.json",
        "limits": "本仓库题，不是主办方成绩。",
        "datasetSha256": hashlib.sha256(b"{}").hexdigest(),
    }
    claim.update(overrides)
    return claim


class VerifyClaimsTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        (self.root / "tests").mkdir()
        (self.root / "tests" / "result.json").write_text("{}", encoding="utf-8")
        (self.root / "tests" / "untracked.json").write_text("{}", encoding="utf-8")
        self.tracked = {"tests/result.json"}

    def tearDown(self):
        self.directory.cleanup()

    def errors(self, claim):
        return verify_claims.claim_errors(claim, self.root, self.tracked)

    def test_complete_formal_claim_passes(self):
        self.assertEqual([], self.errors(formal()))

    def test_formal_claim_rejects_non_reproducible_commits(self):
        for commit in ("497e5de+uncommitted-rag-fix", "文件未记录", "与本次清单记录同一次提交", "A" * 40):
            with self.subTest(commit=commit):
                self.assertTrue(any("commit" in error for error in self.errors(formal(commit=commit))))

    def test_formal_claim_rejects_evidence_outside_repo(self):
        for evidence in ("D:/DESKTOP/report.md", "/workspace/mutidata-test/evidence/x.log", "../outside.json"):
            with self.subTest(evidence=evidence):
                self.assertTrue(any("不在仓库内" in error for error in self.errors(formal(evidence=evidence))))

    def test_formal_claim_rejects_missing_or_untracked_evidence(self):
        self.assertTrue(any("不存在" in e for e in self.errors(formal(evidence="tests/missing.json"))))
        self.assertTrue(any("未被 Git 跟踪" in e for e in self.errors(formal(evidence="tests/untracked.json"))))

    def test_formal_claim_requires_limits(self):
        self.assertTrue(any("limits" in error for error in self.errors(formal(limits=""))))

    def test_internal_and_forbidden_claims_are_not_held_to_formal_rules(self):
        for publication in ("internal", "forbidden"):
            claim = formal(publication=publication, commit="文件未记录", evidence="D:/DESKTOP/report.md")
            self.assertEqual([], self.errors(claim))

    def test_unknown_publication_and_duplicate_ids_are_reported(self):
        self.assertTrue(self.errors(formal(publication="public")))
        problems = verify_claims.verify([formal(), formal()], self.root, self.tracked)
        self.assertEqual(["id 重复"], problems["C-OK"])

    def test_document_markers_must_reference_formal_claims(self):
        (self.root / "report.md").write_text(
            "[[CLAIMS-BRIEF:C-OK, C-INTERNAL]]\n[[CLAIMS-TABLE:C-GONE]]\n",
            encoding="utf-8",
        )
        claims = [formal(), formal(id="C-INTERNAL", publication="internal")]
        self.assertEqual(
            {
                "C-INTERNAL": ["report.md 引用了 internal 声明"],
                "C-GONE": ["report.md 引用了不存在的声明"],
            },
            verify_claims.marker_errors(self.root, claims),
        )

    def test_missing_ledger_exits_with_clear_error(self):
        missing = self.root / "absent.yaml"
        with mock.patch.object(sys, "argv", ["verify_claims.py", "--claims", str(missing)]):
            with mock.patch.object(sys, "stderr", new_callable=io.StringIO) as stderr:
                self.assertEqual(2, verify_claims.main())
        self.assertIn("找不到声明账本", stderr.getvalue())

    def test_repeat_score_must_quote_the_minimum(self):
        evidence = self.root / "tests" / "repeat.json"
        evidence.write_text(
            json.dumps({"correct": {"min": 32, "max": 33}}),
            encoding="utf-8",
        )
        self.tracked.add("tests/repeat.json")
        hidden = self.errors(formal(evidence="tests/repeat.json", result="三次均为 33/33"))
        self.assertTrue(any("最低分 32" in error for error in hidden))
        self.assertTrue(any("覆盖" in error for error in hidden))
        shown = self.errors(formal(evidence="tests/repeat.json", result="三次最低 32/33，最高 33/33"))
        self.assertEqual([], [error for error in shown if "最低分" in error or "覆盖" in error])

    def test_dataset_sha_and_question_count_must_match_the_result_json(self):
        questions = self.root / "tests" / "questions.json"
        questions.write_text(json.dumps([{"id": "Q1"}, {"id": "Q2"}]), encoding="utf-8")
        digest = hashlib.sha256(questions.read_bytes()).hexdigest()
        evidence = self.root / "tests" / "scored.json"
        evidence.write_text(
            json.dumps({
                "sourceQuestions": "tests/questions.json",
                "total": 2,
                "passed": 1,
            }),
            encoding="utf-8",
        )
        self.tracked.update({"tests/questions.json", "tests/scored.json"})
        missing = self.errors(formal(evidence="tests/scored.json", result="1/2"))
        self.assertTrue(any("datasetSha256" in error for error in missing))
        matched = formal(
            evidence="tests/scored.json",
            result="通过 1/2",
            datasetSha256=digest,
        )
        self.assertEqual([], self.errors(matched))
        evidence.write_text(
            json.dumps({
                "sourceQuestions": "tests/questions.json",
                "total": 9,
                "passed": 1,
            }),
            encoding="utf-8",
        )
        mismatch = self.errors(formal(
            evidence="tests/scored.json",
            result="通过 1/9",
            datasetSha256=digest,
        ))
        self.assertTrue(any("题集有 2 题" in error for error in mismatch))

    def test_submission_zip_rejects_env_keys_and_private_paths(self):
        archive_path = self.root / "package.zip"
        with zipfile.ZipFile(archive_path, "w") as archive:
            archive.writestr(".env", "LLM_API_KEY=sk-test-placeholder-not-a-secret6\n")
            archive.writestr("notes.md", "证据在 D:/DESKTOP/report.md 和 /workspace/mutidata-test/log\n")
            archive.writestr(".env.example", "LLM_API_KEY=\n")
        errors = verify_claims.zip_errors(archive_path)
        self.assertTrue(any(".env" in error and "含有 .env" in error for error in errors))
        self.assertTrue(any("API 密钥" in error for error in errors))
        self.assertTrue(any("D:/DESKTOP/report.md" in error for error in errors))
        self.assertTrue(any("/workspace/mutidata-test/log" in error for error in errors))
        self.assertFalse(any(".env.example" in error and "含有 .env" in error for error in errors))

        clean_path = self.root / "clean.zip"
        with zipfile.ZipFile(clean_path, "w") as archive:
            archive.writestr(".env.example", "LLM_API_KEY=\n")
            archive.writestr("README.md", "证据在 tests/nl2sql/a1-results.json\n")
        self.assertEqual([], verify_claims.zip_errors(clean_path))
        self.assertEqual(["ZIP 不存在: missing.zip"], verify_claims.zip_errors(Path("missing.zip")))

    def test_embedded_dataset_hashes_the_evidence_file(self):
        evidence = self.root / "tests" / "embedded.json"
        payload = '{"questions":[{"id":"Q1"}]}'
        evidence.write_text(payload, encoding="utf-8")
        digest = hashlib.sha256(payload.encode("utf-8")).hexdigest()
        self.tracked.add("tests/embedded.json")
        missing = self.errors(formal(evidence="tests/embedded.json", result="1/1", datasetSha256=""))
        self.assertTrue(any("证据文件" in error and digest in error for error in missing))
        self.assertEqual(
            [],
            self.errors(formal(evidence="tests/embedded.json", result="1/1", datasetSha256=digest)),
        )

    def test_version_contrast_keeps_the_three_packages_apart(self):
        valid = """
## 版本对照

| 初赛材料版 | 账本基线 | `dca75a14d121b6cff674383aa9165eb7ba27fd22` |
| 当前代码版 | 本仓库当前提交 | 运行 `git rev-parse HEAD` |
| 决赛提交版 | 未冻结 | 无 |

## 下一节
"""
        self.assertEqual([], verify_claims.version_contrast_errors(valid, ROOT))
        frozen = valid.replace("未冻结", "已冻结")
        self.assertTrue(any("未冻结" in error for error in verify_claims.version_contrast_errors(frozen, ROOT)))
        moved = valid.replace("dca75a14d121b6cff674383aa9165eb7ba27fd22", "b" * 40)
        self.assertTrue(any("账本基线" in error for error in verify_claims.version_contrast_errors(moved, ROOT)))

    def test_loader_reads_ledger_format(self):
        ledger = self.root / "claims.yaml"
        ledger.write_text(
            "claims:\n"
            "  - id: C-X\n"
            "    result: 10/10\n"
            "    publication: internal\n",
            encoding="utf-8",
        )
        self.assertEqual(
            [{"id": "C-X", "result": "10/10", "publication": "internal"}],
            verify_claims.load_claims(ledger),
        )


if __name__ == "__main__":
    unittest.main()
