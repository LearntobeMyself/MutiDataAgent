import os
import unittest
from pathlib import Path

import app.bge_embedder as embedder


class BgePathTest(unittest.TestCase):
    def setUp(self):
        self.previous = os.environ.get("BGE_MODEL_DIR")

    def tearDown(self):
        if self.previous is None:
            os.environ.pop("BGE_MODEL_DIR", None)
        else:
            os.environ["BGE_MODEL_DIR"] = self.previous

    def test_source_has_no_personal_cache_path(self):
        source = Path(embedder.__file__).read_text(encoding="utf-8")
        self.assertNotIn("25214", source)
        self.assertNotIn("huggingface", source.lower())
        self.assertEqual(embedder.DIMENSION, 1024)

    def test_missing_directory_names_the_variable_and_relative_dir(self):
        os.environ.pop("BGE_MODEL_DIR", None)
        path = embedder.expected_model_dir()
        message = embedder.model_problem()
        self.assertIn("bge-large-zh-v1.5", str(path))
        if path.is_dir() and (path / "config.json").is_file():
            # Local weights prepared by scripts/download-bge.ps1
            self.assertIsNone(message)
        else:
            self.assertIsNotNone(message)
            self.assertIn("BGE_MODEL_DIR", message)
            self.assertIn("models", message)
            self.assertIn("bge-large-zh-v1.5", message)
            self.assertNotIn("25214", message)

    def test_configured_missing_directory_does_not_fall_back_to_another_path(self):
        os.environ["BGE_MODEL_DIR"] = "missing-bge-model-dir"
        message = embedder.model_problem()
        self.assertIn("BGE_MODEL_DIR", message)
        self.assertIn("missing-bge-model-dir", message)
        self.assertEqual(embedder.expected_model_dir(), Path("missing-bge-model-dir"))


if __name__ == "__main__":
    unittest.main()
