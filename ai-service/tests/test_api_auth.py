import pytest
from fastapi.testclient import TestClient

import main
import explore
import ml_pipeline

URL = "/api/v1/recommend/explore?user_id=u1&limit=5"


class FakeDb:
    """No DB access expected: candidate selection is stubbed in the fixture."""


@pytest.fixture
def client(monkeypatch):
    main.app.dependency_overrides[main.get_db] = lambda: FakeDb()
    monkeypatch.setattr(explore, "get_candidates", lambda db, uid: [explore.Candidate("p1", 1, 0, None, "x")])
    monkeypatch.setattr(ml_pipeline, "get_recommendations", lambda uid, c, limit: ["p1"])
    # no `with`: lifespan (model training) must not run
    yield TestClient(main.app)
    main.app.dependency_overrides.clear()


def set_token(monkeypatch, value):
    monkeypatch.setattr(main.settings, "ai_service_token", value)


def test_missing_header_is_401(client, monkeypatch):
    set_token(monkeypatch, "s3cret")
    assert client.get(URL).status_code == 401


def test_wrong_token_is_401(client, monkeypatch):
    set_token(monkeypatch, "s3cret")
    assert client.get(URL, headers={"X-Internal-Token": "nope"}).status_code == 401


def test_correct_token_is_200(client, monkeypatch):
    set_token(monkeypatch, "s3cret")
    r = client.get(URL, headers={"X-Internal-Token": "s3cret"})
    assert r.status_code == 200
    assert r.json() == {"postIds": ["p1"]}


def test_empty_token_allows_dev(client, monkeypatch):
    set_token(monkeypatch, "")
    assert client.get(URL).status_code == 200
