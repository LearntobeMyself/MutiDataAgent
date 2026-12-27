import os
import threading
from pathlib import Path

os.environ["HF_HUB_OFFLINE"] = "1"
os.environ["TRANSFORMERS_OFFLINE"] = "1"
os.environ["HF_HUB_DISABLE_TELEMETRY"] = "1"

import torch
from transformers import AutoModel, AutoTokenizer

DIMENSION = 1024
RELATIVE_MODEL_DIR = Path(__file__).resolve().parents[1] / "models" / "bge-large-zh-v1.5"

_lock = threading.Lock()
_tokenizer = None
_model = None
_problem = None


def expected_model_dir() -> Path:
    configured = os.environ.get("BGE_MODEL_DIR", "").strip()
    if configured:
        return Path(configured)
    return RELATIVE_MODEL_DIR


def model_problem() -> str | None:
    path = expected_model_dir()
    if path.is_dir() and (path / "config.json").is_file():
        return None
    configured = os.environ.get("BGE_MODEL_DIR", "").strip()
    looked_at = f" BGE_MODEL_DIR={configured}." if configured else ""
    return (
        "BGE model not found."
        + looked_at
        + " Set BGE_MODEL_DIR to a local BAAI/bge-large-zh-v1.5 directory, "
        + f"or place the model in {RELATIVE_MODEL_DIR}. Offline only; it will not be downloaded."
    )


def load_model():
    global _tokenizer, _model, _problem
    if _model is not None:
        return
    with _lock:
        if _model is not None:
            return
        problem = model_problem()
        if problem is not None:
            _problem = problem
            raise RuntimeError(problem)
        tokenizer = AutoTokenizer.from_pretrained(expected_model_dir(), local_files_only=True)
        model = AutoModel.from_pretrained(expected_model_dir(), local_files_only=True)
        model.eval()
        _tokenizer = tokenizer
        _model = model
        _problem = None


def embedding_state() -> tuple[str, str]:
    if _model is not None:
        return "UP", f"dimension {DIMENSION}"
    problem = _problem or model_problem()
    return "DOWN", problem or "embedding model is not loaded"


def embed_texts(texts: list[str]) -> list[list[float]]:
    if not texts:
        return []
    load_model()
    # Serialize forward passes: concurrent CPU inference on one BGE model thrash
    # each other and inflate p95 under RAG load without helping throughput.
    with _lock:
        encoded = _tokenizer(
            texts,
            padding=True,
            truncation=True,
            max_length=512,
            return_tensors="pt",
        )
        with torch.no_grad():
            output = _model(**encoded)
            vectors = output.last_hidden_state[:, 0]
            vectors = torch.nn.functional.normalize(vectors, p=2, dim=1)
        if vectors.shape[1] != DIMENSION:
            raise RuntimeError(f"expected dimension {DIMENSION}, got {vectors.shape[1]}")
        if torch.isnan(vectors).any() or torch.isinf(vectors).any():
            raise RuntimeError("embedding contains NaN or Inf")
        return vectors.tolist()
