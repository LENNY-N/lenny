"""Add the final fallback policy to a trained category classifier."""

import argparse
import json
from itertools import product
from pathlib import Path

import joblib
import numpy as np

from category_model import MODEL_PATH, NO_MATCH, ROOT, normalize, score_policy
from request_boundaries import boundary_rejections
from refined_model import text_classifier
from train import Example, load_splits
from threadpoolctl import threadpool_limits


def select_policy(bundle, calibration):
    model = bundle["model"]
    texts = [row.text for row in calibration]
    expected = np.array([row.label for row in calibration])
    known = expected != NO_MATCH
    probabilities = model.predict_proba([normalize(text) for text in texts])
    best = None
    # An individual clause carries less evidence than the complete description.
    for clause_score, clause_margin in product((0.35, 0.40, 0.45), (0.10, 0.16)):
        policy = {**bundle["policy"], "clauseScore": clause_score, "clauseMargin": clause_margin}
        labels, _, distances = score_policy(model.classes_, probabilities, policy)
        rejected = boundary_rejections(model, texts, labels, policy, normalize)
        accepted = (distances >= 0) & ~rejected
        correct = int((accepted & (labels == expected)).sum())
        false_accepts = int((accepted & ~known).sum())
        wrong = int((accepted & known & (labels != expected)).sum())
        key = (correct - 2 * (wrong + false_accepts), -false_accepts, -wrong, correct, clause_score, clause_margin)
        if best is None or key > best[0]:
            best = key, policy
    key, policy = best
    return policy, {"correctSuggestions": key[3], "falseAccepts": -key[1], "wrongInScope": -key[2]}


def read_examples(filename):
    return [
        Example(*line.split("|", 2))
        for line in (ROOT / "data" / filename).read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    ]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=ROOT / "audit_local" / "pre_final.joblib")
    parser.add_argument("--output", type=Path, default=MODEL_PATH)
    args = parser.parse_args()
    bundle = joblib.load(args.source)
    splits = load_splits(bundle["catalog"], include_refinement=True)
    calibration = splits["calibration"]
    calibration.extend(read_examples("boundary_calibration.txt"))
    training = splits["train"]
    training.extend(read_examples("final_train.txt"))
    normalized = [normalize(row.text) for rows in splits.values() for row in rows]
    if len(set(normalized)) != len(normalized):
        raise ValueError("Duplicate input in training, calibration or test data")
    with threadpool_limits(limits=1):
        model = text_classifier(40, word_weight=0.5).fit(
            [normalize(row.text) for row in training], [row.label for row in training]
        )
        bundle = {**bundle, "model": model}
        policy, metrics = select_policy(bundle, calibration)
    temporary = args.output.with_suffix(".tmp")
    joblib.dump({**bundle, "policy": policy}, temporary, compress=3)
    temporary.replace(args.output)
    print(json.dumps({"trainingRows": len(training), "calibrationRows": len(calibration), "policy": policy, **metrics}, indent=2))


if __name__ == "__main__":
    main()
