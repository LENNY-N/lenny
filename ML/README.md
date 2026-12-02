# Local service category suggestion

This classifier covers all 15 top-level categories in the production catalog snapshot, with English, Amharic, and mixed-language examples for all 45 subcategories. It returns an advisory parent-category ID or a `no_suggestion` result. Training and inference run on CPU without an external service.

## Run locally

From the repository root in PowerShell, with Python 3.10 or 3.11:

```powershell
Set-Location ML
python -m venv .venv
./.venv/Scripts/python.exe -m pip install --no-cache-dir -r requirements.txt
./.venv/Scripts/python.exe train_full_catalog.py
./.venv/Scripts/python.exe train_full_catalog.py --verify artifacts/category_model.joblib
./.venv/Scripts/python.exe category_model.py "Water is leaking from the pipe under my sink"
./.venv/Scripts/python.exe -m unittest -v
```

On macOS or Linux, use `.venv/bin/python` in place of `./.venv/Scripts/python.exe`. Inference also accepts UTF-8 stdin when the description argument is omitted. The repository includes the trained artifact, so training is optional for an initial prediction. Load only an artifact built from trusted project sources with the pinned dependencies.

## Training and fallback

- `data/catalog_full.json` records the active category and subcategory IDs and bilingual labels returned by the production catalog. Keep older `data/catalog.json` for reproducing the original experiment. Update the snapshot and label examples when the live catalog changes.
- The full-catalog fixtures group fictional descriptions by subcategory ID and language. The trainer maps the subcategory labels to parent IDs. The `none` label covers vague requests, unrelated jobs submitted together, and services outside the catalog.
- `train_full_catalog.py` compares class weighting and regularization for supervised word and character TF-IDF with multinomial logistic regression. It selects fallback thresholds on calibration data. The release check includes per-category, per-language, and per-subcategory coverage, along with a controlled typo simulation. Reports and candidate artifacts are Git-ignored under `audit_local`.
- Training writes a candidate under `audit_local`. Once verification passes, copy the candidate to `artifacts/category_model.joblib` to package it. The worker still validates the winning ID against the live active category list. Customers confirm their choice.

The release fixture is synthetic. Independently written bilingual descriptions are needed to estimate real-customer performance.

## Backend API

Call `POST /api/v1/customers/me/category-suggestions/local` only when the customer presses **Suggest category**. Use the customer's normal bearer token and send an English, Amharic, or mixed-language `description` in JSON. A response with `status: suggested` contains `suggestedCategoryId` and the localized `name`. With `status: no_suggestion`, keep manual selection available. The customer still confirms the category.

The original `POST /api/v1/customers/me/category-suggestions` route also uses the local worker on Hetzner and preserves its response format for existing app builds.

The Hetzner Compose stack keeps one Python worker loaded on a private network with no published port. It has a 256 MiB memory cap and a half-CPU quota. Kotlin permits one in-flight model call per backend instance and returns a fallback if the worker is busy, unavailable, or takes longer than the request timeout. The backend can start independently of model readiness.
