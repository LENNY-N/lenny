"""Estimator for a supervised scope decision and a conditional category decision."""

import numpy as np
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression
from sklearn.pipeline import FeatureUnion, make_pipeline

from category_model import NO_MATCH


def text_classifier(strength, word_weight):
    character = TfidfVectorizer(analyzer="char_wb", ngram_range=(2, 5), sublinear_tf=True)
    words = TfidfVectorizer(ngram_range=(1, 2), sublinear_tf=True)
    features = FeatureUnion([("character", character), ("word", words)], transformer_weights={"word": word_weight})
    return make_pipeline(features, LogisticRegression(C=strength, max_iter=1000))


class ScopeCategoryModel:
    def __init__(self, category_model, scope_model):
        self.category_model = category_model
        self.scope_model = scope_model
        self.classes_ = np.append(category_model.classes_, NO_MATCH)

    def predict_proba(self, descriptions):
        in_scope = self.scope_model.predict_proba(descriptions)[:, 1]
        category_given_scope = self.category_model.predict_proba(descriptions)
        return np.column_stack((in_scope[:, None] * category_given_scope, 1 - in_scope))
