"""Embedding calls serialize under the inference lock."""

from concurrent.futures import ThreadPoolExecutor
import threading

from app import bge_embedder


def test_embed_texts_serializes_under_lock(monkeypatch):
    active = 0
    max_active = 0
    lock = threading.Lock()

    class FakeTokenizer:
        def __call__(self, texts, padding=True, truncation=True, max_length=512, return_tensors="pt"):
            return {"input_ids": texts}

    class FakeModel:
        def eval(self):
            return self

        def __call__(self, **encoded):
            nonlocal active, max_active
            with lock:
                active += 1
                max_active = max(max_active, active)
            try:
                import torch

                batch = len(encoded["input_ids"])
                hidden = torch.zeros((batch, 2, bge_embedder.DIMENSION))
                hidden[:, 0, 0] = 1.0

                class Out:
                    last_hidden_state = hidden

                return Out()
            finally:
                with lock:
                    active -= 1

    monkeypatch.setattr(bge_embedder, "_tokenizer", FakeTokenizer())
    monkeypatch.setattr(bge_embedder, "_model", FakeModel())
    monkeypatch.setattr(bge_embedder, "_problem", None)

    def one(_):
        return bge_embedder.embed_texts(["hello"])

    with ThreadPoolExecutor(max_workers=8) as pool:
        list(pool.map(one, range(8)))

    assert max_active == 1
