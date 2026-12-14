import os
import sys
from pathlib import Path

# Make ai-service modules importable and give them a harmless DB URL (no real DB is touched).
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
os.environ.setdefault("AI_DATABASE_URL", "sqlite://")


import datetime
import pytest
import random

from sqlalchemy import create_engine
from sqlalchemy.orm import sessionmaker
from sqlalchemy.pool import StaticPool

NOW = datetime.datetime.utcnow().replace(microsecond=0)


def build_fixture_engine():
    """In-memory SQLite with a small, deterministic social graph (portable SQL only)."""
    import models
    from database import Base

    eng = create_engine("sqlite://", connect_args={"check_same_thread": False}, poolclass=StaticPool)
    Base.metadata.create_all(eng)
    rnd = random.Random(7)
    with sessionmaker(bind=eng)() as s:
        for i in range(1, 8):
            s.add(models.User(id=f"u{i}", is_active=(i != 5)))  # u5 inactive
        s.flush()
        owners = ["u1", "u2", "u3", "u4", "u5", "u6", "u7"]
        for i in range(40):
            s.add(models.Post(
                id=f"p{i:02d}", user_id=owners[i % 7],
                like_count=rnd.randint(0, 30), comment_count=rnd.randint(0, 10),
                created_at=NOW - datetime.timedelta(hours=i + 1)))
        s.add(models.Follow(follower_id="u1", following_id="u2"))
        s.add(models.Follow(follower_id="u3", following_id="u4"))
        s.flush()

        def inter(user, post, kind, days_ago=1):
            s.add(models.UserInteraction(
                user_id=user, post_id=post, interaction_type=kind,
                created_at=NOW - datetime.timedelta(days=days_ago)))

        # u1: net>0 (excluded in explore), net==0 (kept), old interaction (explore still excludes)
        inter("u1", "p05", "LIKE"); inter("u1", "p06", "LIKE"); inter("u1", "p06", "UNLIKE")
        inter("u1", "p10", "COMMENT"); inter("u1", "p12", "COMMENT"); inter("u1", "p12", "DELETE_COMMENT")
        inter("u1", "p09", "LIKE"); inter("u1", "p09", "LIKE"); inter("u1", "p16", "LIKE", days_ago=40)
        inter("u1", "p13", "UNLIKE")  # net negative
        # other users: random but deterministic traffic, some older than 30 days
        kinds = ["LIKE", "UNLIKE", "COMMENT", "DELETE_COMMENT"]
        for _ in range(120):
            inter(f"u{rnd.randint(2, 7)}", f"p{rnd.randint(0, 39):02d}", rnd.choice(kinds),
                  days_ago=rnd.choice([1, 2, 5, 20, 29, 31, 45]))
        s.commit()
    return eng


@pytest.fixture
def fixture_engine():
    eng = build_fixture_engine()
    yield eng
    eng.dispose()


@pytest.fixture
def fixture_db(fixture_engine):
    s = sessionmaker(bind=fixture_engine)()
    yield s
    s.close()
