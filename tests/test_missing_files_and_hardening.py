"""Stdlib-only structural integrity and hardening tests (runnable without pytest/PG17)."""

from __future__ import annotations

import ast
import os
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


class TestMissingFilesAndHardening(unittest.TestCase):
    def test_required_repo_files_exist(self) -> None:
        required = [
            "alembic.ini",
            "alembic/env.py",
            "alembic/script.py.mako",
            "backend/db/__init__.py",
            "backend/db/init.sql",
            "tests/__init__.py",
            "local.properties.example",
            "pyproject.toml",
            ".env.example",
            "Dockerfile",
            "docker-compose.yml",
            "Caddyfile",
            "app/src/main/res/xml/network_security_config.xml",
            "app/src/main/res/xml/file_paths.xml",
        ]
        for rel in required:
            self.assertTrue((ROOT / rel).is_file(), f"Missing required file: {rel}")
        self.assertFalse(
            (ROOT / "alembic/__init__.py").exists(),
            "alembic/__init__.py must stay absent to avoid shadowing PyPI alembic under PYTHONPATH=.",
        )

    def test_requirements_parity(self) -> None:
        root_reqs = (ROOT / "requirements.txt").read_text(encoding="utf-8")
        backend_reqs = (ROOT / "backend" / "requirements.txt").read_text(encoding="utf-8")
        self.assertEqual(root_reqs, backend_reqs)

    def test_env_example_declares_required_keys_without_real_secrets(self) -> None:
        env_text = (ROOT / ".env.example").read_text(encoding="utf-8")
        for key in (
            "VAULT_MASTER_KEY=",
            "ALLOWED_ORIGINS=",
            "DATABASE_URL=",
            "OMNIS_DATABASE_URL=",
            "OMNIS_GATEWAY_TOKEN=",
            "OMNIS_BACKEND_URL=",
        ):
            self.assertIn(key, env_text, f"Missing {key} in .env.example")

    def test_electric_publication_excludes_secret_vault_and_zk_ledger(self) -> None:
        sql = (ROOT / "backend" / "db" / "init.sql").read_text(encoding="utf-8")
        marker = "CREATE PUBLICATION electric_publication_default"
        self.assertIn(marker, sql)
        block = sql.split(marker, 1)[1].split(";", 1)[0]
        self.assertNotIn("secret_vault", block)
        self.assertNotIn("zk_audit_ledger", block)

    def test_age_repository_does_not_group_cancelled_error_with_generic_exception(self) -> None:
        source = (ROOT / "backend" / "graph" / "age_repository.py").read_text(encoding="utf-8")
        tree = ast.parse(source)
        for node in ast.walk(tree):
            if isinstance(node, ast.ExceptHandler) and isinstance(node.type, ast.Tuple):
                names = {ast.unparse(elt) for elt in node.type.elts}
                self.assertFalse(
                    "asyncio.CancelledError" in names and "Exception" in names,
                    "Do not catch asyncio.CancelledError together with Exception",
                )

    def test_canonical_asgi_target_matches_dockerfile(self) -> None:
        dockerfile = (ROOT / "Dockerfile").read_text(encoding="utf-8")
        self.assertIn("backend.main:app", dockerfile)
        app_main = (ROOT / "backend" / "app" / "main.py").read_text(encoding="utf-8")
        self.assertIn("backend.main", app_main)

    def test_shell_scripts_have_exec_bit_and_lf(self) -> None:
        scripts = list((ROOT / "scripts").glob("*.sh")) + [ROOT / "clean_build_env.sh"]
        for script in scripts:
            if script.is_file():
                raw = script.read_bytes()
                self.assertNotIn(b"\r\n", raw, f"CRLF detected in {script}")
                self.assertFalse(raw.startswith(b"\xef\xbb\xbf"), f"UTF-8 BOM detected in {script}")
                self.assertTrue(os.access(script, os.X_OK), f"Missing +x on {script}")


if __name__ == "__main__":
    unittest.main()
