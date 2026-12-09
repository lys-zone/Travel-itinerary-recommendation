"""ALNS 求解行程规划（TD-45）。

在 planner 的初始解（聚类 + 最便宜插入）之上做自适应大邻域搜索：

    破坏（4 个）：随机移除 / 最差收益移除 / 相关性移除 / 整天清空
    修复（3 个）：贪心插入 / regret-2 插入 / 密度优先插入
    接受准则：模拟退火
    算子选择：轮盘赌 + 分段奖励

目标函数（在 planner 基础上加入时间利用率项）：
    f = Σ score − 0.01·Σ travel_min − 0.002·Σ cost + 1.5·利用率
利用率 = 有效游玩时长 / 可用时间，用来惩罚"下午三点就结束"的空行程。

说明：搜索期间每天起点固定（首日用户位置，之后用初始解的酒店），住宿在输出阶段
重新计算；这是为避免"住宿随序列变化"导致目标函数抖动，代价是次日首段交通有小误差。
"""

from __future__ import annotations

import math
import random
import time
from dataclasses import dataclass
from datetime import timedelta

from features import FeatureStore
from geo import haversine_m
from planner import (DAY_L3_CAP, DayPlan, PlanParams, Planner, Stop)

# 搜索参数
ITERATIONS = 400
K_RATIO = 0.25            # 每次破坏移除的比例
T0_RATIO = 0.05           # 初始温度 = 0.05 × 初始目标值
COOLING = 0.995
REACTION = 0.3            # 算子权重更新平滑系数
RESTART_AFTER = 60        # 连续无改进的迭代数，触发升温重启
# 局部搜索只在输出前执行一次：迭代内执行会扰动搜索路径，实测收益不稳定
LOCAL_SEARCH_ENABLED = True
# 时间预算（秒）：行程越长单次迭代越贵，用时间上限兜底，保证接口不超时
TIME_LIMIT_SEC = 12.0
SCORE_BEST, SCORE_IMPROVE, SCORE_ACCEPT = 3.0, 2.0, 1.0


@dataclass
class Solution:
    seqs: list[list[Stop]]
    plans: list[DayPlan]
    score: float = 0.0
    travel: int = 0
    cost: float = 0.0
    lodging: float = 0.0
    util: float = 0.0
    objective: float = 0.0

    def copy(self) -> "Solution":
        return Solution(
            seqs=[list(s) for s in self.seqs],
            plans=list(self.plans),
            score=self.score, travel=self.travel, cost=self.cost,
            lodging=self.lodging, util=self.util, objective=self.objective,
        )


class ALNS:
    def __init__(self, store: FeatureStore, params: PlanParams,
                 iterations: int = ITERATIONS, seed: int = 42,
                 time_limit: float | None = TIME_LIMIT_SEC) -> None:
        self.store = store
        self.params = params
        self.planner = Planner(store, params)
        self.iterations = iterations
        self.time_limit = time_limit
        self.rng = random.Random(seed)
        self.days = params.days
        self.window = self.planner.day_end - self.planner.day_start
        self.max_pois = self.planner.max_pois
        self.nights = self.planner.nights

        self.weekdays = [
            (self.planner.start_date + timedelta(days=d)).isoweekday() - 1
            for d in range(self.days)
        ]
        self.pool = self.planner.build_pool()
        self.lodging = self.planner.lodging_pool()
        self.lodging_floor = min((s.cost for s in self.lodging), default=0.0)
        # 指定晚用真实房价预留；自动晚先按候选池最低价预留
        self.lodging_costs = self.planner._lodging_costs([], self.lodging_floor)

    # ------------------------------------------------------------------
    def _budget_cap(self, day_index: int) -> float:
        if day_index < self.nights and day_index < len(self.lodging_costs):
            cost = self.lodging_costs[day_index]
            if cost > 0:
                return max(self.planner.daily_budget * 0.4,
                           self.planner.daily_budget - cost - 50.0)
        return self.planner.daily_budget

    def _initial(self) -> Solution:
        """与 planner 的贪心初始解一致：分簇 → 逐天最便宜插入 → 当晚住宿定次日起点。"""
        buckets = self.planner._split_days(self.pool)
        self.planner._balance_meals(buckets)
        seqs: list[list[Stop]] = []
        plans: list[DayPlan] = []
        starts: list[tuple[int, float, float]] = []
        prev_hotel: Stop | None = None
        used: set[int] = set()
        for d in range(self.days):
            start = ((prev_hotel.poi_id, prev_hotel.lng, prev_hotel.lat)
                     if prev_hotel else (0, self.params.start_lng, self.params.start_lat))
            starts.append(start)
            plan, seq = self.planner._plan_day(buckets[d], self.weekdays[d], start,
                                               self._budget_cap(d))
            plan.day_index = d + 1
            plan.weekday = self.weekdays[d]
            seqs.append(seq)
            plans.append(plan)
            if d < self.nights:
                fixed = self.planner._fixed_hotels[d] if d < len(self.planner._fixed_hotels) else None
                hotel = fixed or self.planner._lodging_for_day(
                    plan, prev_hotel, self.lodging, used)
                if hotel is not None:
                    used.add(hotel.poi_id)
                prev_hotel = hotel
        self.starts = starts
        # 必去点跨天补救（与 planner.run 一致），避免初始解就缺必去点
        if self.planner._must_stops:
            self.planner._rescue_must_visit(plans, seqs, starts, self.lodging_costs)
        sol = self.evaluate(seqs)
        if sol is None:
            raise RuntimeError("初始解不可行，请检查候选池与预算")
        return sol

    # ------------------------------------------------------------------
    def evaluate(self, seqs: list[list[Stop]]) -> Solution | None:
        plans: list[DayPlan] = []
        score = travel = stay = 0
        cost = 0.0
        for d, seq in enumerate(seqs):
            plan = self.planner._schedule(seq, self.weekdays[d], self.starts[d],
                                          self._budget_cap(d))
            if plan is None:
                return None
            plans.append(plan)
            score += plan.score
            travel += plan.travel_minutes
            cost += plan.cost
            stay += sum(x["stay_minutes"] for x in plan.items)
        util = stay / (self.window * self.days) if self.window > 0 else 0.0
        # 住宿代价：让搜索感知"末点离酒店多远、换酒店要不要搬行李"（TD-48 联合优化）
        lodging_cost = 0.0
        if self.nights > 0 and self.lodging:
            user_start = (0, self.params.start_lng, self.params.start_lat)
            ends = [(plans[d].end_point or user_start)
                    for d in range(min(self.nights, len(plans)))]
            _, lodging_cost = self.planner._select_lodging_dp(
                ends, self.nights, self.lodging, self.planner._fixed_hotels)
        obj = (score - self.params.travel_penalty_per_min * travel
               - self.params.cost_penalty_per_yuan * (cost + lodging_cost)
               + self.params.util_weight * util)
        return Solution(seqs=seqs, plans=plans, score=score, travel=travel,
                        cost=cost, lodging=lodging_cost, util=util, objective=obj)

    # ------------------------------------------------------------------
    # 破坏算子
    # ------------------------------------------------------------------
    def _all_stops(self, seqs: list[list[Stop]]) -> list[tuple[int, int]]:
        return [(d, i) for d, seq in enumerate(seqs) for i in range(len(seq))]

    def _remove(self, seqs: list[list[Stop]], picks: list[tuple[int, int]]) -> list[Stop]:
        removed = []
        for d, i in sorted(picks, reverse=True):
            # 必去点是硬约束，任何破坏算子都不能移除
            if seqs[d][i].must_visit:
                continue
            removed.append(seqs[d].pop(i))
        return removed

    def _destroy_random(self, seqs, k):
        cells = self._all_stops(seqs)
        k = min(k, len(cells))
        return self._remove(seqs, self.rng.sample(cells, k))

    def _destroy_worst(self, seqs, k):
        """收益/耗时比最低的点：占时间、贡献低。"""
        scored = []
        for d, seq in enumerate(seqs):
            plan = self.sol.plans[d]
            for i, s in enumerate(seq):
                item = plan.items[i]
                burden = s.stay + int(item["travel_minutes"]) + 1
                scored.append((s.score / burden, d, i))
        scored.sort()
        picks = [(d, i) for _, d, i in scored[:k]]
        return self._remove(seqs, picks)

    def _destroy_related(self, seqs, k):
        """与随机种子点越近、类别越接近，越容易被一起移除。"""
        cells = self._all_stops(seqs)
        if not cells:
            return []
        d0, i0 = self.rng.choice(cells)
        seed = seqs[d0][i0]
        ranked = []
        for d, seq in enumerate(seqs):
            for i, s in enumerate(seq):
                dist = float(haversine_m(seed.lng, seed.lat, s.lng, s.lat)) / 1000.0
                same = 0.0 if s.category_l1 == seed.category_l1 else 2.0
                ranked.append((dist + same, d, i))
        ranked.sort()
        return self._remove(seqs, [(d, i) for _, d, i in ranked[:k]])

    def _destroy_day(self, seqs, k):
        """整日打散：跳出"每天各玩一片"的局部结构。"""
        d = self.rng.randrange(len(seqs))
        picks = [(d, i) for i in range(len(seqs[d]))]
        return self._remove(seqs, picks)

    # ------------------------------------------------------------------
    # 修复算子
    # ------------------------------------------------------------------
    def _insert_best_day(self, seqs: list[list[Stop]], plans: list[DayPlan],
                         s: Stop) -> bool:
        """把 s 插到所有天的最佳位置，选目标增量最大的天。"""
        # 同一 POI 在一次行程中至多出现一次：重复点位会虚增收益，且行程不合逻辑
        if any(x.poi_id == s.poi_id for seq in seqs for x in seq):
            return False
        # 按天锁定的必去点只能插回指定那天
        pinned = self.planner._must_day.get(s.poi_id)
        if pinned is not None:
            if not 1 <= pinned <= len(seqs):
                return False
            day_candidates = [pinned - 1]
        else:
            day_candidates = list(range(len(seqs)))
        best = None
        for d in day_candidates:
            if s.item_type != "meal" and not s.must_visit:
                if sum(1 for x in seqs[d] if x.item_type != "meal") >= self.max_pois:
                    continue
                cap = DAY_L3_CAP.get(s.category_l3)
                if cap is not None and sum(1 for x in seqs[d]
                                           if x.category_l3 == s.category_l3) >= cap:
                    continue
            got = self.planner._best_insertion(seqs[d], s, self.weekdays[d],
                                               self.starts[d], plans[d],
                                               self._budget_cap(d))
            if got is None:
                continue
            plan, seq = got
            delta = (plan.score - plans[d].score
                     - self.params.travel_penalty_per_min
                     * (plan.travel_minutes - plans[d].travel_minutes)
                     - self.params.cost_penalty_per_yuan * (plan.cost - plans[d].cost))
            if best is None or delta > best[0]:
                best = (delta, d, plan, seq)
        if best is None:
            return False
        _, d, plan, seq = best
        seqs[d] = seq
        plans[d] = plan
        return True

    def _repair_greedy(self, seqs, plans, removed):
        for s in sorted(removed, key=lambda x: -x.score):
            self._insert_best_day(seqs, plans, s)

    def _repair_density(self, seqs, plans, removed):
        """收益 / (停留 + 平均交通) 优先，避免高分远点先占位。"""
        for s in sorted(removed, key=lambda x: -(x.score / (x.stay + 20))):
            self._insert_best_day(seqs, plans, s)

    def _repair_regret(self, seqs, plans, removed):
        """regret-2：先插"除了最好位置，其他位置明显更差"的点。"""
        pending = list(removed)
        while pending:
            best_pick = None
            for s in pending:
                gains = []
                for d in range(len(seqs)):
                    if s.item_type != "meal":
                        if sum(1 for x in seqs[d] if x.item_type != "meal") >= self.max_pois:
                            continue
                    got = self.planner._best_insertion(seqs[d], s, self.weekdays[d],
                                                       self.starts[d], plans[d],
                                                       self._budget_cap(d))
                    if got is None:
                        continue
                    plan, _ = got
                    gains.append(plan.score - plans[d].score
                                 - self.params.travel_penalty_per_min
                                 * (plan.travel_minutes - plans[d].travel_minutes))
                if not gains:
                    continue
                gains.sort(reverse=True)
                regret = gains[0] - (gains[1] if len(gains) > 1 else 0.0)
                if best_pick is None or regret > best_pick[0]:
                    best_pick = (regret, s)
            if best_pick is None:
                break
            s = best_pick[1]
            if not self._insert_best_day(seqs, plans, s):
                break
            pending.remove(s)

    def _swap_in(self, seqs: list[list[Stop]], plans: list[DayPlan], s: Stop) -> bool:
        """插不进时尝试"替换当天更差的点"：只有当目标（收益−交通−花费）上升才接受。

        替换是 swap 修复的核心——初始解按天聚类后，某些天高分点扎堆、某些天凑数，
        不允许替换就永远无法把高分点调到有空位的那天之外。
        """
        if s.item_type == "meal":
            return False
        pinned = self.planner._must_day.get(s.poi_id)
        if pinned is not None:
            if not 1 <= pinned <= len(seqs):
                return False
            day_candidates = [pinned - 1]
        else:
            day_candidates = list(range(len(seqs)))
        best = None
        for d in day_candidates:
            seq = seqs[d]
            base = plans[d]
            base_obj = (base.score
                        - self.params.travel_penalty_per_min * base.travel_minutes
                        - self.params.cost_penalty_per_yuan * base.cost)
            for i, victim in enumerate(seq):
                if victim.item_type == "meal" or victim.score >= s.score:
                    continue
                # 必去点和候选中的必去点都不参与替换
                if victim.must_visit or s.must_visit:
                    continue
                # 替换后同 l3 的数量不能超限
                if victim.category_l3 != s.category_l3:
                    cap = DAY_L3_CAP.get(s.category_l3)
                    if cap is not None and sum(
                            1 for x in seq if x.category_l3 == s.category_l3) >= cap:
                        continue
                cand = seq[:i] + seq[i + 1:]
                base_wo = self.planner._schedule(cand, self.weekdays[d],
                                                 self.starts[d], self._budget_cap(d))
                if base_wo is None:
                    continue
                got = self.planner._best_insertion(cand, s, self.weekdays[d],
                                                   self.starts[d], base_wo,
                                                   self._budget_cap(d))
                if got is None:
                    continue
                new_plan, new_seq = got
                new_obj = (new_plan.score
                           - self.params.travel_penalty_per_min * new_plan.travel_minutes
                           - self.params.cost_penalty_per_yuan * new_plan.cost)
                delta = new_obj - base_obj
                if delta > 1e-9 and (best is None or delta > best[0]):
                    best = (delta, d, new_plan, new_seq)
        if best is None:
            return False
        _, d, plan, seq = best
        seqs[d] = seq
        plans[d] = plan
        return True

    def _repair_swap(self, seqs, plans, removed):
        """先把被移除的点插回；插不进的，从"候选池里还没用上的高分点"中尝试替换。"""
        used = {x.poi_id for seq in seqs for x in seq}
        # 被移除的点还在候选池里：先排除，避免"插回后又当成新点再插一次"
        removed_ids = {s.poi_id for s in removed}
        extras = [s for s in self.pool
                  if s.poi_id not in used and s.poi_id not in removed_ids]
        extras.sort(key=lambda x: -x.score)
        candidates = sorted(removed, key=lambda x: -x.score) + extras[:6]
        for s in candidates:
            if self._insert_best_day(seqs, plans, s):
                continue
            self._swap_in(seqs, plans, s)

    def _ensure_meals(self, seqs, plans):
        """每天至少一顿饭：修复阶段若某天没有餐饮，就近补一个（不与其它天重复）。"""
        for d, seq in enumerate(seqs):
            if any(x.item_type == "meal" for x in seq):
                continue
            used = {x.poi_id for s in seqs for x in s}
            candidates = [s for s in self.pool
                          if s.item_type == "meal" and s.poi_id not in used]
            candidates.sort(key=lambda s: float(
                haversine_m(self.starts[d][1], self.starts[d][2], s.lng, s.lat)))
            for s in candidates:
                got = self.planner._best_insertion(seqs[d], s, self.weekdays[d],
                                                   self.starts[d], plans[d],
                                                   self._budget_cap(d))
                if got:
                    plans[d], seqs[d] = got
                    break

    # ------------------------------------------------------------------
    # 局部搜索：单日内 2-opt / or-opt
    # ------------------------------------------------------------------
    def _improve_day(self, seq: list[Stop], d: int) -> tuple[list[Stop], DayPlan] | None:
        """在一天内交换边或移动单点，只接受"交通时间下降且整天仍可行"的改动。

        只优化交通：点数与收益不变，所以目标变化 = −0.01 × Δ交通 ≥ 0。
        """
        if len(seq) < 3:
            return None
        wd, start, cap = self.weekdays[d], self.starts[d], self._budget_cap(d)
        plan = self.planner._schedule(seq, wd, start, cap)
        if plan is None:
            return None
        improved = False

        # 2-opt：反转子序列
        for i in range(len(seq) - 1):
            for j in range(i + 1, len(seq)):
                cand = seq[:i] + list(reversed(seq[i:j + 1])) + seq[j + 1:]
                p2 = self.planner._schedule(cand, wd, start, cap)
                if p2 is not None and p2.travel_minutes < plan.travel_minutes:
                    seq, plan = cand, p2
                    improved = True

        # or-opt：把单个点挪到别的位置
        for i in range(len(seq)):
            for j in range(len(seq)):
                if i == j:
                    continue
                cand = list(seq)
                cand.insert(j, cand.pop(i))
                p2 = self.planner._schedule(cand, wd, start, cap)
                if p2 is not None and p2.travel_minutes < plan.travel_minutes:
                    seq, plan = cand, p2
                    improved = True
        return (seq, plan) if improved else None

    def _local_search(self, sol: Solution) -> Solution | None:
        """对每天做局部优化，返回改进后的解；没有任何改进时返回 None。"""
        seqs = [list(s) for s in sol.seqs]
        plans = list(sol.plans)
        changed = False
        for d in range(len(seqs)):
            got = self._improve_day(seqs[d], d)
            if got is not None:
                seqs[d], plans[d] = got
                changed = True
        if not changed:
            return None
        return self.evaluate(seqs)

    # ------------------------------------------------------------------
    def solve(self) -> dict:
        t0 = time.time()
        init = self._initial()
        self.sol = init
        best = init.copy()
        cur = init.copy()
        temperature = max(1e-6, T0_RATIO * abs(init.objective))
        t_restart = temperature * 0.5
        no_improve = 0

        destroy_ops = ["random", "worst", "related", "day"]
        repair_ops = ["greedy", "density", "regret", "swap"]
        d_w = {k: 1.0 for k in destroy_ops}
        r_w = {k: 1.0 for k in repair_ops}
        d_use = {k: 0 for k in destroy_ops}
        r_use = {k: 0 for k in repair_ops}

        def roulette(weights: dict[str, float]) -> str:
            total = sum(weights.values())
            r = self.rng.random() * total
            acc = 0.0
            for k, w in weights.items():
                acc += w
                if r <= acc:
                    return k
            return list(weights)[-1]

        stopped_early = False
        it = -1
        for it in range(self.iterations):
            # 时间预算兜底：15 天 400 轮实测约 8 秒，但会受机器负载、
            # 行程密度和候选池大小影响，时间上限保证接口始终能返回
            if self.time_limit is not None and time.time() - t0 > self.time_limit:
                stopped_early = True
                break
            cand = cur.copy()
            n_stops = sum(len(s) for s in cand.seqs)
            k = max(1, int(round(K_RATIO * n_stops))) if n_stops else 1

            d_op = roulette(d_w)
            r_op = roulette(r_w)
            d_use[d_op] += 1
            r_use[r_op] += 1

            self.sol = cand
            if d_op == "random":
                removed = self._destroy_random(cand.seqs, k)
            elif d_op == "worst":
                removed = self._destroy_worst(cand.seqs, k)
            elif d_op == "related":
                removed = self._destroy_related(cand.seqs, k)
            else:
                removed = self._destroy_day(cand.seqs, k)

            # 破坏后先重算被改动天的排程，作为修复的基线
            for d in range(len(cand.seqs)):
                plan = self.planner._schedule(cand.seqs[d], self.weekdays[d],
                                              self.starts[d], self._budget_cap(d))
                if plan is None:
                    cand.plans = []
                    break
                cand.plans[d] = plan
            if not cand.plans:
                continue
            if not removed:
                continue

            if r_op == "greedy":
                self._repair_greedy(cand.seqs, cand.plans, removed)
            elif r_op == "density":
                self._repair_density(cand.seqs, cand.plans, removed)
            elif r_op == "regret":
                self._repair_regret(cand.seqs, cand.plans, removed)
            else:
                self._repair_swap(cand.seqs, cand.plans, removed)
            self._ensure_meals(cand.seqs, cand.plans)

            new_sol = self.evaluate(cand.seqs)
            if new_sol is None:
                continue

            gain = new_sol.objective - cur.objective
            accepted = gain >= 0 or self.rng.random() < math.exp(gain / temperature)
            if accepted:
                cur = new_sol
                reward = SCORE_ACCEPT
                if new_sol.objective > best.objective:
                    best = new_sol.copy()
                    reward = SCORE_BEST
                    no_improve = 0
                elif gain > 0:
                    reward = SCORE_IMPROVE
                    no_improve += 1
                else:
                    no_improve += 1
                d_w[d_op] = (1 - REACTION) * d_w[d_op] + REACTION * reward
                r_w[r_op] = (1 - REACTION) * r_w[r_op] + REACTION * reward
            else:
                no_improve += 1
            # 长时间无改进则升温，帮助跳出局部最优
            if no_improve >= RESTART_AFTER:
                temperature = max(temperature, t_restart)
                no_improve = 0
            temperature *= COOLING
            if temperature < 1e-9:
                temperature = 1e-9

        # 输出前对最优解做一次局部优化：只压缩交通，不改变点位集合
        if LOCAL_SEARCH_ENABLED:
            polished = self._local_search(best)
            if polished is not None:
                best = polished

        # 输出：先用搜索时的固定起点重排（与 evaluate 口径一致），
        # 再按住宿结果修正次日起点；若重排不可行则保留原计划。
        days: list[DayPlan] = []
        for d, seq in enumerate(best.seqs):
            plan = self.planner._schedule(seq, self.weekdays[d], self.starts[d],
                                          self._budget_cap(d))
            if plan is None:
                plan = DayPlan(day_index=d + 1, weekday=self.weekdays[d])
            plan.day_index = d + 1
            plan.weekday = self.weekdays[d]
            days.append(plan)

        # 住宿用 DP 全局选择（TD-48）：房价 + 到店交通 + 换店惩罚
        hotels: list[Stop | None] = []
        if self.nights > 0:
            user_start = (0, self.params.start_lng, self.params.start_lat)
            ends = [(days[d].end_point or user_start)
                    for d in range(min(self.nights, len(days)))]
            hotels, _ = self.planner._select_lodging_dp(
                ends, self.nights, self.lodging, self.planner._fixed_hotels)

        # 按住宿结果修正次日起点；若重排不可行则保留原计划
        for d in range(min(len(hotels), len(days) - 1)):
            hotel = hotels[d]
            if hotel is None:
                continue
            new_start = (hotel.poi_id, hotel.lng, hotel.lat)
            if new_start == self.starts[d + 1]:
                continue
            moved = self.planner._schedule(best.seqs[d + 1], self.weekdays[d + 1],
                                           new_start, self._budget_cap(d + 1))
            if moved is not None:
                moved.day_index = d + 2
                moved.weekday = self.weekdays[d + 1]
                days[d + 1] = moved

        for d in range(len(days)):
            days[d].lodging = hotels[d] if d < len(hotels) else None
        for day in days:
            if day.lodging is not None:
                item = self.planner._lodging_item(day, day.lodging, len(day.items) + 1)
                day.items.append(item)
                day.travel_minutes += item["travel_minutes"]
                day.distance_m += item["travel_distance_m"]
                day.cost += day.lodging.cost + item["travel_cost"]

        out = self.planner._output(days)
        out["alns"] = {
            "iterations": self.iterations,
            "executed": it + 1,
            "time_limit": self.time_limit,
            "stopped_early": stopped_early,
            "seconds": round(time.time() - t0, 2),
            "init_objective": round(init.objective, 3),
            "best_objective": round(best.objective, 3),
            "improve": round(best.objective - init.objective, 3),
            "init_score": round(init.score, 3),
            "best_score": round(best.score, 3),
            "init_util": round(init.util, 3),
            "best_util": round(best.util, 3),
            "destroy_use": d_use,
            "repair_use": r_use,
        }
        return out


def alns_plan(store: FeatureStore, params: PlanParams, iterations: int = ITERATIONS,
              seed: int = 42, restarts: int = 1,
              time_limit: float | None = TIME_LIMIT_SEC) -> dict:
    """ALNS 入口。swap 修复落地后方差已明显收窄，默认单起点即可（约 2-5 秒）。

    需要更稳的结果可显式传 restarts=2，代价是求解时间翻倍。
    长行程（10 天以上）单次迭代更贵，`time_limit` 兜底，避免接口超时。
    """
    if not store.ready():
        store.load()
    runs = max(1, restarts)
    best: dict | None = None
    total = 0.0
    for i in range(runs):
        res = ALNS(store, params, iterations=iterations, seed=seed + i,
                   time_limit=time_limit).solve()
        total += res["alns"]["seconds"]
        if best is None or res["alns"]["best_objective"] > best["alns"]["best_objective"]:
            best = res
    best["alns"]["restarts"] = runs
    best["alns"]["total_seconds"] = round(total, 2)
    return best
