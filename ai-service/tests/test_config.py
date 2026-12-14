import pytest
from pydantic import ValidationError

from config import Settings


def test_missing_database_url_fails(monkeypatch):
    monkeypatch.delenv("AI_DATABASE_URL", raising=False)
    with pytest.raises(ValidationError):
        Settings(_env_file=None)


def test_database_url_from_env(monkeypatch):
    monkeypatch.setenv("AI_DATABASE_URL", "sqlite:///from-env")
    assert Settings(_env_file=None).ai_database_url == "sqlite:///from-env"


def test_secure_defaults(monkeypatch):
    for k in ("AI_HOST", "AI_PORT", "AI_RELOAD", "AI_SERVICE_TOKEN"):
        monkeypatch.delenv(k, raising=False)
    monkeypatch.setenv("AI_DATABASE_URL", "sqlite://")
    s = Settings(_env_file=None)
    assert s.ai_host == "127.0.0.1"
    assert s.ai_port == 8001
    assert s.ai_reload is False
    assert s.ai_service_token == ""
