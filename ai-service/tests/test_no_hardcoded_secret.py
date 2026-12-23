from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def test_sources_have_no_hardcoded_credentials():
    for name in ("database.py", "main.py"):
        src = (ROOT / name).read_text(encoding="utf-8")
        assert "root:admin" not in src, name
        assert "0.0.0.0" not in src, name
