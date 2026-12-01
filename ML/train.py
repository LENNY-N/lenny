"""Train, choose an abstention policy on calibration data, and evaluate once on test data."""

import json
from collections import Counter
from dataclasses import dataclass
from itertools import product
from time import perf_counter

import joblib
import numpy as np
import sklearn
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.pipeline import FeatureUnion, make_pipeline
from threadpoolctl import threadpool_limits

from category_model import NO_MATCH, ROOT, decision_distance, normalize, rank

DATA = ROOT / "data"
LANGUAGES = ("en", "am", "mixed")


@dataclass(frozen=True)
class Example:
    label: str
    language: str
    text: str


def load_splits(catalog, include_refinement=False):
    splits = {}
    seen = set()
    labels = set(catalog) | {NO_MATCH}
    for split in ("train", "calibration", "test"):
        examples = []
        lines = (DATA / f"{split}.txt").read_text(encoding="utf-8").splitlines()
        if include_refinement and split != "test":
            lines.extend((DATA / f"refinement_{split}.txt").read_text(encoding="utf-8").splitlines())
        for line in lines:
            if not line.strip() or line.startswith("#"):
                continue
            label, language, text = line.split("|", 2)
            normalized = normalize(text)
            if label not in labels or language not in LANGUAGES or not normalized or normalized in seen:
                raise ValueError(f"Invalid or duplicate example in {split}: {line}")
            seen.add(normalized)
            examples.append(Example(label, language, text))
        if {example.label for example in examples} != labels:
            raise ValueError(f"Missing category in {split}")
        splits[split] = examples
    counts = Counter(example.label for example in splits["test"])
    if any(counts[label] < 5 for label in catalog):
        raise ValueError("Evaluation requires at least five examples per category")
    return splits


def candidates():
    for use_words, strength in product((False, True), (5, 20, 80)):
        features = TfidfVectorizer(analyzer="char_wb", ngram_range=(2, 5), sublinear_tf=True)
        name = "character"
        if use_words:
            words = TfidfVectorizer(ngram_range=(1, 2), sublinear_tf=True)
            features = FeatureUnion([("character", features), ("word", words)], transformer_weights={"word": 0.5})
            name = "character_and_word"
        yield f"{name}_C{strength}", make_pipeline(features, LogisticRegression(C=strength, max_iter=1000))


def select_model(train, calibration):
    train_text = [normalize(example.text) for example in train]
    train_labels = [example.label for example in train]
    texts = [example.text for example in calibration]
    expected = np.array([example.label for example in calibration])
    best = None
    for name, model in candidates():
        model.fit(train_text, train_labels)
        labels, scores, margins = rank(model, texts)
        for score, margin in product(np.arange(20, 81, 2) / 100, np.arange(6, 61, 2) / 100):
            accepted = (labels != NO_MATCH) & (scores >= score) & (margins >= margin)
            correct = int(np.sum(accepted & (labels == expected)))
            wrong = int(np.sum(accepted)) - correct
            unsafe = int(np.sum(accepted & (expected == NO_MATCH)))
            if unsafe > 1 or wrong > 0.10 * (correct + wrong):
                continue
            key = (correct, -unsafe, -wrong, score, margin)
            if best is None or key > best[0]:
                best = key, name, model, {"minScore": float(score), "minMargin": float(margin)}
    if best is None or best[0][0] == 0:
        raise RuntimeError("No candidate produced a useful abstention policy on calibration data")
    return best[1:]


def evaluate(examples, model, policy, catalog):
    texts = [example.text for example in examples]
    labels, scores, margins = rank(model, texts)
    expected = np.array([example.label for example in examples])
    _, _, distance = decision_distance({"model": model, "policy": policy}, texts)
    accepted = distance >= 0
    in_scope = expected != NO_MATCH
    correct = labels == expected

    def summarize(mask):
        known = mask & in_scope
        unknown = mask & ~in_scope
        shown = mask & accepted
        return {
            "inScope": int(known.sum()),
            "correctTop1BeforeFallback": int((known & correct).sum()),
            "correctSuggestions": int((shown & correct).sum()),
            "inScopeFallbacks": int((known & ~accepted).sum()),
            "wrongSuggestions": int((shown & ~correct).sum()),
            "shown": int(shown.sum()),
            "expectedFallbacks": int(unknown.sum()),
            "correctFallbacks": int((unknown & ~accepted).sum()),
        }

    return {
        "overall": summarize(np.ones(len(expected), dtype=bool)),
        "byLanguage": {
            language: summarize(np.array([example.language == language for example in examples]))
            for language in LANGUAGES
        },
        "byCategory": {category["nameEn"]: summarize(expected == label) for label, category in catalog.items()},
        "misses": [
            {"text": example.text, "expected": example.label, "top": str(label), "shown": bool(shown),
             "modelScore": round(float(score), 4), "margin": round(float(margin), 4)}
            for example, label, shown, good, score, margin in zip(examples, labels, accepted, correct, scores, margins)
            if bool(shown and good) != (example.label != NO_MATCH) or (shown and not good)
        ],
    }


def main():
    catalog = json.loads((DATA / "catalog.json").read_text(encoding="utf-8"))
    splits = load_splits(catalog)
    start = perf_counter()
    with threadpool_limits(limits=1):
        name, model, policy = select_model(splits["train"], splits["calibration"])
    report = {
        "model": name,
        "sklearnVersion": sklearn.__version__,
        "policy": policy,
        "splitSizes": {name: len(rows) for name, rows in splits.items()},
        "calibration": evaluate(splits["calibration"], model, policy, catalog),
        "test": evaluate(splits["test"], model, policy, catalog),
    }
    output = ROOT / "audit_local"
    output.mkdir(exist_ok=True)
    rebuilt_model = output / "retrained_baseline.joblib"
    temporary = rebuilt_model.with_suffix(".tmp")
    joblib.dump({"model": model, "policy": policy, "catalog": catalog}, temporary, compress=3)
    temporary.replace(rebuilt_model)
    report_path = output / "retrained_baseline_evaluation.json"
    report_path.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(json.dumps({"model": name, "policy": policy, "test": report["test"]["overall"]}, indent=2))
    print(f"Trained and evaluated in {perf_counter() - start:.2f}s. See {report_path.name} for details.")


if __name__ == "__main__":
    main()
