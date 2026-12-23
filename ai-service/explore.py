"""Candidate selection for /api/v1/recommend/explore.

Old behaviour (kept): latest CANDIDATE_LIMIT posts of active users, excluding the user's own posts,
posts of people they follow, and posts they already net-positively interacted with.

New: a short-TTL cached pool of the latest POOL_SIZE posts (user independent) is filtered per user in
Python. If the filtered result is short while the pool was truncated, we fall back to the exact
per-user SQL (NOT EXISTS) so results are always identical to the old query.
"""
import threading
import time
from collections import OrderedDict
from typing import NamedTuple

from sqlalchemy import select, literal, func
from sqlalchemy.orm import Session

import models
from scoring import score_case

CANDIDATE_LIMIT = 1000
POOL_SIZE = 3000
POOL_TTL_SECONDS = 60
CACHE_MAXSIZE = 4


class Candidate(NamedTuple):
    id: str
    like_count: int
    comment_count: int
    created_at: object
    user_id: str


class TTLCache:
    """Tiny thread-safe, size-bounded TTL cache (insertion-order eviction)."""

    def __init__(self, maxsize=CACHE_MAXSIZE, ttl=POOL_TTL_SECONDS, clock=time.monotonic):
        self.maxsize, self.ttl, self.clock = maxsize, ttl, clock
        self._d = OrderedDict()
        self.lock = threading.RLock()

    def get(self, key):
        with self.lock:
            item = self._d.get(key)
            if item is None:
                return None
            expires, value = item
            if self.clock() >= expires:
                del self._d[key]
                return None
            return value

    def set(self, key, value):
        with self.lock:
            self._d.pop(key, None)
            self._d[key] = (self.clock() + self.ttl, value)
            while len(self._d) > self.maxsize:
                self._d.popitem(last=False)

    def __len__(self):
        return len(self._d)


_cache = TTLCache()


def reset_cache(clock=time.monotonic):
    global _cache
    _cache = TTLCache(clock=clock)


def _base_query():
    P, U = models.Post, models.User
    return (select(P.id, P.like_count, P.comment_count, P.created_at, P.user_id)
            .join(U, P.user_id == U.id)
            .where(U.is_active == True)  # noqa: E712
            .order_by(P.created_at.desc(), P.id.desc()))


def _rows(db: Session, stmt):
    return [Candidate(*r) for r in db.execute(stmt).all()]


def _load_pool(db: Session):
    """User-independent pool; guarded so concurrent misses issue a single SQL."""
    key = ("pool", POOL_SIZE)
    cache = _cache
    with cache.lock:
        pool = cache.get(key)
        if pool is None:
            pool = tuple(_rows(db, _base_query().limit(POOL_SIZE)))
            cache.set(key, pool)
        return pool


def _exact_candidates(db: Session, user_id: str):
    """Old query semantics with NOT EXISTS instead of NOT IN."""
    P, F, UI = models.Post, models.Follow, models.UserInteraction
    follows_author = select(literal(1)).where(F.follower_id == user_id, F.following_id == P.user_id).exists()
    interacted = (select(literal(1))
                  .where(UI.user_id == user_id, UI.post_id == P.id)
                  .group_by(UI.post_id)
                  .having(func.sum(score_case()) > 0)
                  .exists())
    stmt = (_base_query().where(P.user_id != user_id, ~follows_author, ~interacted)
            .limit(CANDIDATE_LIMIT))
    return _rows(db, stmt)


def _user_exclusions(db: Session, user_id: str):
    F, UI = models.Follow, models.UserInteraction
    followees = set(db.execute(select(F.following_id).where(F.follower_id == user_id)).scalars())
    interacted = set(db.execute(
        select(UI.post_id).where(UI.user_id == user_id)
        .group_by(UI.post_id).having(func.sum(score_case()) > 0)).scalars())
    return followees, interacted


def get_candidates(db: Session, user_id: str):
    pool = _load_pool(db)
    followees, interacted = _user_exclusions(db, user_id)
    out = []
    for c in pool:
        if c.user_id == user_id or c.user_id in followees or c.id in interacted:
            continue
        out.append(c)
        if len(out) >= CANDIDATE_LIMIT:
            break
    if len(out) < CANDIDATE_LIMIT and len(pool) >= POOL_SIZE:
        # Pool was truncated, so rows beyond it could still qualify: use the exact query.
        return _exact_candidates(db, user_id)
    return out
