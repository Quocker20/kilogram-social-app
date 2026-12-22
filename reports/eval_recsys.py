"""Offline hold-out check of the SVD model on the current database (80/20 split per user).

Run with AI_DATABASE_URL set, from the repository root:  python reports/eval_recsys.py
"""
import os
import sys

import numpy as np

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "ai-service"))
import ml_pipeline  # noqa: E402

K = 10
rng = np.random.default_rng(42)
df = ml_pipeline.load_data(ml_pipeline.engine)
test_mask = np.zeros(len(df), dtype=bool)
for _, rows in df.groupby("user_id").indices.items():
    if len(rows) >= 5:
        test_mask[rng.choice(rows, size=max(1, len(rows) // 5), replace=False)] = True
train, test = df[~test_mask], df[test_mask]
model = ml_pipeline._build_model(train)
posts = np.array(sorted(model["post_index"], key=model["post_index"].get))
popularity = train.groupby("post_id").size().reindex(posts).to_numpy(dtype=float)
seen = train.groupby("user_id")["post_id"].apply(set).to_dict()
truth = test.groupby("user_id")["post_id"].apply(set).to_dict()

results = {"SVD": [], "Popularity": [], "Random": []}
for user, wanted in truth.items():
    scores = {
        "SVD": model["item_factors"].T @ model["user_factors"][model["user_index"][user]],
        "Popularity": popularity,
        "Random": rng.random(len(posts)),
    }
    for name, score in scores.items():
        ranked = [p for p in posts[np.argsort(-score, kind="stable")] if p not in seen[user]][:K]
        hits = len(wanted.intersection(ranked))
        results[name].append((hits / K, hits / len(wanted), 1.0 if hits else 0.0))

print(f"pairs={len(df)} users={df.user_id.nunique()} posts={df.post_id.nunique()} "
      f"train={len(train)} test={len(test)} evaluated_users={len(truth)}")
for name, rows in results.items():
    precision, recall, hit = np.mean(rows, axis=0)
    print(f"{name:<11} precision@{K}={precision:.3f} recall@{K}={recall:.3f} hit_rate@{K}={hit:.3f}")
