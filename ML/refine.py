"""Train and compare refined models using CPU and labeled fictional descriptions."""

import argparse
import json
from collections import defaultdict
from itertools import combinations, product
from pathlib import Path
from random import Random
from time import perf_counter

import joblib
import numpy as np
from threadpoolctl import threadpool_limits

from category_model import MODEL_PATH, NO_MATCH, ROOT, normalize, score_policy
from refined_model import ScopeCategoryModel, text_classifier
from train import DATA, LANGUAGES, evaluate, load_splits


def composite_negatives(train):
    """Combine two different in-scope jobs from training to simulate ambiguity."""
    groups = defaultdict(list)
    for row in train:
        if row.label != NO_MATCH:
            groups[row.language, row.label].append(row.text)
    connectors = {"en": (" and ", "; separately, "), "am": (" እና ", "። በተጨማሪ "), "mixed": (" and ", " እና ")}
    random = Random(2718)
    pairs = []
    for language in LANGUAGES:
        labels = sorted(label for lang, label in groups if lang == language)
        for a, b in combinations(labels, 2):
            for join in connectors[language]:
                jobs = [random.choice(groups[language, label]) for label in (a, b)]
                random.shuffle(jobs)
                pairs.append(normalize(join.join(jobs)))
    return list(dict.fromkeys(pairs))


def candidate_models(train, pairs):
    texts = [normalize(row.text) for row in train]
    labels = np.array([row.label for row in train])
    valid = labels != NO_MATCH
    known_texts = np.array(texts)[valid]
    augmented_scope = np.r_[valid, np.zeros(len(pairs), dtype=bool)]
    # Composed examples carry less weight than individually authored examples.
    weights = np.r_[np.ones(len(valid)), np.full(len(pairs), 0.40)]
    for strength in (10, 40, 100):
        flat = text_classifier(strength, word_weight=0.5).fit(texts, labels)
        yield f"flat_C{strength}", flat
    categories = {
        strength: text_classifier(strength, word_weight=0.5).fit(known_texts, labels[valid])
        for strength in (20, 80)
    }
    scopes = {
        strength: text_classifier(strength, word_weight=1.0).fit(
            texts + pairs, augmented_scope, logisticregression__sample_weight=weights
        )
        for strength in (10, 40, 100)
    }
    for (category_strength, category), (scope_strength, scope) in product(categories.items(), scopes.items()):
        yield f"two_stage_category_C{category_strength}_scope_C{scope_strength}", ScopeCategoryModel(category, scope)


def best_policy(model, calibration):
    expected = np.array([row.label for row in calibration])
    probabilities = model.predict_proba([normalize(row.text) for row in calibration])
    known = expected != NO_MATCH
    languages = np.array([row.language for row in calibration])
    best = None
    scope_thresholds = (None,)
    if isinstance(model, ScopeCategoryModel):
        scope_thresholds = (None, 0.35, 0.45, 0.55, 0.65)
    for score, margin, scope in product(range(20, 77, 4), range(4, 49, 4), scope_thresholds):
        policy = {"minScore": score / 100, "minMargin": margin / 100}
        if scope is not None:
            policy["minScope"] = scope
        labels, _, distance = score_policy(model.classes_, probabilities, policy)
        accepted = distance >= 0
        correct = accepted & (labels == expected)
        wrong_known = int((accepted & known & ~correct).sum())
        false_accept = int((accepted & ~known).sum())
        correct_count = int(correct.sum())
        worst_language = min(int((correct & (languages == language)).sum()) for language in LANGUAGES)
        # A bad suggestion has a higher cost than asking the customer to pick manually.
        utility = correct_count - 2 * (wrong_known + false_accept)
        key = (utility, -false_accept, -wrong_known, worst_language, correct_count, score, margin, scope or 0)
        if best is None or key > best[0]:
            best = key, policy, {
                "utility": utility, "correctSuggestions": correct_count, "falseAccepts": false_accept,
                "wrongInScopeSuggestions": wrong_known, "worstLanguageCorrect": worst_language,
            }
    return best


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "audit_local" / "pre_final.joblib")
    args = parser.parse_args()
    catalog = json.loads((DATA / "catalog.json").read_text(encoding="utf-8"))
    splits = load_splits(catalog, include_refinement=True)
    start = perf_counter()
    pairs = composite_negatives(splits["train"])
    reserved = {normalize(row.text) for name in ("calibration", "test") for row in splits[name]}
    if reserved.intersection(pairs):
        raise ValueError("Training simulation duplicates a reserved example")
    results = {}
    best = None
    with threadpool_limits(limits=1):
        for name, model in candidate_models(splits["train"], pairs):
            key, policy, scores = best_policy(model, splits["calibration"])
            results[name] = {"policy": policy, **scores}
            if best is None or key > best[0]:
                best = key, name, model, policy
    _, name, model, policy = best
    if results[name]["correctSuggestions"] == 0:
        raise RuntimeError("No useful model on the calibration split")
    report = {
        "model": name,
        "splitSizes": {split: len(rows) for split, rows in splits.items()},
        "scopeOnlySimulatedNegatives": len(pairs),
        "policy": policy,
        "calibrationCandidateComparison": results,
        "test": evaluate(splits["test"], model, policy, catalog),
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    temporary = args.output.with_suffix(".tmp")
    joblib.dump({"model": model, "policy": policy, "catalog": catalog}, temporary, compress=3)
    temporary.replace(args.output)
    (MODEL_PATH.parent / "evaluation.json").write_text(
        json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )
    print(json.dumps({"model": name, "policy": policy, "selection": results[name]}, indent=2))
    print(f"Trained in {perf_counter() - start:.2f}s.")


if __name__ == "__main__":
    main()
