import threading
import time

import pytest
from fastapi.testclient import TestClient

import main
import ml_pipeline
import explore


def test_startup_does_not_wait_for_training_and_requests_work(fixture_db, monkeypatch):
    started, release = threading.Event(), threading.Event()

    def slow_train():
        started.set()
        release.wait(10)

    monkeypatch.setattr(ml_pipeline, "train_model", slow_train)
    monkeypatch.setattr(ml_pipeline, "model_data", {"user_factors": None, "item_factors": None,
                                                    "user_index": None, "post_index": None, "is_trained": False})
    monkeypatch.setattr(main.settings, "ai_service_token", "")
    explore.reset_cache()
    main.app.dependency_overrides[main.get_db] = lambda: fixture_db
    try:
        t0 = time.monotonic()
        with TestClient(main.app) as client:
            assert time.monotonic() - t0 < 3, "startup blocked on training"
            assert started.wait(3), "background training should have been started"
            assert not release.is_set()  # training still running
            r = client.get("/api/v1/recommend/explore?user_id=u1&limit=5")
            assert r.status_code == 200
            body = r.json()["postIds"]
            assert len(body) == 5  # trending-only fallback while model is not ready
            release.set()
    finally:
        release.set()
        main.app.dependency_overrides.clear()


def test_startup_survives_training_failure(monkeypatch):
    def boom():
        raise RuntimeError("db down")

    monkeypatch.setattr(ml_pipeline, "train_model", boom)
    with TestClient(main.app) as client:  # must not raise
        time.sleep(0.2)
        assert client.get("/docs").status_code == 200
