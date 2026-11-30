"""Tests for score.py: the WER every decision in ADR 0002 rests on."""
import unittest
from score import norm, wer


class ScoreTest(unittest.TestCase):
    def test_norm_folds_case_accents_and_punctuation(self):
        self.assertEqual(norm("¿Está Clara? Sí, 1147."), ["esta", "clara", "si", "1147"])

    def test_identical_is_zero(self):
        self.assertEqual(wer(["a", "b"], ["a", "b"])[0], 0.0)

    def test_counts_substitution_deletion_insertion(self):
        rate, s, d, i = wer(["a", "b", "c", "d"], ["a", "x", "c", "d", "e"])
        self.assertEqual((s, d, i), (1, 0, 1))
        self.assertAlmostEqual(rate, 0.5)
        rate, s, d, i = wer(["a", "b", "c"], ["a", "c"])
        self.assertEqual((s, d, i), (0, 1, 0))

    def test_empty_hypothesis_is_all_deletions(self):
        self.assertEqual(wer(["a", "b"], []), (1.0, 0, 2, 0))


if __name__ == "__main__":
    unittest.main()
