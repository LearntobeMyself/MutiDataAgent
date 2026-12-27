"""Check the local BGE directory and vector dimension. Does not download a model."""

from app.bge_embedder import DIMENSION, embed_texts, expected_model_dir, model_problem


def main() -> int:
    problem = model_problem()
    if problem is not None:
        print(problem)
        return 1
    try:
        vector = embed_texts(["预检"])[0]
    except Exception as exc:
        print(str(exc).splitlines()[0])
        return 1
    if len(vector) != DIMENSION:
        print(f"expected dimension {DIMENSION}, got {len(vector)}")
        return 1
    print(f"BGE ready: {expected_model_dir()} dimension {DIMENSION}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
