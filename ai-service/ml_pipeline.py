import datetime
import logging
import threading

import numpy as np
import pandas as pd
from scipy.sparse import coo_matrix
from sklearn.decomposition import TruncatedSVD
from sqlalchemy import select, func, text, Integer, cast

import models
from database import engine
from scoring import score_case

logger = logging.getLogger("ai-service")

INTERACTION_WINDOW_DAYS = 30

_UNTRAINED = {
    "user_factors": None,
    "item_factors": None,
    "user_index": None,
    "post_index": None,
    "is_trained": False,
}

# In-memory storage for the trained matrices. NEVER mutate this dict: build a new one and
# rebind (single reference assignment is atomic), readers take one snapshot per request.
model_data = dict(_UNTRAINED)

_train_lock = threading.Lock()


def _window_start(db_engine):
    ui = models.UserInteraction
    if db_engine.dialect.name == "mysql":
        # Same semantics as the old raw query (DB clock).
        return ui.created_at >= func.now() - text("INTERVAL %d DAY" % INTERACTION_WINDOW_DAYS)
    cutoff = datetime.datetime.utcnow() - datetime.timedelta(days=INTERACTION_WINDOW_DAYS)
    return ui.created_at >= cutoff


def load_data(db_engine):
    """Net implicit-feedback score per (user, post), aggregated in SQL.

    Equivalent to the old row-wise logic: COMMENT +5, LIKE +3, UNLIKE -3, DELETE_COMMENT -5,
    summed per pair over the last 30 days, keeping only net > 0.
    """
    ui = models.UserInteraction
    net = func.sum(score_case())
    stmt = (select(ui.user_id, ui.post_id, cast(net, Integer).label("score"))
            .where(_window_start(db_engine))
            .group_by(ui.user_id, ui.post_id)
            .having(net > 0))
    df = pd.read_sql(stmt, db_engine)
    if df.empty:
        return pd.DataFrame(columns=['user_id', 'post_id', 'score'])
    df["score"] = df["score"].astype("int64")
    return df


def _build_model(df):
    """Train and return a complete, self-consistent model dict (or None if not enough data)."""
    if df.empty or len(df['user_id'].unique()) < 2 or len(df['post_id'].unique()) < 2:
        print("Not enough data to train SVD model. Fallback to Trending only.")
        return None

    # Use Categorical representation to map user_ids and post_ids to indices
    user_categories = pd.Categorical(df['user_id'])
    post_categories = pd.Categorical(df['post_id'])

    user_index = {user_id: idx for idx, user_id in enumerate(user_categories.categories)}
    post_index = {post_id: idx for idx, post_id in enumerate(post_categories.categories)}

    sparse_matrix = coo_matrix((df['score'].values, (user_categories.codes, post_categories.codes)),
                               shape=(len(user_index), len(post_index)))
    sparse_matrix_csr = sparse_matrix.tocsr()

    n_users, n_items = sparse_matrix_csr.shape
    n_comp = min(20, min(n_users, n_items) - 1)  # safe n_components
    if n_comp < 1:
        print("Not enough dimensions for SVD. Fallback to Trending only.")
        return None

    svd = TruncatedSVD(n_components=n_comp, random_state=42)
    user_factors = svd.fit_transform(sparse_matrix_csr)
    item_factors = svd.components_
    print(f"Model trained successfully. Users: {n_users}, Posts: {n_items}, Components: {n_comp}")
    return {
        "user_factors": user_factors,
        "item_factors": item_factors,
        "user_index": user_index,
        "post_index": post_index,
        "is_trained": True,
    }


def train_model():
    """Train off to the side, then publish with ONE reference assignment.

    A concurrent call is skipped (scheduler + startup thread / several triggers).
    On error the previous model stays live.
    """
    global model_data
    if not _train_lock.acquire(blocking=False):
        print("Training already running, skipping.")
        return
    try:
        print("Starting ML Model Training...")
        df = load_data(engine)
        new_model = _build_model(df)
        model_data = new_model if new_model is not None else dict(_UNTRAINED)
    finally:
        _train_lock.release()


def train_model_safely():
    """Entry point for background thread / scheduler: never raises."""
    try:
        train_model()
    except Exception:
        logger.exception("ML training failed; keeping previous model (trending fallback if none)")


def calculate_trending_score(like_count, comment_count, created_at, gravity=1.8):
    # Calculate age in hours
    now = datetime.datetime.utcnow()
    age_td = now - created_at
    age_hours = age_td.total_seconds() / 3600.0
    
    # Handle future dates or timezone differences smoothly
    if age_hours < 0:
        age_hours = 0
        
    score = (like_count + (comment_count * 2.0) - 1.0) / ((age_hours + 2.0) ** gravity)
    return score

def min_max_scale(arr):
    if len(arr) == 0:
        return arr
    min_val = np.min(arr)
    max_val = np.max(arr)
    if min_val == max_val:
        return np.ones(len(arr)) if max_val > 0 else np.zeros(len(arr))
    return (arr - min_val) / (max_val - min_val)

def get_recommendations(target_user_id: str, candidates: list, limit: int = 20):
    if not candidates:
        return []
        
    candidate_ids = [c.id for c in candidates]
    
    # 1. Calc Trending Scores
    t_scores = np.array([calculate_trending_score(c.like_count, c.comment_count, c.created_at) for c in candidates])
    t_scores_scaled = min_max_scale(t_scores)
    
    # 2. Calc CF Scores (one snapshot of the model: it is swapped atomically by training)
    model = model_data
    cf_scores_scaled = np.zeros(len(candidates))
    alpha = 0.5 # Default: 50% Trending, 50% Personalize

    if model["is_trained"] and target_user_id in model["user_index"]:
        u_vector = model["user_factors"][model["user_index"][target_user_id]]
        post_index = model["post_index"]

        positions, item_idx = [], []
        for i, c_id in enumerate(candidate_ids):
            idx = post_index.get(c_id)
            if idx is not None:
                positions.append(i)
                item_idx.append(idx)

        cf_raw = np.zeros(len(candidates))
        if item_idx:
            # (n_known, k) @ (k,) in one BLAS call instead of a per-candidate Python loop
            cf_raw[positions] = model["item_factors"].T[item_idx] @ u_vector

        cf_scores_scaled = min_max_scale(cf_raw)
    else:
        # Cold start for this user (or model not ready yet)
        alpha = 1.0 # 100% Trending if we don't know the user

    # 3. Mix Ranking
    final_scores = (1 - alpha) * cf_scores_scaled + alpha * t_scores_scaled
    
    # 4. Sort and return top K
    sorted_indices = np.argsort(final_scores)[::-1] # Descending order
    top_indices = sorted_indices[:limit]
    
    result = [candidate_ids[i] for i in top_indices]
    return result
