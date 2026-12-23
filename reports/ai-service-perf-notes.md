# ai-service: ghi chu hieu nang (P3, P4)

## Da thay doi (ai-service/)
- `ml_pipeline.py`
  - `load_data`: tinh diem ngay trong SQL (`SUM(CASE ...) GROUP BY user_id, post_id HAVING SUM > 0`, 30 ngay gan nhat, MySQL dung `NOW() - INTERVAL 30 DAY`). Bo `df.apply`. Trong so giu nguyen: COMMENT +5, LIKE +3, UNLIKE -3, DELETE_COMMENT -5, chi lay net > 0 (test so khop tung gia tri voi logic row-wise cu).
  - `train_model`: train xong moi publish bang MOT phep gan `model_data = new_dict` (khong sua tung key). Doc model chup 1 snapshot/request. Co lock khong cho train chong (goi thu hai bi bo qua); loi khi train giu nguyen model cu.
  - `get_recommendations`: vector hoa `item_factors.T[idx] @ user_vec` thay vong lap Python + cat cot strided.
- `main.py`: lifespan KHONG train dong bo nua; train chay thread nen (`train_model_safely`) + APScheduler 01:00 hang ngay. Trong luc chua co model => trending-only (alpha=1.0) nhu cold start. `/api/v1/recommend/explore` giu nguyen contract (params, `{"postIds": [...]}`, header `X-Internal-Token`).
- `explore.py` (moi): pool bai moi nhat (3000, user-independent) cache in-memory TTL 60s (bounded, thread-safe, 1 SQL cho nhieu request), sau do loc theo user trong Python (bai cua minh, bai cua nguoi dang follow, bai da tuong tac net>0; 2 query nho theo user). Neu sau loc < 1000 ma pool bi cat -> fallback query chinh xac theo user dung `NOT EXISTS` (khong con `NOT IN`) => ket qua luon giong query cu.
- `scoring.py` (moi): 1 noi dinh nghia trong so cho SQL.
- Tests: `tests/test_ml_pipeline.py`, `test_explore.py`, `test_startup.py`, oracle logic cu o `tests/reference_old.py`.

## Index can them (DB owner/backend chay; KHONG sua o repo nay)
```sql
-- pool bai moi nhat: ORDER BY created_at DESC LIMIT N
CREATE INDEX idx_posts_created_at ON posts (created_at);
-- diem tuong tac theo user/post + loai (covering cho HAVING SUM(CASE...))
CREATE INDEX idx_ui_user_post_type ON user_interactions (user_id, post_id, interaction_type);
-- (da co theo review) user_interactions(created_at) cho cua so 30 ngay khi train
```

## Luu y van hanh
- Cache la per-process: nhieu uvicorn worker moi worker co pool + model rieng, moi worker tu train khi khoi dong (chay 1 worker hoac tach job train rieng neu can).
- Du lieu pool tre toi 60s (like/comment_count) — chap nhan duoc cho explore.
- `user_interactions` van tang vo han: nen don/partition > 60-90 ngay (ngoai pham vi ai-service).
- `requirements-dev.txt`: ghim `httpx<0.28` (httpx moi hon lam hong `TestClient` cua starlette 0.27).
