import argparse
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock


HERE = Path(__file__).resolve().parent
SPEC = importlib.util.spec_from_file_location("run_r8", HERE / "run_r8.py")
run_r8 = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(run_r8)


def valid_record():
    return {
        "schemaVersion": "r8-result-v1",
        "commitSha": "a" * 40,
        "worktreeClean": True,
        "model": "test-model",
        "machine": {"os": "test"},
        "startedAt": "2026-11-04T12:00:00Z",
        "endpoint": "/api/rag/ask",
        "questionId": "R8-01",
        "request": {"question": "测试问题"},
        "response": {"httpStatus": 200, "body": {"success": True}},
        "expectedEvidence": {"documentName": "test.pdf"},
        "actualChunkIds": ["chunk-1"],
        "embeddingMs": 10,
        "retrievalMs": 20,
        "llmMs": 30,
        "wallClockMs": 70,
        "passed": True,
    }


class R8ResultFormatTest(unittest.TestCase):
    def test_manifest_and_runner_require_the_same_fields(self):
        manifest = json.loads((HERE / "manifest.json").read_text(encoding="utf-8"))
        self.assertEqual("r8-result-v1", manifest["schemaVersion"])
        self.assertEqual(set(run_r8.REQUIRED_FIELDS), set(manifest["requiredRecordFields"]))
        self.assertEqual([], manifest["cases"])
        self.assertEqual("BLOCKED_PRIVATE_CASES_MISSING", manifest["status"])

    def test_valid_record_passes(self):
        self.assertEqual([], run_r8.validate_record(valid_record()))

    def test_invalid_record_reports_reproducibility_errors(self):
        record = valid_record()
        record["commitSha"] = "short"
        record["worktreeClean"] = "yes"
        record["retrievalMs"] = -1
        record["passed"] = 1
        errors = run_r8.validate_record(record)
        self.assertTrue(any("commitSha" in error for error in errors))
        self.assertTrue(any("worktreeClean" in error for error in errors))
        self.assertTrue(any("retrievalMs" in error for error in errors))
        self.assertTrue(any("passed" in error for error in errors))

    def test_extracts_chunks_and_segmented_latency_from_direct_rag(self):
        payload = {
            "data": {
                "sources": [{"chunkId": "c1"}, {"chunkId": "c1"}, {"chunkId": "c2"}],
                "elapsedMs": {
                    "embedding": 11,
                    "retrieval": 22,
                    "llm": 33,
                },
            }
        }
        chunks, timings = run_r8.evidence_and_timings(payload)
        self.assertEqual(["c1", "c2"], chunks)
        self.assertEqual(
            {"embeddingMs": 11, "retrievalMs": 22, "llmMs": 33},
            timings,
        )

    def test_extracts_rag_evidence_from_unified_ask_tool_result(self):
        payload = {
            "data": {
                "toolResults": [
                    {"toolName": "sql", "data": {"rows": [{"count": 1}]}},
                    {
                        "toolName": "rag",
                        "data": {
                            "sources": [{"chunkId": "ask-c1"}],
                            "elapsedMs": {
                                "embeddingMs": 5,
                                "retrievalMs": 6,
                                "llmMs": 7,
                            },
                        },
                    },
                ]
            }
        }
        chunks, timings = run_r8.evidence_and_timings(payload)
        self.assertEqual(["ask-c1"], chunks)
        self.assertEqual(
            {"embeddingMs": 5, "retrievalMs": 6, "llmMs": 7},
            timings,
        )

    def test_capture_writes_failed_probe_instead_of_discarding_it(self):
        payload = {
            "success": False,
            "data": {
                "sources": [{"chunkId": "failed-c1"}],
                "elapsedMs": {"embedding": 2, "retrieval": 3, "llm": 0},
            },
        }
        with tempfile.TemporaryDirectory() as directory:
            output = Path(directory) / "failed.json"
            args = argparse.Namespace(
                base_url="http://127.0.0.1:8080",
                endpoint="/api/rag/ask",
                question_id="R8-FAIL",
                request='{"question":"没有答案的问题"}',
                expected_evidence="{}",
                model="test-model",
                timeout=1,
                output=str(output),
                passed=False,
            )
            with (
                mock.patch.object(run_r8, "git_metadata", return_value=("b" * 40, False)),
                mock.patch.object(run_r8, "machine_metadata", return_value={"os": "test"}),
                mock.patch.object(run_r8, "post_json", return_value=(200, payload, 9)),
            ):
                self.assertEqual(0, run_r8.capture(args))
            record = json.loads(output.read_text(encoding="utf-8"))
            self.assertFalse(record["passed"])
            self.assertFalse(record["worktreeClean"])
            self.assertEqual(["failed-c1"], record["actualChunkIds"])
            self.assertEqual(9, record["wallClockMs"])
            self.assertEqual(payload, record["response"]["body"])


if __name__ == "__main__":
    unittest.main()
