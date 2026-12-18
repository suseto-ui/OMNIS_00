#!/usr/bin/env python3
"""
O.M.N.I.S. APEX v4.5.0-GA — Bezklíčový / Read-Only Proxy Smoke Check
Ověřuje živý běžící backend přes /livez, /readyz, /api/v1/admin/config/models
a testuje kaskádu pro všech 6 kanonických modelů přes POST /api/v1/inference/cascade.
Nikdy nevypisuje API klíče ani Bearer tokeny.
"""

from __future__ import annotations

import argparse
import http.client
import json
import os
import sys
from typing import Any, Dict, List, Optional, Tuple
from urllib.parse import urlparse

CANONICAL_MODELS: Tuple[str, ...] = (
    "gemini-3.5-flash",
    "gemini-2.5-flash",
    "gemini-flash-latest",
    "gemini-3.1-pro-preview",
    "llama-3.3-70b-versatile",
    "openrouter/free",
)


def classify_http_status(status_code: int, payload: Optional[Dict[str, Any]] = None) -> str:
    """Klasifikuje HTTP stav odpovědi bez skrytí 404/429/503."""
    if status_code == 200:
        if isinstance(payload, dict) and payload.get("status") == "fallback":
            return "DEGRADED_503_OR_FALLBACK"
        return "OK_200"
    if status_code == 404:
        return "INVALID_MODEL_OR_ROUTE_404"
    if status_code == 429:
        return "QUOTA_EXCEEDED_429"
    if status_code == 503:
        return "OUTAGE_503"
    if status_code in (401, 403):
        return f"AUTH_REQUIRED_{status_code}"
    if status_code == 422:
        return "VALIDATION_ERROR_422"
    return f"HTTP_{status_code}"


def _http_request(
    base_url: str,
    path: str,
    method: str = "GET",
    body_obj: Optional[Dict[str, Any]] = None,
    bearer_token: Optional[str] = None,
    timeout: float = 20.0,
) -> Tuple[Optional[int], Dict[str, str], str]:
    parsed = urlparse(base_url.strip())
    if parsed.scheme not in ("http", "https") or not parsed.netloc:
        raise ValueError(f"Neplatná URL backendu: {base_url!r}")

    base_path = parsed.path.rstrip("/")
    full_path = f"{base_path}{path}"
    conn_cls = http.client.HTTPSConnection if parsed.scheme == "https" else http.client.HTTPConnection
    conn = conn_cls(parsed.netloc, timeout=timeout)

    headers: Dict[str, str] = {
        "Accept": "application/json",
        "User-Agent": "OMNIS-SmokeCheck/4.5.0",
    }
    raw_body: Optional[bytes] = None
    if body_obj is not None:
        raw_body = json.dumps(body_obj, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json; charset=utf-8"
    if bearer_token:
        headers["Authorization"] = f"Bearer {bearer_token}"

    try:
        conn.request(method, full_path, body=raw_body, headers=headers)
        resp = conn.getresponse()
        resp_headers = {k.lower(): v for k, v in resp.getheaders()}
        resp_text = resp.read().decode("utf-8", errors="replace")
        return resp.status, resp_headers, resp_text
    finally:
        conn.close()


def _safe_json_loads(raw: str) -> Optional[Dict[str, Any]]:
    try:
        loaded = json.loads(raw)
        return loaded if isinstance(loaded, dict) else None
    except Exception:
        return None


def run_smoke_check(
    base_url: str,
    token: Optional[str],
    models: List[str],
    timeout: float = 20.0,
) -> Dict[str, Any]:
    results: Dict[str, Any] = {
        "base_url": base_url.rstrip("/"),
        "probes": {},
        "models": [],
    }

    for probe_path in ("/livez", "/readyz"):
        try:
            code, _headers, body = _http_request(base_url, probe_path, timeout=timeout)
            parsed = _safe_json_loads(body)
            results["probes"][probe_path] = {
                "http_status": code,
                "classification": classify_http_status(code or 0, parsed),
                "reasons": (parsed or {}).get("reasons", []),
            }
        except Exception as exc:
            results["probes"][probe_path] = {
                "http_status": None,
                "classification": "UNREACHABLE",
                "detail": str(exc)[:180],
            }

    if token:
        for admin_path in ("/api/v1/admin/config/models", "/api/v1/inference/cascade/status"):
            try:
                code, _headers, body = _http_request(
                    base_url, admin_path, bearer_token=token, timeout=timeout
                )
                parsed = _safe_json_loads(body)
                entry: Dict[str, Any] = {
                    "http_status": code,
                    "classification": classify_http_status(code or 0, parsed),
                }
                if admin_path.endswith("/models") and isinstance(parsed, dict) and "models" in parsed:
                    entry["registered_model_ids"] = [
                        m.get("model_id") for m in parsed.get("models", []) if isinstance(m, dict)
                    ]
                results["probes"][admin_path] = entry
            except Exception as exc:
                results["probes"][admin_path] = {
                    "http_status": None,
                    "classification": "UNREACHABLE",
                    "detail": str(exc)[:180],
                }

    for model_id in models:
        if not token:
            results["models"].append(
                {
                    "model_id": model_id,
                    "http_status": None,
                    "classification": "SKIPPED_NO_BEARER_TOKEN",
                    "detail": "Předejte --token nebo OMNIS_SMOKE_TOKEN pro autentizovaný test /api/v1/inference/cascade.",
                }
            )
            continue

        payload = {
            "messages": [{"role": "user", "content": "Smoke check: respond with OK."}],
            "model": model_id,
            "max_tokens": 64,
            "temperature": 0.0,
        }
        try:
            code, headers, body = _http_request(
                base_url,
                "/api/v1/inference/cascade",
                method="POST",
                body_obj=payload,
                bearer_token=token,
                timeout=timeout,
            )
            parsed = _safe_json_loads(body)
            classification = classify_http_status(code or 0, parsed)
            item: Dict[str, Any] = {
                "model_id": model_id,
                "http_status": code,
                "classification": classification,
                "retry_after": headers.get("retry-after"),
                "model_used": (parsed or {}).get("model_used") if isinstance(parsed, dict) else None,
            }
            if classification != "OK_200" and isinstance(parsed, dict):
                detail = parsed.get("detail") or parsed.get("error")
                if detail:
                    item["detail"] = str(detail)[:160]
            results["models"].append(item)
        except Exception as exc:
            results["models"].append(
                {
                    "model_id": model_id,
                    "http_status": None,
                    "classification": "UNREACHABLE",
                    "detail": str(exc)[:180],
                }
            )

    return results


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Read-only / bezklíčový smoke check OMNIS proxy a 6 kanonických modelů."
    )
    parser.add_argument(
        "--base-url",
        default=os.getenv("OMNIS_BACKEND_URL", "https://omnisbysuseto.duckdns.org"),
        help="Základní URL OMNIS backend proxy.",
    )
    parser.add_argument(
        "--token",
        default=os.getenv("OMNIS_SMOKE_TOKEN", ""),
        help="Volitelný uživatelský/admin JWT Bearer token (nikdy se neloguje).",
    )
    parser.add_argument(
        "--models",
        default=",".join(CANONICAL_MODELS),
        help="Čárkou oddělený seznam ID modelů.",
    )
    parser.add_argument("--timeout", type=float, default=20.0)
    parser.add_argument("--json", action="store_true", help="Vypíše strukturovaný JSON výstup.")
    parser.add_argument(
        "--strict",
        action="store_true",
        help="Vrátí nenulový kód i při 404/429/503 nebo chybějícím tokenu u modelů.",
    )
    args = parser.parse_args()

    model_list = [m.strip() for m in args.models.split(",") if m.strip()]
    report = run_smoke_check(
        base_url=args.base_url,
        token=args.token.strip() or None,
        models=model_list,
        timeout=args.timeout,
    )

    if args.json:
        print(json.dumps(report, indent=2, ensure_ascii=False))
    else:
        print(f"OMNIS Proxy Smoke Check -> {report['base_url']}")
        for path, info in report["probes"].items():
            print(f"  PROBE {path}: {info.get('classification')} (HTTP {info.get('http_status')})")
        for m in report["models"]:
            extra = f" | Retry-After={m['retry_after']}" if m.get("retry_after") else ""
            print(f"  MODEL {m['model_id']}: {m['classification']} (HTTP {m.get('http_status')}){extra}")

    livez_ok = report["probes"].get("/livez", {}).get("http_status") == 200
    readyz_ok = report["probes"].get("/readyz", {}).get("http_status") == 200
    if not (livez_ok and readyz_ok):
        return 1
    if args.strict and any(m.get("classification") != "OK_200" for m in report["models"]):
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
