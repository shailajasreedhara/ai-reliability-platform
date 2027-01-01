import unittest
from unittest.mock import patch
from review import review, ask


class Review(unittest.TestCase):
    def setUp(self):
        self.rows = [dict(second=i, visible=True, route="east", requests=80, served=80,
                          cache_ratio=.95, origin_reads=4, p99_ms=70) for i in range(90)]

    def test_cache(self):
        self.assertEqual(review(self.rows)["signals"], [])
        self.rows[35].update(cache_ratio=.4, origin_reads=48, p99_ms=650)
        self.assertEqual(review(self.rows)["signals"], ["LATENCY_OUTLIER", "CACHE_AND_ORIGIN"])

    def test_missing(self):
        self.rows[33]["visible"] = False
        self.assertEqual(review(self.rows)["signals"], ["EVIDENCE_GAP"])
        with self.assertRaises(ValueError):
            review(self.rows[:-1])

    @patch("review.subprocess.run")
    def test_model_payload(self, run):
        self.rows[35].update(note="sensitive", served=0, origin_reads=0)
        run.return_value.stdout = '{"output":{"message":{"content":[{"text":"Check?"}]}}}'
        self.assertEqual(ask(review(self.rows)["signals"], "demo", "model"), "Check?")
        self.assertNotIn("sensitive", str(run.call_args))
