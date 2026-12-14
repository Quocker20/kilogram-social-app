import hmac
import logging

from fastapi import FastAPI, Depends, Query, Header, HTTPException
from sqlalchemy.orm import Session
import threading
from apscheduler.schedulers.background import BackgroundScheduler
import uvicorn
from contextlib import asynccontextmanager

from config import settings
from database import engine, SessionLocal
import models  # noqa: F401  (registers tables)
import ml_pipeline
import explore

logger = logging.getLogger("ai-service")
_warned_no_token = False


def require_internal_token(x_internal_token: str = Header(default="")):
    """Shared-secret auth. Empty configured token = disabled (dev only, warns once)."""
    global _warned_no_token
    expected = settings.ai_service_token
    if not expected:
        if not _warned_no_token:
            logger.warning("AI_SERVICE_TOKEN is empty: endpoints are UNAUTHENTICATED (dev only)")
            _warned_no_token = True
        return
    if not hmac.compare_digest(x_internal_token.encode(), expected.encode()):
        raise HTTPException(status_code=401, detail="Invalid internal token")


def get_db():
    db = SessionLocal()
    try:
        yield db
    finally:
        db.close()

@asynccontextmanager
async def lifespan(app: FastAPI):
    # App Startup: never block on training. Until the first model is published the
    # recommender serves trending-only results (ml_pipeline.model_data.is_trained == False).
    print("Startup: ML training started in background (trending-only until ready).")
    threading.Thread(target=lambda: ml_pipeline.train_model_safely(),
                     name="initial-ml-training", daemon=True).start()

    # Daily retrain at 1:00 AM
    scheduler = BackgroundScheduler()
    scheduler.add_job(lambda: ml_pipeline.train_model_safely(), 'cron', hour=1, minute=0)
    scheduler.start()
    print("Scheduler started. Training scheduled daily at 1:00 AM.")

    yield

    # App Shutdown
    scheduler.shutdown(wait=False)

app = FastAPI(lifespan=lifespan)

@app.get("/api/v1/recommend/explore")
def recommend_explore(user_id: str, limit: int = Query(20, le=100), db: Session = Depends(get_db),
                      _auth: None = Depends(require_internal_token)):
    """
    Returns a list of post_ids recommended for the user.
    """
    # 1. Candidate Selection: cached latest-posts pool + per-user exclusions (see explore.py)
    candidates = explore.get_candidates(db, user_id)

    if not candidates:
        return {"postIds": []}
    
    # 2. Get recommendations via ML + Trending Mix
    recommended_ids = ml_pipeline.get_recommendations(user_id, candidates, limit)
    
    return {"postIds": recommended_ids}

if __name__ == "__main__":
    uvicorn.run("main:app", host=settings.ai_host, port=settings.ai_port, reload=settings.ai_reload)
