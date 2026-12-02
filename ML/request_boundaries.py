"""Conservative fallback for recognizable catalog boundaries."""

import re

import numpy as np

VEHICLE = re.compile(
    r"(?<![a-z])(?:car|automobile|vehicle|taxi|minibus|minivan|van|bus|suv|truck|motorcycle|scooter)(?![a-z])"
    r"|መኪና|ተሽከርካሪ|ታክሲ|ሚኒባስ|አውቶቡስ|ሞተር\s*ሳይክል"
)
COOLING = re.compile(
    r"\b(?:a\s*c|air\s*con(?:dition(?:er|ing)?)?|climate control|cabin cooling)\b"
    r"|ኤሲ|ኤ\s*ሲ|ማቀዝቀዣ|ቀዝቃዛ\s+አየር"
)
GARMENT = re.compile(
    r"(?<![a-z])(?:garments?|clothes|clothing|dresses|dress|gowns?|suits?|jackets?|coats?|uniforms?|laundry)(?![a-z])"
    r"|ልብስ|ልብሶ|ቀሚስ|ኮት|ሱፍ"
)
DRY_CLEANING = re.compile(r"(?<![a-z])dry\s*clean\w*|ደረቅ\s+ጽዳት|በደረቅ\s+(?:እጥበት|ማጽዳት)")
CLEANING = re.compile(r"\b(?:clean\w*|wash\w*|remove\s+stain\w*)\b|ጽዳት|ጽዱ|ጸዳ|ማጠብ|እጥበት")
HOUSE_CLEANING = re.compile(
    r"\b(?:house|home|apartment|kitchen|bathroom|floor|carpet|sofa|upholstery|curtain|washer|machine)\w*\b"
    r"|ቤት|ሳሎን|ኩሽና|ወለል|ምንጣፍ|ማሽን|ማጠቢያ"
)
CLAUSE_BREAK = re.compile(
    r"[;፤።!?]+|(?<=[.!?])\s+|(?:,\s*|\s+)(?:and(?:\s+also)?|also|plus|separately"
    r"|እና|እንዲሁም|በተጨማሪ|በተለይ)(?=\s|$)",
    re.IGNORECASE,
)
NEGATED = re.compile(r"^(?:not|no need|don't need|do not need|skip|አያስፈልግም)(?:\s|$)")
ROOF = re.compile(r"\b(?:roof|ceiling|skylight)\b|ጣሪያ")
RAIN = re.compile(r"\b(?:rain\w*|storm\w*)\b|ዝናብ")
WATER_FIXTURE = re.compile(r"\b(?:pipe\w*|tap\w*|valve\w*|faucet\w*|tank\w*|drain\w*)\b|ቧንቧ|ቱቦ|ቫልቭ|ታንክ|ፍሳሽ")


def explicitly_outside(text, label):
    # Require the out-of-domain object and a related service cue.
    if label == "01" and ROOF.search(text) and RAIN.search(text) and not WATER_FIXTURE.search(text):
        return True
    if label == "07" and VEHICLE.search(text) and COOLING.search(text):
        return True
    if label in ("03", "06") and GARMENT.search(text):
        return bool(DRY_CLEANING.search(text) or (CLEANING.search(text) and not HOUSE_CLEANING.search(text)))
    return False


def boundary_rejections(model, descriptions, labels, policy, normalize):
    rejected = np.zeros(len(descriptions), dtype=bool)
    owners, fragments = [], []
    for index, (text, label) in enumerate(zip(descriptions, labels)):
        parts = [normalize(part) for part in CLAUSE_BREAK.split(text, maxsplit=12)]
        parts = [part for part in parts if part and not NEGATED.match(part)]
        if any(explicitly_outside(part, label) for part in parts):
            rejected[index] = True
            continue
        parts = [part for part in parts if len(part.split()) >= 3]
        if len(parts) >= 2:
            owners.extend([index] * len(parts))
            fragments.extend(parts)
    if not fragments:
        return rejected

    probabilities = model.predict_proba(fragments)
    first = probabilities.argmax(axis=1)
    strongest = probabilities[np.arange(len(first)), first]
    second = np.partition(probabilities, -2, axis=1)[:, -2]
    first_labels = model.classes_[first]
    confident = (strongest >= policy["clauseScore"]) & (strongest - second >= policy["clauseMargin"])
    seen = {}
    for index, part, label, has_evidence in zip(owners, fragments, first_labels, confident):
        if not has_evidence or label == "none" or explicitly_outside(part, label):
            continue
        if seen.setdefault(index, label) != label:
            rejected[index] = True
    return rejected
