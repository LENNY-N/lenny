# Local service category suggestion

This prototype classifies English, Amharic, and mixed-language service descriptions into one of Lenny's eight seeded top-level categories. It returns a suggestion for the customer to confirm or a `no_suggestion` result so the customer can use the manual picker. Training and inference run on CPU without an external service. The Kotlin application can be started and used independently.

## Run locally

From the repository root in PowerShell, with Python 3.10 or 3.11:

```powershell
Set-Location ML
python -m venv .venv
./.venv/Scripts/python.exe -m pip install --no-cache-dir -r requirements.txt
./.venv/Scripts/python.exe refine.py
./.venv/Scripts/python.exe finalize_model.py
./.venv/Scripts/python.exe category_model.py "Water is leaking from the pipe under my sink"
./.venv/Scripts/python.exe -m unittest -v
```

On macOS or Linux, use `.venv/bin/python` in place of `./.venv/Scripts/python.exe`. Inference also accepts UTF-8 stdin when the description argument is omitted. The repository includes the trained artifact, so training is optional for an initial prediction. Load only an artifact built from trusted project sources with the pinned dependencies.

## Training and fallback

- `data/catalog.json` mirrors the root category UUIDs and labels from migration `V14__seed_addis_service_categories.sql`. Subcategories and categories added by administrators need their own labeled examples before the model can suggest them.
- Data files use `category suffix|language|text`. The label `none` covers vague requests, multiple unrelated jobs, and out-of-catalog services. All examples are fictional. The trainer checks for normalized duplicates across splits.
- `refine.py` compares a nine-class model with a two-stage scope and category model and saves the intermediate artifact under `audit_local`. `finalize_model.py` retrains the selected character-and-word TF-IDF classifier with targeted bilingual examples and builds the runnable artifact. A low score, small runner-up margin, or winning `none` class triggers fallback. The final policy also handles explicit near-domain cues and falls back if separate clauses point confidently to different categories. Treat the model score as an internal ranking signal.
- For future integration, load `CategorySuggester` once and pass the current active category IDs to `suggest(description, active_category_ids)`. A winning category absent from that list triggers fallback. Apply the platform's category validation when the customer confirms their choice.

The audit and generated metrics stay in the local workspace. Before connecting the backend, evaluate the artifact on independently written bilingual requests and validate manual override and end-to-end timing during integration testing.

## Backend API

Call `POST /api/v1/customers/me/category-suggestions/local` only when the customer presses **Suggest category**. Use the customer's normal bearer token and send an English, Amharic, or mixed-language `description` in JSON. A response with `status: suggested` contains `suggestedCategoryId` and the localized `name`. With `status: no_suggestion`, keep manual selection available. The customer still confirms the category.

The Hetzner Compose stack keeps one Python worker loaded on a private network with no published port. It has a 256 MiB memory cap and a half-CPU quota. Kotlin permits one in-flight model call per backend instance and returns a fallback if the worker is busy, unavailable, or takes longer than the request timeout. The backend can start independently of model readiness.
