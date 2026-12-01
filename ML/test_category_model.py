import unittest

from category_model import CategorySuggester

PLUMBING_ID = "10000000-0000-4000-8000-000000000001"
ELECTRICAL_ID = "10000000-0000-4000-8000-000000000002"


class CategorySuggesterTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.suggester = CategorySuggester()

    def test_short_customer_descriptions_in_english_and_amharic(self):
        cases = (
            ("My kitchen is leaking", "Plumbing"),
            ("My house light doesn't work", "Electrical"),
            ("My house is so dirty", "House Cleaning"),
            ("My door is broken and I want someone to fix the key", "Carpentry"),
            ("I need my wood table chair to stand straight and I need someone with bread wood skill to fix it", "Carpentry"),
            ("ኩሽናዬ ውሃ ያፈሳል", "Plumbing"),
            ("የቤቴ መብራት አይሰራም", "Electrical"),
            ("ቤቴ በጣም ቆሽሿል", "House Cleaning"),
            ("ቤት በሬ ተሰብሮ ቁልፌ አይሰራም", "Carpentry"),
            ("የእንጨት ወንበሬ ይወዛወዛል", "Carpentry"),
        )
        for description, expected in cases:
            with self.subTest(description=description):
                result = self.suggester.suggest(description)
                self.assertEqual(result["status"], "suggested")
                self.assertEqual(result["name"]["en"], expected)

    def test_similar_requests_outside_catalog_still_abstain(self):
        for description in (
            "My house has a leak in the roof when it rains",
            "Please copy a spare key",
            "የመኪናዬ ኤሲ አይሰራም",
        ):
            with self.subTest(description=description):
                self.assertEqual(self.suggester.suggest(description)["status"], "no_suggestion")

    def test_suggests_catalog_uuid_in_english_and_amharic(self):
        for description in (
            "Water is dripping from the pipe under my kitchen sink",
            "ከሲንኩ በታች ባለው የውሃ ቧንቧ ላይ ውሃ ይፈሳል",
        ):
            with self.subTest(description=description):
                result = self.suggester.suggest(description, {PLUMBING_ID})
                self.assertEqual(result["status"], "suggested")
                self.assertEqual(result["categoryId"], PLUMBING_ID)
                self.assertTrue(result["advisory"])

    def test_unclear_request_returns_fallback(self):
        result = self.suggester.suggest("Can somebody come this afternoon please")
        self.assertEqual(result["status"], "no_suggestion")
        self.assertNotIn("categoryId", result)

    def test_clear_catalog_boundaries_return_fallback(self):
        for description in (
            "የtaxi aircon ቀዝቃዛ አየር አያስገባም",
            "School uniform ላይ እድፍ አለ ለdry cleaning ልላክ",
            "የTV bracket ይገጠምልኝ፤ በተጨማሪ የሻወሩን drain ፍሳሽ ይክፈቱ",
        ):
            with self.subTest(description=description):
                self.assertEqual(self.suggester.suggest(description)["status"], "no_suggestion")

    def test_related_tasks_and_appliance_descriptions_still_get_suggestions(self):
        examples = {
            "A cleaner should vacuum the rugs and scrub the sticky living room floor": "003",
            "የውሃ ማሞቂያውን ብከፍትም የሻወሩ ውሃ ሙቀት የለውም": "006",
            "My clothes are still soaked because the washing machine stops before the final spin": "006",
        }
        for description, suffix in examples.items():
            with self.subTest(description=description):
                result = self.suggester.suggest(description)
                self.assertEqual(result["status"], "suggested")
                self.assertEqual(result["categoryId"], "10000000-0000-4000-8000-000000000" + suffix)

    def test_inactive_winner_is_not_replaced_with_another_category(self):
        description = "Water is dripping from the pipe under my kitchen sink"
        for active_ids in (set(), {ELECTRICAL_ID}):
            with self.subTest(active_ids=active_ids):
                result = self.suggester.suggest(description, active_ids)
                self.assertEqual(result["reason"], "category_unavailable")
                self.assertNotIn("categoryId", result)

    def test_empty_numeric_and_overlong_inputs_return_fallback(self):
        for description in (None, " ", "123456", "water " * 1000):
            with self.subTest(description_length=len(description or "")):
                result = self.suggester.suggest(description)
                self.assertEqual(result["status"], "no_suggestion")
