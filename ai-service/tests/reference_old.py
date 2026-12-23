"""Verbatim copies of the pre-optimisation logic, used as oracles in tests."""
import datetime

import numpy as np
import pandas as pd
from sqlalchemy import text

OLD_EXPLORE_SQL = """
    SELECT p.id, p.like_count, p.comment_count, p.created_at
    FROM posts p
    JOIN users u ON p.user_id = u.id
    WHERE u.is_active = True
      AND p.user_id != :user_id
      AND p.user_id NOT IN (
          SELECT following_id FROM follows WHERE follower_id = :user_id
      )
      AND p.id NOT IN (
          SELECT post_id FROM user_interactions
          WHERE user_id = :user_id
          GROUP BY post_id
          HAVING SUM(CASE
              WHEN interaction_type = 'COMMENT' THEN 5
              WHEN interaction_type = 'DELETE_COMMENT' THEN -5
              WHEN interaction_type = 'LIKE' THEN 3
              WHEN interaction_type = 'UNLIKE' THEN -3
              ELSE 0 END) > 0
      )
    ORDER BY p.created_at DESC, p.id DESC
    LIMIT {limit}
"""


class P:
    def __init__(self, r):
        self.id, self.like_count, self.comment_count = r[0], r[1], r[2]
        c = r[3]
        self.created_at = datetime.datetime.fromisoformat(c) if isinstance(c, str) else c


def old_candidates(db, user_id, limit=1000):
    rows = db.execute(text(OLD_EXPLORE_SQL.format(limit=limit)), {"user_id": user_id}).fetchall()
    return [P(r) for r in rows]


def old_scores(raw_rows):
    """raw_rows: list of (user_id, post_id, interaction_type) -> grouped DataFrame (old df.apply logic)."""
    df = pd.DataFrame(raw_rows, columns=["user_id", "post_id", "interaction_type"])

    def get_score(row):
        if row["interaction_type"] == "COMMENT":
            return 5
        elif row["interaction_type"] == "DELETE_COMMENT":
            return -5
        elif row["interaction_type"] == "LIKE":
            return 3
        elif row["interaction_type"] == "UNLIKE":
            return -3
        return 0

    df["score"] = df.apply(get_score, axis=1)
    g = df.groupby(["user_id", "post_id"])["score"].sum().reset_index()
    return g[g["score"] > 0]


def old_get_recommendations(model, calculate_trending_score, min_max_scale, target_user_id, candidates, limit=20):
    candidate_ids = [c.id for c in candidates]
    t = min_max_scale(np.array([calculate_trending_score(c.like_count, c.comment_count, c.created_at) for c in candidates]))
    cf = np.zeros(len(candidates))
    alpha = 0.5
    if model["is_trained"] and target_user_id in model["user_index"]:
        u = model["user_factors"][model["user_index"][target_user_id]]
        raw = np.zeros(len(candidates))
        for i, cid in enumerate(candidate_ids):
            if cid in model["post_index"]:
                raw[i] = np.dot(u, model["item_factors"][:, model["post_index"][cid]])
        cf = min_max_scale(raw)
    else:
        alpha = 1.0
    final = (1 - alpha) * cf + alpha * t
    return [candidate_ids[i] for i in np.argsort(final)[::-1][:limit]]
