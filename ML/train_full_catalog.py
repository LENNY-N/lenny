"""Train the deployed bilingual classifier against the full active catalog and validate its readiness."""

import argparse
import hashlib
import json
import re
from collections import Counter
from itertools import product
from pathlib import Path
from time import perf_counter

import joblib
import numpy as np
from sklearn.metrics import f1_score, roc_auc_score
from threadpoolctl import threadpool_limits

from category_model import CategorySuggester, MODEL_PATH, NO_MATCH, ROOT, decision_distance, normalize, score_policy
from finalize_model import read_examples
from refined_model import text_classifier
from request_boundaries import boundary_rejections
from train import DATA, LANGUAGES, Example, load_splits

TUTORING = re.compile(r"\btutor(?:ing)?\b|አስጠኚ")
LEGACY_REMOVALS = {
    "Reattach a loose bathroom tile and secure the doormat trim",
    "የመታጠቢያ ሰድሩ ተነስቷል እና መልሶ መጣበቅ አለበት",
}


def catalog_data():
    catalog = json.loads((DATA / "catalog_full.json").read_text(encoding="utf-8"))
    parents = {child: parent for parent, info in catalog.items() for child in info["subcategories"]}
    if len(parents) != sum(len(info["subcategories"]) for info in catalog.values()):
        raise ValueError("Duplicate intent in catalog")
    return catalog, parents


def read_cases(split, parents, minimum_per_intent):
    rows = []
    for line in (DATA / f"full_catalog_{split}.txt").read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        intent, *groups = line.split("|")
        if len(groups) != len(LANGUAGES):
            raise ValueError(f"Missing language group in {split}: {intent}")
        label = NO_MATCH if intent == NO_MATCH else parents[intent]
        for language, descriptions in zip(LANGUAGES, groups):
            rows.extend((intent, Example(label, language, text)) for text in descriptions.split("~"))
    counts = Counter((intent, row.language) for intent, row in rows)
    if any(counts[intent, language] < minimum_per_intent for intent in parents for language in LANGUAGES):
        raise ValueError(f"Insufficient {split} coverage for a catalog intent")
    if any(len(row.text.strip()) < 10 for _, row in rows):
        raise ValueError(f"One of the {split} cases is too short for the live API")
    return rows


def prepare_data(parents):
    training = read_cases("train", parents, 1)
    calibration = read_cases("calibration", parents, 1)
    reserved = read_cases("test", parents, 1)
    normalized = [normalize(row.text) for _, row in training + calibration + reserved]
    duplicates = [text for text, count in Counter(normalized).items() if count > 1]
    if duplicates:
        raise ValueError(f"Duplicate full-catalog descriptions: {duplicates}")

    legacy = json.loads((DATA / "catalog.json").read_text(encoding="utf-8"))
    inherited = load_splits(legacy, include_refinement=True)
    inherited["train"].extend(read_examples("final_train.txt"))
    inherited["calibration"].extend(read_examples("boundary_calibration.txt"))
    seen = set(normalized)
    for split, target in (("train", training), ("calibration", calibration), ("test", reserved)):
        for row in inherited[split]:
            normalized_text = normalize(row.text)
            if normalized_text in seen or row.text in LEGACY_REMOVALS:
                continue
            # These rows predate Tutoring and used the old out-of-scope label.
            label = "09" if row.label == NO_MATCH and TUTORING.search(row.text) else row.label
            seen.add(normalized_text)
            target.append(("legacy", Example(label, row.language, row.text)))
    return training, calibration, reserved


def select_model(training, calibration, catalog):
    texts = [normalize(row.text) for _, row in training]
    labels = [row.label for _, row in training]
    counts = Counter(labels)
    dev_text = [row.text for _, row in calibration]
    expected = np.array([row.label for _, row in calibration])
    known = expected != NO_MATCH
    best = None
    with threadpool_limits(limits=1):
        for strength, word_weight, balance in product((40, 100), (0.45, 0.85), (0.50, 0.85, 1.0)):
            weights = np.array([(len(labels) / len(counts) / counts[label]) ** balance for label in labels])
            model = text_classifier(strength, word_weight).fit(texts, labels, logisticregression__sample_weight=weights)
            probabilities = model.predict_proba([normalize(text) for text in dev_text])
            for clause_score, clause_margin in product((0.40, 0.50), (0.10, 0.17)):
                fragment_policy = {"clauseScore": clause_score, "clauseMargin": clause_margin}
                predictions, _, _ = score_policy(model.classes_, probabilities, {"minScore": 0, "minMargin": 0})
                rejected = boundary_rejections(model, dev_text, predictions, fragment_policy, normalize)
                for score, margin in product((0.24, 0.30, 0.36, 0.42, 0.48), (0.05, 0.10, 0.15)):
                    policy = {"minScore": score, "minMargin": margin, **fragment_policy}
                    _, _, distance = score_policy(model.classes_, probabilities, policy)
                    accepted = (distance >= 0) & ~rejected
                    correct = int(np.sum(accepted & (predictions == expected)))
                    wrong = int(np.sum(known & accepted & (predictions != expected)))
                    false_accepts = int(np.sum(~known & accepted))
                    macro_recall = np.mean([np.mean(accepted[expected == label] & (predictions[expected == label] == label)) for label in catalog])
                    key = (correct - 3 * wrong - 3 * false_accepts, -false_accepts, -wrong, macro_recall, score, margin)
                    if best is None or key > best[0]:
                        best = key, {"model": model, "policy": policy, "catalog": catalog}, {
                            "strength": strength, "wordWeight": word_weight, "balance": balance, "correct": correct,
                            "wrongInScope": wrong, "falseAccepts": false_accepts,
                        }
    return best[1:]


def perturb(text):
    words = text.split()
    index = max(range(len(words)), key=lambda i: sum(char.isalpha() for char in words[i]))
    word = words[index]
    middle = len(word) // 2
    words[index] = word[:middle] + word[middle + 1:]
    return "  " + "  ".join(words) + " !! "


def metrics(suggester, cases, catalog, noisy=False, include_ranking=True):
    texts = [perturb(row.text) if noisy else row.text for _, row in cases]
    expected = np.array([row.label for _, row in cases])
    ids = {category["id"]: label for label, category in catalog.items()}
    active = set(ids)
    measured_at = perf_counter()
    displayed = np.array([ids.get(suggester.suggest(text, active).get("categoryId"), NO_MATCH) for text in texts])
    elapsed_ms = 1000 * (perf_counter() - measured_at) / len(texts)
    known = expected != NO_MATCH
    accepted = displayed != NO_MATCH
    correct = displayed == expected

    def totals(mask):
        return {
            "known": int((mask & known).sum()),
            "correct": int((mask & known & correct).sum()),
            "wrong": int((mask & known & accepted & ~correct).sum()),
            "expectedFallback": int((mask & ~known).sum()),
            "correctFallback": int((mask & ~known & correct).sum()),
        }

    languages = np.array([row.language for _, row in cases])
    intents = np.array([intent for intent, _ in cases])
    result = {
        "overall": totals(np.ones(len(texts), dtype=bool)),
        "precisionShown": float(np.sum(correct & accepted) / max(1, accepted.sum())),
        "macroF1": f1_score(expected, displayed, labels=[*catalog, NO_MATCH], average="macro", zero_division=0),
        "meanInferenceMs": elapsed_ms,
        "byLanguage": {language: totals(languages == language) for language in LANGUAGES},
        "byCategory": {label: totals(expected == label) for label in catalog},
        "byIntent": {intent: totals(intents == intent) for intent in sorted(set(intents) - {"legacy", NO_MATCH})},
        "errors": [
            {"intent": intent, "language": row.language, "expected": row.label, "returned": str(returned), "text": text}
            for (intent, row), returned, text in zip(cases, displayed, texts) if returned != row.label
        ],
    }
    if include_ranking:
        model = suggester.bundle["model"]
        probabilities = model.predict_proba([normalize(text) for text in texts])
        _, _, distance = decision_distance(suggester.bundle, texts)
        result["macroRocAuc"] = roc_auc_score(expected, probabilities, labels=model.classes_, multi_class="ovr", average="macro")
        result["scopeRocAuc"] = roc_auc_score(known, distance)
    return result


def passes(report):
    total = report["overall"]
    return (
        total["correct"] >= 0.85 * total["known"]
        and total["correctFallback"] >= 0.80 * total["expectedFallback"]
        and report["precisionShown"] >= 0.90
        and all(row["correct"] >= 0.75 * row["known"] for row in report["byCategory"].values())
        and all(row["correct"] >= 0.80 * row["known"] for row in report["byLanguage"].values())
        and all(row["correct"] >= 0.60 * row["known"] for row in report["byIntent"].values())
    )


def release_check(candidate, release, catalog):
    if candidate.bundle["catalog"] != catalog or set(candidate.bundle["model"].classes_) != set(catalog) | {NO_MATCH}:
        raise ValueError("The artifact does not cover the active catalog snapshot")
    clean = metrics(candidate, release, catalog)
    noisy = metrics(candidate, release, catalog, noisy=True)
    return {"clean": clean, "simulatedTypos": noisy, "passed": passes(clean) and passes(noisy)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    audit_dir = ROOT / "audit_local"
    parser.add_argument("--output", type=Path, default=audit_dir / "full_catalog_candidate.joblib")
    parser.add_argument("--baseline", type=Path, default=MODEL_PATH)
    parser.add_argument("--verify", type=Path, help="Check a packaged artifact against the release fixture without training")
    args = parser.parse_args()
    catalog, parents = catalog_data()
    training, calibration, reserved = prepare_data(parents)
    release = read_cases("release", parents, 1)
    release_texts = [normalize(row.text) for _, row in release]
    used_texts = {normalize(row.text) for _, row in training + calibration + reserved}
    if used_texts.intersection(release_texts) or len(release_texts) != len(set(release_texts)):
        raise ValueError("The release fixture must have no duplicates or overlap with other fixtures")
    if args.verify:
        report = release_check(CategorySuggester(args.verify), release, catalog)
        print(json.dumps({"clean": report["clean"]["overall"], "typos": report["simulatedTypos"]["overall"],
                          "passed": report["passed"]}, indent=2))
        raise SystemExit(0 if report["passed"] else 1)

    audit_dir.mkdir(exist_ok=True)
    bundle, selection = select_model(training, calibration, catalog)
    temporary = args.output.with_suffix(".tmp")
    joblib.dump(bundle, temporary, compress=3)
    temporary.replace(args.output)
    candidate = CategorySuggester(args.output)
    diagnostics = [case for case in reserved if case[0] != "legacy"]
    regression = [case for case in reserved if case[0] == "legacy"]
    report = {
        "catalogCategories": len(catalog), "catalogIntents": len(parents),
        "trainingRows": len(training), "calibrationRows": len(calibration),
        "sha256": hashlib.sha256(args.output.read_bytes()).hexdigest(),
        "modelSelection": selection, "policy": bundle["policy"],
        "baselineOnDiagnostics": metrics(CategorySuggester(args.baseline), diagnostics, catalog, include_ranking=False),
        "diagnostics": metrics(candidate, diagnostics, catalog),
        "diagnosticsWithTypos": metrics(candidate, diagnostics, catalog, noisy=True),
        "previousRegression": metrics(candidate, regression, catalog, include_ranking=False),
        "release": release_check(candidate, release, catalog),
    }
    report["passed"] = passes(report["diagnostics"]) and report["release"]["passed"]
    (audit_dir / "full_catalog_metrics.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({"passed": report["passed"], "diagnostics": report["diagnostics"]["overall"],
                      "release": report["release"]["clean"]["overall"], "policy": bundle["policy"]}, indent=2))
    if not report["passed"]:
        raise SystemExit(1)


if __name__ == "__main__":
    main()
