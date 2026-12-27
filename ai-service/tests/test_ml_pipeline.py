import datetime
import threading

import numpy as np
import pandas as pd
import pytest
from sqlalchemy import event, text

import ml_pipeline
from conftest import NOW
from reference_old import old_scores, old_get_recommendations


def raw_rows_last_30_days(engine):
    cutoff = datetime.datetime.utcnow() - datetime.timedelta(days=30)
    with engine.connect() as c:
        rows = c.execute(text("SELECT user_id, post_id, interaction_type, created_at FROM user_interactions")).fetchall()
    return [(r[0], r[1], r[2]) for r in rows
            if datetime.datetime.fromisoformat(r[3]) >= cutoff]


def as_dict(df):
    return {(r.user_id, r.post_id): int(r.score) for r in df.itertuples()}


def test_load_data_scores_identical_to_rowwise_logic(fixture_engine):
    expected = as_dict(old_scores(raw_rows_last_30_days(fixture_engine)))
    got = as_dict(ml_pipeline.load_data(fixture_engine))
    assert expected  # fixture must exercise something
    assert got == expected
    # net <= 0 pairs are dropped, e.g. u1 LIKE+UNLIKE on p06 and COMMENT+DELETE on p12
    assert ("u1", "p06") not in got and ("u1", "p12") not in got
    assert got[("u1", "p09")] == 6  # two likes
    assert ("u1", "p16") not in got  # 40 days old, outside window


def test_load_data_aggregates_in_sql(fixture_engine):
    statements = []

    @event.listens_for(fixture_engine, "before_cursor_execute")
    def grab(conn, cursor, statement, *a):
        statements.append(statement.upper())

    df = ml_pipeline.load_data(fixture_engine)
    assert len(statements) == 1
    assert "GROUP BY" in statements[0] and "SUM(" in statements[0] and "HAVING" in statements[0]
    # one row per (user, post) pair, i.e. fewer rows than raw interactions
    assert len(df) == len(df.drop_duplicates(["user_id", "post_id"]))
    assert (df["score"] > 0).all()


def test_load_data_empty_table(fixture_engine):
    with fixture_engine.begin() as c:
        c.execute(text("DELETE FROM user_interactions"))
    df = ml_pipeline.load_data(fixture_engine)
    assert df.empty and list(df.columns) == ["user_id", "post_id", "score"]


@pytest.fixture
def restore_model():
    saved = ml_pipeline.model_data
    yield
    ml_pipeline.model_data = saved


def test_train_swaps_model_with_single_assignment(restore_model, fixture_engine, monkeypatch):
    monkeypatch.setattr(ml_pipeline, "engine", fixture_engine)
    ml_pipeline.model_data = old = {"user_factors": None, "item_factors": None,
                                    "user_index": None, "post_index": None, "is_trained": False}
    old_copy = dict(old)
    ml_pipeline.train_model()
    new = ml_pipeline.model_data
    assert new is not old, "model must be swapped by reference, not mutated key-by-key"
    assert old == old_copy, "previous model snapshot must stay untouched"
    assert new["is_trained"] is True
    n_users, n_posts = len(new["user_index"]), len(new["post_index"])
    assert new["user_factors"].shape[0] == n_users and new["item_factors"].shape[1] == n_posts


def test_failed_training_keeps_previous_model(restore_model, fixture_engine, monkeypatch):
    monkeypatch.setattr(ml_pipeline, "engine", fixture_engine)
    ml_pipeline.train_model()
    good = ml_pipeline.model_data
    monkeypatch.setattr(ml_pipeline, "load_data", lambda e: (_ for _ in ()).throw(RuntimeError("db down")))
    with pytest.raises(RuntimeError):
        ml_pipeline.train_model()
    assert ml_pipeline.model_data is good and good["is_trained"]


def test_concurrent_training_is_skipped(restore_model, fixture_engine, monkeypatch):
    monkeypatch.setattr(ml_pipeline, "engine", fixture_engine)
    started, release = threading.Event(), threading.Event()
    calls = []

    def slow_load(e):
        calls.append(1)
        started.set()
        release.wait(5)
        return pd.DataFrame(columns=["user_id", "post_id", "score"])

    monkeypatch.setattr(ml_pipeline, "load_data", slow_load)
    t = threading.Thread(target=ml_pipeline.train_model)
    t.start()
    assert started.wait(5)
    ml_pipeline.train_model()  # second call returns immediately instead of training twice
    release.set()
    t.join(5)
    assert len(calls) == 1


class Cand:
    def __init__(self, i, likes, comments, age_h):
        self.id, self.like_count, self.comment_count = f"p{i:02d}", likes, comments
        self.created_at = datetime.datetime.utcnow() - datetime.timedelta(hours=age_h)


def make_model(n_users=6, n_posts=30, k=5, seed=3):
    rnd = np.random.RandomState(seed)
    return {
        "user_factors": rnd.randn(n_users, k), "item_factors": rnd.randn(k, n_posts),
        "user_index": {f"u{i}": i for i in range(n_users)},
        "post_index": {f"p{i:02d}": i for i in range(n_posts)},  # posts >= n_posts unknown
        "is_trained": True,
    }


@pytest.mark.parametrize("user", ["u0", "u3", "ghost"])
def test_get_recommendations_vectorized_matches_loop(restore_model, user):
    rnd = np.random.RandomState(11)
    cands = [Cand(i, int(rnd.randint(0, 40)), int(rnd.randint(0, 9)), float(rnd.uniform(0.1, 200)))
             for i in range(45)]  # includes 15 posts unknown to the model
    model = make_model()
    ml_pipeline.model_data = model
    expected = old_get_recommendations(model, ml_pipeline.calculate_trending_score,
                                       ml_pipeline.min_max_scale, user, cands, 20)
    assert ml_pipeline.get_recommendations(user, cands, 20) == expected


def test_get_recommendations_untrained_is_trending_only(restore_model):
    ml_pipeline.model_data = {"user_factors": None, "item_factors": None, "user_index": None,
                              "post_index": None, "is_trained": False}
    cands = [Cand(i, i, 0, 5) for i in range(5)]
    assert ml_pipeline.get_recommendations("u1", cands, 3) == ["p04", "p03", "p02"]


def test_newer_post_without_engagement_ranks_above_older():
    now = datetime.datetime.utcnow()
    newer = ml_pipeline.calculate_trending_score(0, 0, now)
    older = ml_pipeline.calculate_trending_score(0, 0, now - datetime.timedelta(days=1))
    assert newer > older > 0
