-- v5: security hardening + indexes.
-- token_version is embedded in the JWT (claim "tv"); bumping it invalidates all previously issued tokens.
-- ddl-auto=none, so run this manually BEFORE starting the new backend version:
--   docker exec -i kilogram-mysql mysql -u<user> -p kilogram_db < v5_security_hardening.sql
--
-- NOTE: run once. MySQL 8 has no "CREATE INDEX IF NOT EXISTS" (nor "ADD COLUMN IF NOT EXISTS"), so
-- re-running this script fails with "Duplicate column name" / "Duplicate key name". That is safe (nothing is
-- changed twice); to apply only a missing part, execute that single statement by hand.
ALTER TABLE users ADD COLUMN token_version INT NOT NULL DEFAULT 0;

-- Global "newest posts" ordering (explore / recent-popular feeds): v4 only has (user_id, created_at DESC).
CREATE INDEX idx_posts_created_at ON posts(created_at);

-- Covering index for the recommendation/interaction lookups by (user, post, type); v4 only has (user_id, interaction_type).
CREATE INDEX idx_user_post_interaction ON user_interactions(user_id, post_id, interaction_type);
