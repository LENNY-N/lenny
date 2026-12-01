"""Local inference for the seeded, top-level service catalog."""

import argparse
import json
import re
import sys
import unicodedata
from pathlib import Path

import joblib
import numpy as np

from request_boundaries import boundary_rejections

ROOT = Path(__file__).resolve().parent
MODEL_PATH = ROOT / "artifacts" / "category_model.joblib"
NO_MATCH = "none"
ETHIOPIC_S_VARIANTS = str.maketrans("ሠሡሢሣሤሥሦ", "ሰሱሲሳሴስሶ")


def normalize(text):
    text = unicodedata.normalize("NFKC", text).casefold().translate(ETHIOPIC_S_VARIANTS)
    return " ".join(re.findall(r"[^\W_]+", text))


def rank(model, descriptions):
    probabilities = model.predict_proba([normalize(text) for text in descriptions])
    order = np.argsort(-probabilities, axis=1, kind="stable")[:, :2]
    row = np.arange(len(order))
    scores = probabilities[row, order[:, 0]]
    margins = scores - probabilities[row, order[:, 1]]
    return model.classes_[order[:, 0]], scores, margins


def score_policy(classes, probabilities, policy):
    known = classes != NO_MATCH
    known_indices = np.flatnonzero(known)
    best_index = known_indices[probabilities[:, known].argmax(axis=1)]
    rows = np.arange(len(best_index))
    best_score = probabilities[rows, best_index]
    alternatives = probabilities.copy()
    alternatives[rows, best_index] = -np.inf
    margin = best_score - alternatives.max(axis=1)
    distance = np.minimum(best_score - policy["minScore"], margin - policy["minMargin"])
    if "minScope" in policy:
        scope_score = 1 - probabilities[:, ~known][:, 0]
        distance = np.minimum(distance, scope_score - policy["minScope"])
    return classes[best_index], best_score, distance


def decision_distance(bundle, descriptions):
    model = bundle["model"]
    policy = bundle["policy"]
    probabilities = model.predict_proba([normalize(text) for text in descriptions])
    labels, scores, distances = score_policy(model.classes_, probabilities, policy)
    if "clauseScore" in policy:
        rejected = boundary_rejections(model, descriptions, labels, policy, normalize)
        distances[rejected] -= 2
    return labels, scores, distances


def no_suggestion(reason):
    return {"status": "no_suggestion", "reason": reason, "advisory": True}


class CategorySuggester:
    def __init__(self, path=MODEL_PATH):
        # joblib can execute code while loading. Use the artifact built by train.py.
        self.bundle = joblib.load(path)

    def suggest(self, description, active_category_ids=None):
        if description is None:
            return no_suggestion("insufficient_description")
        text = description.strip()
        if len(text) > 4000:
            return no_suggestion("description_too_long")
        if sum(char.isalpha() for char in normalize(text)) < 4:
            return no_suggestion("insufficient_description")

        labels, scores, distances = decision_distance(self.bundle, [text])
        label, score = labels[0], scores[0]
        if distances[0] < 0:
            return no_suggestion("uncertain_or_out_of_scope")

        category = self.bundle["catalog"][label]
        if active_category_ids is not None and category["id"] not in active_category_ids:
            return no_suggestion("category_unavailable")
        return {
            "status": "suggested",
            "categoryId": category["id"],
            "name": {"en": category["nameEn"], "am": category["nameAm"]},
            "modelScore": round(float(score), 4),
            "advisory": True,
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("description", nargs="?", help="Service request. Omit to read UTF-8 from stdin.")
    parser.add_argument("--active-category-id", action="append", help="Allowed category UUID. Repeat to supply a list.")
    args = parser.parse_args()
    description = args.description
    if description is None:
        description = sys.stdin.buffer.read().decode("utf-8-sig")
    try:
        result = CategorySuggester().suggest(description, args.active_category_id)
    except OSError:
        result = no_suggestion("model_unavailable")
    print(json.dumps(result, ensure_ascii=True))


if __name__ == "__main__":
    main()
