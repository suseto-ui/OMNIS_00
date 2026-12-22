# ==============================================================================
# O.M.N.I.S. - Production Multi-Stage Dockerfile for Sovereign Backend Runner
# ==============================================================================

# --- FÁZE 1: Backend Builder (Instalace závislostí do virtuálního prostředí) ---
FROM python:3.11-slim AS builder

WORKDIR /build

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

# Vytvoření izolovaného virtuálního prostředí
RUN python -m venv /opt/venv
ENV PATH="/opt/venv/bin:$PATH"

# Instalace pouze produkčních závislostí backendu
COPY backend/requirements.txt ./
RUN pip install --no-cache-dir --upgrade pip && \
    pip install --no-cache-dir -r requirements.txt && \
    find /opt/venv -type d -name "__pycache__" -exec rm -rf {} + 2>/dev/null || true && \
    find /opt/venv -type f -name "*.pyc" -delete

# --- FÁZE 2: Runner (Ultra-čistý produkční runtime bez zbytečných nástroů) ---
FROM python:3.11-slim AS runner

WORKDIR /app

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    PATH="/opt/venv/bin:$PATH" \
    PORT=8000 \
    HOME=/run/omnis \
    XDG_RUNTIME_DIR=/run/omnis

# Vytvoření bezpečného neprivilegovaného systémového uživatele
RUN addgroup --system --gid 10001 appuser && \
    adduser --system --uid 10001 --ingroup appuser --no-create-home appuser

# Přenést zkompilované virtuální prostředí z builderu
COPY --from=builder /opt/venv /opt/venv

# Přenést zdrojový kód backendu, migrace Alembic, shapes a provozní skripty
COPY backend/ ./backend/
COPY alembic.ini ./alembic.ini
COPY alembic/ ./alembic/
COPY scripts/ ./scripts/

# Nastavení vlastnictví pro neprivilegovaného uživatele a zapisovatelná složka runtime
RUN mkdir -p /run/omnis && \
    chown -R appuser:appuser /app /opt/venv /run/omnis && \
    chmod -R a+rx /opt/venv && \
    chmod 700 /run/omnis

# Přepnutí na neprivilegovaného uživatele (Security Best Practice)
USER appuser

EXPOSE 8000

HEALTHCHECK --interval=30s --timeout=5s --start-period=35s --retries=3 \
  CMD python3 -c "import os, urllib.request; urllib.request.urlopen(f'http://127.0.0.1:{os.getenv(\"PORT\", \"8000\")}/readyz', timeout=3)" || exit 1

# Dynamické navázání na PORT proměnnou prostředí (1 worker + 4 thready, bez Gunicorn control socketu v /nonexistent)
CMD CTL_FLAG=""; \
  if gunicorn --help 2>&1 | grep -q -- "--no-control-socket"; then CTL_FLAG="--no-control-socket"; fi; \
  exec gunicorn -k uvicorn.workers.UvicornWorker backend.main:app \
  --bind 0.0.0.0:${PORT:-8000} \
  --workers 1 \
  --threads 4 \
  --timeout 60 \
  --graceful-timeout 30 \
  --keep-alive 5 \
  --access-logfile - \
  --error-logfile - \
  ${CTL_FLAG}