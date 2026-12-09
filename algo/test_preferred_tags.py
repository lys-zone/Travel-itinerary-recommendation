"""V4-06 标签召回回归：景点软加权、硬过滤与降级。"""
import unittest
from types import SimpleNamespace

import numpy as np
import pandas as pd

from recall import recall


class PreferredTagsTest(unittest.TestCase):
    def setUp(self):
        self.poi = pd.DataFrame([
            {"id": 1, "name": "湖景公园", "category_l1": "风景名胜", "category_l2": "公园", "category_l3": "公园",
             "group_key": "1", "adname": "西湖区", "lng": 120.15, "lat": 30.28, "rating_filled": 4.0, "rating": 4.0, "avg_cost": 0.0},
            {"id": 2, "name": "博物馆", "category_l1": "科教文化服务", "category_l2": "博物馆", "category_l3": "博物馆",
             "group_key": "2", "adname": "西湖区", "lng": 120.15, "lat": 30.28, "rating_filled": 5.0, "rating": 5.0, "avg_cost": 0.0},
            {"id": 3, "name": "另一公园", "category_l1": "风景名胜", "category_l2": "公园", "category_l3": "公园",
             "group_key": "3", "adname": "西湖区", "lng": 120.16, "lat": 30.28, "rating_filled": 4.0, "rating": 4.0, "avg_cost": 0.0},
        ])
        self.store = SimpleNamespace(
            poi=self.poi, tags={1: ["湖泊河流"], 2: ["湖泊河流"], 3: []},
            tourism_mask=np.ones(3, dtype=bool), cost_estimate=np.zeros(3), stay_estimate=np.full(3, 60),
            tag_flags={},
        )
        self.store.popularity_series = lambda: (np.ones(3), np.ones(3))
        self.store.open_status = lambda: (np.ones(3, dtype=bool), np.zeros(3, dtype=bool))

    def run_recall(self, **kwargs):
        return recall(self.store, 120.15, 30.28, limit=3, diversity_ratio=1.0, **kwargs)

    def test_preference_boosts_matching_sight_only(self):
        result = self.run_recall(preferred_tags=["湖泊河流"])
        candidates = {c["poi_id"]: c for c in result["candidates"]}
        self.assertGreater(candidates[1]["routes"]["preference"], 0)
        self.assertEqual(0, candidates[2]["routes"]["preference"])
        self.assertEqual(0, candidates[3]["routes"]["preference"])  # 非同类的标签命中不加分

    def test_strict_filter_keeps_food_and_drops_unmatched_sight(self):
        result = self.run_recall(preferred_tags=["湖泊河流"], strict_tag_filter=True)
        ids = [c["poi_id"] for c in result["candidates"]]
        self.assertIn(1, ids)
        self.assertIn(2, ids)
        self.assertNotIn(3, ids)
        self.assertFalse(result["route_stats"]["strict_tag_relaxed"])

    def test_strict_filter_keeps_non_sights_when_no_sight_matches(self):
        self.store.tags = {}
        result = self.run_recall(preferred_tags=["湖泊河流"], strict_tag_filter=True)
        self.assertEqual([2], [c["poi_id"] for c in result["candidates"]])
        self.assertFalse(result["route_stats"]["strict_tag_relaxed"])

    def test_strict_filter_relaxes_when_all_candidates_are_unmatched_sights(self):
        self.poi["category_l1"] = "风景名胜"
        self.store.tags = {}
        result = self.run_recall(preferred_tags=["湖泊河流"], strict_tag_filter=True)
        self.assertEqual(3, len(result["candidates"]))
        self.assertTrue(result["route_stats"]["strict_tag_relaxed"])

    def test_no_preference_keeps_existing_routes(self):
        result = self.run_recall()
        self.assertNotIn("preference", result["route_stats"]["active_routes"])

    def test_avoid_tags_drop_matching_sight(self):
        self.store.tags = {1: ["名山丘陵"], 3: ["湖泊河流"]}
        result = self.run_recall(avoid_tags=["名山丘陵"])
        ids = [c["poi_id"] for c in result["candidates"]]
        self.assertNotIn(1, ids)
        self.assertIn(2, ids)
        self.assertIn(3, ids)
        self.assertFalse(result["route_stats"]["avoid_relaxed"])
        self.assertEqual(["名山丘陵"], result["route_stats"]["avoid_tags"])

    def test_avoid_tags_relax_when_all_sights_avoided(self):
        self.poi["category_l1"] = "风景名胜"
        self.store.tags = {1: ["名山丘陵"], 2: ["名山丘陵"], 3: ["名山丘陵"]}
        result = self.run_recall(avoid_tags=["名山丘陵"])
        self.assertEqual(3, len(result["candidates"]))
        self.assertTrue(result["route_stats"]["avoid_relaxed"])


if __name__ == "__main__":
    unittest.main()
