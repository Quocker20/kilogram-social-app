import datetime

import pytest
from fastapi.testclient import TestClient
from sqlalchemy import event

import explore
import main
import ml_pipeline
from reference_old import old_candidates


@pytest.fixture(autouse=True)
def fresh_cache():
    explore.reset_cache()
    yield
    explore.reset_cache()


@pytest.fixture
def untrained(monkeypatch):
    monkeypatch.setattr(ml_pipeline, "model_data", {"user_factors": None, "item_factors": None,
                                                    "user_index": None, "post_index": None, "is_trained": False})


def ids(cands):
    return [c.id for c in cands]


def count_queries(engine, needle):
    box = {"n": 0}

    @event.listens_for(engine, "before_cursor_execute")
    def grab(conn, cursor, statement, *a):
        if needle in statement.lower():
            box["n"] += 1

    return box


@pytest.mark.parametrize("user", ["u1", "u2", "u3", "u5", "u7", "nobody"])
def test_candidates_identical_to_old_sql(fixture_db, user):
    assert ids(explore.get_candidates(fixture_db, user)) == ids(old_candidates(fixture_db, user))


def test_candidate_fields_match(fixture_db):
    new = explore.get_candidates(fixture_db, "u1")
    old = old_candidates(fixture_db, "u1")
    assert [(c.like_count, c.comment_count, c.created_at) for c in new] == \
           [(c.like_count, c.comment_count, c.created_at) for c in old]


def test_user_exclusions_applied(fixture_db):
    got = set(ids(explore.get_candidates(fixture_db, "u1")))
    assert {"p05", "p10", "p09", "p16"}.isdisjoint(got)          # net-positive interactions
    assert {"p06", "p12", "p13"} <= got                    # net <= 0 interactions stay
    owners = {"p01", "p08", "p15", "p22", "p29", "p36"}                       # posts by u2 (followee) -> index%7==1
    assert owners.isdisjoint(got)
    assert not any(i % 7 == 0 for i in (int(x[1:]) for x in got))  # own posts (u1) excluded
    assert not any(i % 7 == 4 for i in (int(x[1:]) for x in got))  # inactive u5 excluded


def test_second_call_hits_cache_no_pool_sql(fixture_engine, fixture_db):
    box = count_queries(fixture_engine, "from posts")
    explore.get_candidates(fixture_db, "u1")
    first = box["n"]
    assert first == 1
    explore.get_candidates(fixture_db, "u1")
    explore.get_candidates(fixture_db, "u3")  # other user shares the pool
    assert box["n"] == first


def test_cache_expires_after_ttl(fixture_engine, fixture_db, monkeypatch):
    clock = {"t": 1000.0}
    explore.reset_cache(clock=lambda: clock["t"])
    box = count_queries(fixture_engine, "from posts")
    explore.get_candidates(fixture_db, "u1")
    clock["t"] += explore.POOL_TTL_SECONDS - 1
    explore.get_candidates(fixture_db, "u1")
    assert box["n"] == 1
    clock["t"] += 2
    explore.get_candidates(fixture_db, "u1")
    assert box["n"] == 2


def test_no_leakage_between_users_through_cache(fixture_db):
    a1 = ids(explore.get_candidates(fixture_db, "u1"))
    b = ids(explore.get_candidates(fixture_db, "u3"))
    a2 = ids(explore.get_candidates(fixture_db, "u1"))
    assert a1 == a2
    assert b == ids(old_candidates(fixture_db, "u3"))
    assert a1 != b
    assert "p05" in b  # excluded for u1 only


def test_cache_is_bounded():
    c = explore.TTLCache(maxsize=2, ttl=60, clock=lambda: 0.0)
    for k in "abc":
        c.set(k, k)
    assert len(c) == 2 and c.get("a") is None and c.get("c") == "c"


def test_per_user_queries_still_run_each_time(fixture_engine, fixture_db):
    box = count_queries(fixture_engine, "user_interactions")
    explore.get_candidates(fixture_db, "u1")
    explore.get_candidates(fixture_db, "u1")
    assert box["n"] == 2


def test_fallback_to_exact_query_when_pool_too_small(fixture_db, monkeypatch):
    """Heavy exclusions + truncated pool must still equal the old (exact) result."""
    monkeypatch.setattr(explore, "POOL_SIZE", 8)
    monkeypatch.setattr(explore, "CANDIDATE_LIMIT", 6)
    explore.reset_cache()
    for user in ["u1", "u2", "u3"]:
        assert ids(explore.get_candidates(fixture_db, user)) == ids(old_candidates(fixture_db, user, limit=6))


def test_no_not_in_in_fallback_sql(fixture_engine, fixture_db, monkeypatch):
    monkeypatch.setattr(explore, "POOL_SIZE", 3)
    monkeypatch.setattr(explore, "CANDIDATE_LIMIT", 2)
    seen = []

    @event.listens_for(fixture_engine, "before_cursor_execute")
    def grab(conn, cursor, statement, *a):
        seen.append(statement.upper())

    explore.get_candidates(fixture_db, "u1")
    assert seen and not any(" NOT IN" in s for s in seen)
    assert any("NOT EXISTS" in s or "NOT (EXISTS" in s for s in seen)


def test_endpoint_results_identical_to_old_pipeline(fixture_db, monkeypatch):
    """End-to-end: endpoint ranking == old candidates + old get_recommendations (trained model)."""
    from reference_old import old_get_recommendations
    import numpy as np
    model = {"user_factors": np.random.RandomState(1).randn(7, 4),
             "item_factors": np.random.RandomState(2).randn(4, 40),
             "user_index": {f"u{i + 1}": i for i in range(7)},
             "post_index": {f"p{i:02d}": i for i in range(40)}, "is_trained": True}
    monkeypatch.setattr(ml_pipeline, "model_data", model)
    monkeypatch.setattr(main.settings, "ai_service_token", "")
    main.app.dependency_overrides[main.get_db] = lambda: fixture_db
    try:
        client = TestClient(main.app)
        for user in ["u1", "u3", "ghost"]:
            for limit in (5, 20):
                r = client.get(f"/api/v1/recommend/explore?user_id={user}&limit={limit}")
                assert r.status_code == 200
                expected = old_get_recommendations(model, ml_pipeline.calculate_trending_score,
                                                   ml_pipeline.min_max_scale, user,
                                                   old_candidates(fixture_db, user), limit)
                assert r.json() == {"postIds": expected}
    finally:
        main.app.dependency_overrides.clear()


def test_endpoint_no_candidates_returns_empty(fixture_db, monkeypatch):
    monkeypatch.setattr(main.settings, "ai_service_token", "")
    monkeypatch.setattr(explore, "get_candidates", lambda db, uid: [])
    main.app.dependency_overrides[main.get_db] = lambda: fixture_db
    try:
        assert TestClient(main.app).get("/api/v1/recommend/explore?user_id=u1").json() == {"postIds": []}
    finally:
        main.app.dependency_overrides.clear()
