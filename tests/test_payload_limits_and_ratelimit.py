"""
[FIX-04][FIX-11] Testy vstupních limitů LLM/OCR/dokumentů, kontroly magic bytes,
timeoutů, per-user/per-IP rate limitu a denních tokenových kvót.
"""

from __future__ import annotations

import asyncio
import base64
from typing import Callable, Dict, Tuple

import pytest
from fastapi.testclient import TestClient

import backend.main as main_module
import backend.remote_config_router as remote_router_module
from backend.database import _MockSession
from backend.main import app
from backend.security.in_memory_store import fs_list_collection
from backend.vault_config_service import seed_defaults_and_reload_vault


class _FakeCascade:
    def __init__(self, response_text: str = "Valid cascade synthesis") -> None:
        self._text = response_text

    async def generate_completion(self, messages, override_mode=None):  # noqa: ARG002
        return {
            "status": "success",
            "provider": override_mode or "gemma4_local",
            "content": self._text,
        }


def test_cascade_rejects_invalid_schema_bounds_and_disallowed_models(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    asyncio.run(seed_defaults_and_reload_vault(_MockSession()))
    _, std_headers = seed_authenticated_user(username="std_op", email="std@omnis.local", role="STANDARD_USER")
    client = TestClient(app)

    # Extra unknown key (ConfigDict extra="forbid") -> 422
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"prompt": "Hello", "unexpected_field": True},
        ).status_code
        == 422
    )

    # Invalid role -> 422
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"messages": [{"role": "root", "content": "Hello"}]},
        ).status_code
        == 422
    )

    # Too many messages (> 40) -> 422
    too_many = [{"role": "user", "content": f"msg {i}"} for i in range(41)]
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"messages": too_many},
        ).status_code
        == 422
    )

    # Single message exceeding 16,000 chars -> 422
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"prompt": "A" * 16001},
        ).status_code
        == 422
    )

    # Total chars exceeding 48,000 across multiple messages -> 422
    oversized_msgs = [{"role": "user", "content": "B" * 13000} for _ in range(4)]
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"messages": oversized_msgs},
        ).status_code
        == 422
    )

    # Invalid provider mode -> 422
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"prompt": "Hello", "mode": "untrusted_provider"},
        ).status_code
        == 422
    )

    # Unknown / unregistered model -> 400
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"prompt": "Hello", "model": "unregistered-model-x"},
        ).status_code
        == 400
    )

    # PRO-only model requested by STANDARD_USER -> 403
    assert (
        client.post(
            "/api/v1/inference/cascade",
            headers=std_headers,
            json={"prompt": "Hello", "model": "gemini-3.1-pro-preview"},
        ).status_code
        == 403
    )

    # Valid ECO request succeeds & records INFERENCE_USAGE audit entry
    monkeypatch.setattr("backend.app.llm_cascade.get_llm_cascade", lambda: _FakeCascade("Ok response"))
    ok_resp = client.post(
        "/api/v1/inference/cascade",
        headers=std_headers,
        json={"prompt": "Evaluate causal stability", "model": "gemini-3.5-flash", "mode": "gemma4_local"},
    )
    assert ok_resp.status_code == 200
    assert "X-RateLimit-Limit" in ok_resp.headers
    assert "X-RateLimit-Remaining" in ok_resp.headers
    audit_entries = fs_list_collection("audit_logs")
    assert any(entry.get("action") == "INFERENCE_USAGE" for entry in audit_entries)


def test_ocr_and_document_reject_oversized_base64_and_spoofed_mime(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    monkeypatch.setenv("MAX_UPLOAD_DECODED_BYTES", "2048")
    _, headers = seed_authenticated_user(username="ocr_user", email="ocr@omnis.local")
    client = TestClient(app)

    # 1. Oversized Base64 bomb (> 2048 B) -> 413 Request Entity Too Large
    big_png = b"\x89PNG\r\n\x1a\n" + (b"X" * 3000)
    big_b64 = base64.b64encode(big_png).decode("ascii")
    resp_big_ocr = client.post(
        "/api/v1/inference/vision-ocr",
        headers=headers,
        json={"image_base64": big_b64, "mime_type": "image/png"},
    )
    assert resp_big_ocr.status_code == 413

    big_pdf = b"%PDF-1.7\n" + (b"0" * 3000)
    resp_big_doc = client.post(
        "/api/v1/inference/document-extract",
        headers=headers,
        json={"data_base64": base64.b64encode(big_pdf).decode("ascii"), "mime_type": "application/pdf"},
    )
    assert resp_big_doc.status_code == 413

    # 2. Malformed Base64 -> 400
    bad_b64 = client.post(
        "/api/v1/inference/vision-ocr",
        headers=headers,
        json={"image_base64": "!!!not-base64!!!", "mime_type": "image/png"},
    )
    assert bad_b64.status_code == 400

    # 3. Spoofed MIME: PNG magic bytes declared as image/jpeg -> 415
    valid_png_b64 = base64.b64encode(b"\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR").decode("ascii")
    spoof_img = client.post(
        "/api/v1/inference/vision-ocr",
        headers=headers,
        json={"image_base64": valid_png_b64, "mime_type": "image/jpeg"},
    )
    assert spoof_img.status_code == 415

    # 4. Spoofed document MIME: executable MZ header declared as application/pdf -> 415
    mz_b64 = base64.b64encode(b"MZ\x90\x00\x03\x00\x00\x00").decode("ascii")
    spoof_pdf = client.post(
        "/api/v1/inference/document-extract",
        headers=headers,
        json={"data_base64": mz_b64, "mime_type": "application/pdf"},
    )
    assert spoof_pdf.status_code == 415

    # 5. Spoofed SVG/HTML declared as text/plain -> 415
    svg_b64 = base64.b64encode(b"<svg onload='alert(1)'></svg>").decode("ascii")
    spoof_svg = client.post(
        "/api/v1/inference/document-extract",
        headers=headers,
        json={"data_base64": svg_b64, "mime_type": "text/plain"},
    )
    assert spoof_svg.status_code == 415

    # 6. Valid PNG & valid PDF succeed with mocked Vision/Document backend
    async def _mock_generate_raw_text(**_kwargs):
        return "Extrahovaný text", "gemini-3.5-flash", None

    monkeypatch.setattr(remote_router_module.cognitive_service, "generate_raw_text", _mock_generate_raw_text)

    ok_img = client.post(
        "/api/v1/inference/vision-ocr",
        headers=headers,
        json={"image_base64": valid_png_b64, "mime_type": "image/png"},
    )
    assert ok_img.status_code == 200
    assert ok_img.json()["text"] == "Extrahovaný text"

    valid_pdf_b64 = base64.b64encode(b"%PDF-1.7\n1 0 obj\n<<>>\nendobj\n").decode("ascii")
    ok_doc = client.post(
        "/api/v1/inference/document-extract",
        headers=headers,
        json={"data_base64": valid_pdf_b64, "mime_type": "application/pdf", "filename": "../../secret.pdf"},
    )
    assert ok_doc.status_code == 200
    assert ok_doc.json()["filename"] == "secret.pdf"


def test_inference_timeout_returns_504(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    _, headers = seed_authenticated_user(username="slow_user", email="slow@omnis.local")
    monkeypatch.setattr(main_module, "get_inference_timeout_seconds", lambda: 0.05)

    async def _slow_cascade(messages, override_mode=None):  # noqa: ARG001
        await asyncio.sleep(0.3)
        return {"status": "success", "content": "late"}

    monkeypatch.setattr("backend.app.llm_cascade.get_llm_cascade", lambda: type("Slow", (), {"generate_completion": staticmethod(_slow_cascade)})())

    client = TestClient(app)
    resp = client.post(
        "/api/v1/inference/cascade",
        headers=headers,
        json={"prompt": "Trigger timeout"},
    )
    assert resp.status_code == 504


def test_per_user_and_per_ip_rate_limiting_returns_429(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    monkeypatch.setattr("backend.app.llm_cascade.get_llm_cascade", lambda: _FakeCascade("Short"))
    client = TestClient(app)

    # 1. Per-user limit = 2 RPM
    monkeypatch.setenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "2")
    monkeypatch.setenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "20")
    _, user1_headers = seed_authenticated_user(username="rl_user_1", email="rl1@omnis.local")

    assert client.post("/api/v1/inference/cascade", headers=user1_headers, json={"prompt": "req 1"}).status_code == 200
    assert client.post("/api/v1/inference/cascade", headers=user1_headers, json={"prompt": "req 2"}).status_code == 200
    blocked_user = client.post("/api/v1/inference/cascade", headers=user1_headers, json={"prompt": "req 3"})
    assert blocked_user.status_code == 429
    assert "Retry-After" in blocked_user.headers
    assert blocked_user.headers.get("X-RateLimit-Remaining") == "0"

    # 2. Per-IP limit = 2 RPM napříč různými uživateli ze stejné IP
    monkeypatch.setenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "20")
    monkeypatch.setenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "2")
    from backend.security.rate_limit_guard import reset_rate_limiter_for_tests

    reset_rate_limiter_for_tests()
    _, user2_headers = seed_authenticated_user(username="rl_user_2", email="rl2@omnis.local")
    _, user3_headers = seed_authenticated_user(username="rl_user_3", email="rl3@omnis.local")
    _, user4_headers = seed_authenticated_user(username="rl_user_4", email="rl4@omnis.local")

    assert client.post("/api/v1/inference/cascade", headers=user2_headers, json={"prompt": "ip 1"}).status_code == 200
    assert client.post("/api/v1/inference/cascade", headers=user3_headers, json={"prompt": "ip 2"}).status_code == 200
    blocked_ip = client.post("/api/v1/inference/cascade", headers=user4_headers, json={"prompt": "ip 3"})
    assert blocked_ip.status_code == 429


def test_daily_token_quota_enforced_per_user(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    monkeypatch.setenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "50")
    monkeypatch.setenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "50")
    monkeypatch.setenv("RATE_LIMIT_DAILY_TOKENS", "120")

    monkeypatch.setattr("backend.app.llm_cascade.get_llm_cascade", lambda: _FakeCascade("R" * 400))
    _, quota_headers = seed_authenticated_user(username="quota_user", email="quota@omnis.local")

    client = TestClient(app)
    first = client.post("/api/v1/inference/cascade", headers=quota_headers, json={"prompt": "A" * 200})
    assert first.status_code == 200

    second = client.post("/api/v1/inference/cascade", headers=quota_headers, json={"prompt": "B" * 40})
    assert second.status_code == 429
    assert "kvóta tokenů" in second.json()["detail"].lower()
    assert second.headers.get("X-RateLimit-Limit") == "120"
    assert second.headers.get("X-RateLimit-Remaining") == "0"
    retry_after = int(second.headers["Retry-After"])
    assert 1 <= retry_after <= 86400


def test_v3_omnis_process_enforces_input_bounds_and_rate_limit(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    _, headers = seed_authenticated_user(username="v3_rl_user", email="v3rl@omnis.local")
    monkeypatch.setattr("backend.routers.omnis_v3.get_llm_cascade", lambda: _FakeCascade("V3 response"))
    monkeypatch.setenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "2")
    monkeypatch.setenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "20")

    client = TestClient(app)

    # Oversized JSON payload (> 16000 chars) or unknown field -> 422
    assert (
        client.post(
            "/api/v3/omnis/process",
            headers=headers,
            json={"user_input": "X" * 16001},
        ).status_code
        == 422
    )
    assert (
        client.post(
            "/api/v3/omnis/process",
            headers=headers,
            json={"user_input": "Valid query", "unexpected": 1},
        ).status_code
        == 422
    )

    assert (
        client.post(
            "/api/v3/omnis/process",
            headers=headers,
            json={"user_input": "First valid v3 request"},
        ).status_code
        == 200
    )
    assert (
        client.post(
            "/api/v3/omnis/process",
            headers=headers,
            json={"user_input": "Second valid v3 request"},
        ).status_code
        == 200
    )
    limited = client.post(
        "/api/v3/omnis/process",
        headers=headers,
        json={"user_input": "Third request should hit rate limit"},
    )
    assert limited.status_code == 429
    assert "Retry-After" in limited.headers


def test_cognitive_query_and_multi_agent_enforce_limits_and_schemas(
    monkeypatch: pytest.MonkeyPatch,
    seed_authenticated_user: Callable[..., Tuple[object, Dict[str, str]]],
) -> None:
    monkeypatch.setenv("MAX_UPLOAD_DECODED_BYTES", "1024")
    monkeypatch.setenv("RATE_LIMIT_REQUESTS_PER_MINUTE", "2")
    monkeypatch.setenv("RATE_LIMIT_IP_REQUESTS_PER_MINUTE", "20")
    _, headers = seed_authenticated_user(username="cog_ma_user", email="cogma@omnis-security.org")
    client = TestClient(app)

    # 1. Oversized QueryRequest.query (> 16000 chars) -> 422
    assert (
        client.post(
            "/api/query",
            headers=headers,
            json={"query": "Q" * 16001},
        ).status_code
        == 422
    )

    # 2. Spoofed MZ binary masquerading as image/jpeg -> 415
    mz_b64 = base64.b64encode(b"MZ\x90\x00\x03\x00\x00\x00").decode("ascii")
    assert (
        client.post(
            "/api/query",
            headers=headers,
            json={"query": "Analyze image", "image_data": mz_b64, "image_mime": "image/jpeg"},
        ).status_code
        == 415
    )

    # 3. Oversized attachment in /api/query (> 1024 B) -> 413
    big_png = b"\x89PNG\r\n\x1a\n" + (b"Z" * 1500)
    assert (
        client.post(
            "/api/query",
            headers=headers,
            json={
                "query": "Analyze big image",
                "image_data": base64.b64encode(big_png).decode("ascii"),
                "image_mime": "image/png",
            },
        ).status_code
        == 413
    )

    # 4. /api/multi-agent/deliberate schema alignment + per-user rate limit (2 RPM)
    async def _no_raw(**_kwargs):
        return "", None, "offline"

    monkeypatch.setattr("backend.multi_agent_orchestrator.cognitive_service.generate_raw_text", _no_raw)
    monkeypatch.setattr("backend.multi_agent_orchestrator.get_llm_cascade", lambda: _FakeCascade('{"perspectives":[{"agent_id":"architect","agent_name":"Architekt","role_description":"Arch","stance":"SUPPORT","argumentation":"OK","confidence":0.9,"key_recommendation":"Keep","risk_factor":0.1}],"synthesis_action":"Proceed","deliberation_summary":"OK"}'))

    ok_1 = client.post("/api/multi-agent/deliberate", headers=headers, json={"query": "First deliberation"})
    assert ok_1.status_code == 200
    body_1 = ok_1.json()
    assert "perspectives" in body_1 and len(body_1["perspectives"]) == 1
    assert "penalized_dimensions" in body_1
    assert body_1["deliberation_summary"] == "OK"

    ok_2 = client.post("/api/multi-agent/deliberate", headers=headers, json={"query": "Second deliberation"})
    assert ok_2.status_code == 200

    blocked_3 = client.post("/api/multi-agent/deliberate", headers=headers, json={"query": "Third deliberation"})
    assert blocked_3.status_code == 429
    assert "Retry-After" in blocked_3.headers


