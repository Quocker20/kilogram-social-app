from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=("../.env", ".env"),
        env_file_encoding="utf-8",
        extra="ignore",  # the shared .env also holds backend-only keys
    )

    # Required, no default: use a SELECT-only DB user (e.g. kilogram_ai).
    ai_database_url: str
    # Shared secret with backend-core (app.ai-service.token). Empty = auth disabled (dev only).
    ai_service_token: str = ""
    ai_host: str = "127.0.0.1"
    ai_port: int = 8001
    ai_reload: bool = False


settings = Settings()
