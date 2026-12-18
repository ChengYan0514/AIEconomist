import hashlib
import io
from pathlib import Path

if __name__ == "__main__" and not __package__:
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
    __package__ = "engine.scripts"

import numpy as np
import pandas as pd
from sklearn.preprocessing import normalize

from ..stw_cache import load_matrix, matrix_key, validate


def embedding_batches(client, texts, model_name, batch_size, *, warmup=False):
    for offset in range(0, len(texts), batch_size):
        batch = texts[offset:offset + batch_size]
        response = client.embeddings.create(
            model=model_name, input=batch, encoding_format="float", warmup=warmup,
        )
        if len(response.data) != len(batch):
            raise ValueError("Incomplete embeddings")
        yield np.array([item.embedding for item in response.data], dtype=np.float32)


def top_matches(vectors, matrix, batch_size):
    # Keep the original query batches and the full reference axis. A singleton
    # tail of a split batch needs padding to keep BLAS on the matrix kernel.
    limit = max(1, 1_048_576 // len(matrix))
    for start in range(0, len(vectors), batch_size):
        batch = vectors[start:start + batch_size]
        for offset in range(0, len(batch), limit):
            queries = normalize(batch[offset:offset + limit])
            count = len(queries)
            if count == 1 and len(batch) > 1:
                queries = np.repeat(queries, 2, axis=0)
            scores = (queries @ matrix.T)[:count]
            indices = np.argmax(scores, axis=1)
            yield indices, scores[np.arange(count), indices]


def run(task):
    cfg = task.config
    mapping = cfg["map"]
    output = Path(mapping["output_path"])
    output.parent.mkdir(parents=True, exist_ok=True)
    model_type = cfg["pipeline"]["map"]["model_type"]
    model = cfg["models"][model_type]
    batch_size = int(mapping.get("batch_size", 20))

    df = pd.read_csv(mapping["causal_data_path"], low_memory=False, dtype=str, keep_default_na=False)
    if df.empty:
        df.assign(cause_standard="", cause_score="", effect_standard="", effect_score="").to_csv(
            output, index=False, encoding="utf-8-sig",
        )
        return str(output)
    client = task.client(model_type)
    entities = list(dict.fromkeys([*df["cause"], *df["effect"]]))
    vectors = np.concatenate(list(embedding_batches(client, entities, model["model"], batch_size)))
    if vectors.ndim != 2 or not vectors.shape[1]:
        raise ValueError("Invalid entity embeddings")
    dimension = vectors.shape[1]
    validate(vectors, (len(entities), dimension), reject_zero=False)
    positions = {value: idx for idx, value in enumerate(entities)}

    vocabulary = Path(mapping["standard_terms_path"]).read_bytes()
    labels = pd.read_csv(io.BytesIO(vocabulary))["label_en"].dropna().unique().tolist()
    key = matrix_key(hashlib.sha256(vocabulary).hexdigest(), labels, model, dimension)
    root = task.root
    cache_dir = root.parent.parent / "stw_cache" if root.parent.name == "runs" else root / ".stw_cache"
    matrix = load_matrix(
        cache_dir, key, (len(labels), dimension),
        lambda: embedding_batches(client, labels, model["model"], batch_size, warmup=True),
        task.budget,
    )

    size = int(mapping.get("similarity_batch_size", 8192))
    for col in ("cause", "effect"):
        column_vectors = vectors[df[col].map(positions).to_numpy()]
        terms, scores = [], []
        for indices, chunk_scores in top_matches(column_vectors, matrix, size):
            task.budget.check_cancel()
            terms.extend(labels[index] for index in indices)
            scores.extend(chunk_scores.tolist())
        df[f"{col}_standard"] = terms
        df[f"{col}_score"] = scores

    df.to_csv(output, index=False, encoding="utf-8-sig")
    return str(output)


if __name__ == "__main__":
    import argparse

    from ..task import CallBudget, TaskContext
    from .common import load_config

    parser = argparse.ArgumentParser()
    parser.add_argument("--config", type=Path, default=Path("config.yaml"))
    parser.add_argument("--max-calls", type=int, default=2000)
    args = parser.parse_args()
    config = load_config(args.config)
    mapping = config["map"]
    root = Path(mapping["output_path"]).resolve().parent / ".stw-map"
    context = TaskContext(config, root, CallBudget(args.max_calls, root, mapping.get("warmup_max_calls", 2000)),
                          None, None)
    try:
        run(context)
    finally:
        context.close()
