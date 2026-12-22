---
trigger: glob
globs: "**/*.py, alembic.ini, requirements.txt, ruff.toml"
---

# Pravidla pro Python Backend (`backend/`, `alembic/`, `tests/`)

- **Typování**: Používej striktní type hints u všech nových a upravovaných funkcí, metod a návratových hodnot.
- **Pydantic v2**: Na všech veřejných proxy a API vstupech vynucuj `model_config = ConfigDict(extra="forbid")`.
- **Async čistota**: Žádné blokující I/O (synchronní DB klienti, `requests`, `time.sleep`, těžké sync FS operace) uvnitř `async def`.
- **Autorizace a limity**: Zachovej `verify_omnis_auth` a `rate_limit_guard.py`; nikdy je neobcházej ani neoslabiluj.
- **Alembic migrace**: Nikdy nepřepisuj existující migrace v `alembic/versions/` — pro každou změnu schématu vytvoř novou revizi.
- **Cílené ověření**: Spouštěj výhradně `ruff check --output-format=concise --quiet <cesta.py>` a `PYTHONPATH=. pytest <tests/test_cil.py> -q --maxfail=1 --tb=short --no-header`.
