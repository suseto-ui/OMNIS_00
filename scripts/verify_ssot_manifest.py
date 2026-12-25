#!/usr/bin/env python3
"""
O.M.N.I.S. APEX v4.6.0-GA — Fail-Closed SSOT Manifest Verifier.
Verifies 1:1 parity between backend/config/omnis_manifest.json and:
  - backend/vault_config_service.py
  - backend/security/rate_limit_guard.py
  - backend/app/llm_cascade.py
  - backend/schemas/ssot.py
  - app/src/main/java/com/example/api/GeminiModelPricing.kt
  - app/src/main/java/com/example/gateway/HttpResponseTelemetry.kt
  - app/src/main/java/com/example/ui/OmnisNavigationState.kt
  - app/src/main/java/com/example/ui/OmnisViewModel.kt
  - README.md

Exits with status code 1 on any mismatch (fail-closed).
Uses Python standard library only.
"""

from __future__ import annotations

import ast
import json
import re
import sys
from pathlib import Path
from typing import Any, Dict, List, Set

ROOT = Path(__file__).resolve().parents[1]
MANIFEST_PATH = ROOT / "backend" / "config" / "omnis_manifest.json"


def _read(rel_path: str) -> str:
    p = ROOT / rel_path
    if not p.is_file():
        raise FileNotFoundError(f"Missing required SSOT file: {rel_path}")
    return p.read_text(encoding="utf-8")


def _extract_python_assigned_value(source: str, var_name: str) -> Any:
    tree = ast.parse(source)
    for node in tree.body:
        if isinstance(node, ast.Assign):
            for tgt in node.targets:
                if isinstance(tgt, ast.Name) and tgt.id == var_name:
                    return ast.literal_eval(node.value)
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name) and node.target.id == var_name:
            if node.value is not None:
                return ast.literal_eval(node.value)
    raise ValueError(f"Symbol {var_name!r} not found as literal assignment")


def _check_manifest_structure(manifest: Dict[str, Any], errors: List[str]) -> None:
    models = manifest.get("models") or []
    if len(models) != 4:
        errors.append(f"manifest.models must contain exactly 4 canonical cloud models, got {len(models)}")
    eco_defaults = [m["model_id"] for m in models if m.get("is_default_eco")]
    pro_defaults = [m["model_id"] for m in models if m.get("is_default_pro")]
    if eco_defaults != ["gemini-3.5-flash-lite"]:
        errors.append(f"manifest default eco model mismatch: {eco_defaults}")
    if pro_defaults != ["gemini-3.8-flash"]:
        errors.append(f"manifest default pro model mismatch: {pro_defaults}")
    nav = manifest.get("navigation_routes") or {}
    user_tabs = nav.get("user_tabs") or []
    admin_tabs = nav.get("admin_tabs") or []
    if len(user_tabs) != nav.get("user_count") or len(admin_tabs) != nav.get("admin_count"):
        errors.append("manifest.navigation_routes counts do not match tab lists")
    if len(set(user_tabs) | set(admin_tabs)) != nav.get("total_count"):
        errors.append("manifest.navigation_routes total_count does not match unique union")
    if set(user_tabs) & set(admin_tabs):
        errors.append(f"manifest.navigation_routes overlap: {sorted(set(user_tabs) & set(admin_tabs))}")


def _check_vault_config_service(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("backend/vault_config_service.py")
    expected_ids = {m["model_id"] for m in manifest["models"]}
    default_models = _extract_python_assigned_value(src, "DEFAULT_MODELS")
    actual_ids = {str(m["model_id"]) for m in default_models}
    if actual_ids != expected_ids:
        errors.append(f"vault_config_service.DEFAULT_MODELS mismatch: actual={sorted(actual_ids)} expected={sorted(expected_ids)}")

    # Check disallowed legacy models
    disallowed_match = re.search(r"DISALLOWED_LEGACY_MODEL_IDS\s*=\s*frozenset\((\{[^}]+\})\)", src)
    if not disallowed_match:
        errors.append("vault_config_service.DISALLOWED_LEGACY_MODEL_IDS not found")
    else:
        actual_disallowed = set(ast.literal_eval(disallowed_match.group(1)))
        expected_disallowed = set(manifest["disallowed_legacy_models"])
        missing = sorted(expected_disallowed - actual_disallowed)
        if missing:
            errors.append(f"vault_config_service.DISALLOWED_LEGACY_MODEL_IDS missing: {missing}")

    # Verify conservative gemini-3.8-flash upper-bound rate and no legacy preferred_model
    for needle in ("0.00000150", "0.00000750", '"eco_baseline_model": "gemini-3.8-flash"'):
        if needle not in src:
            errors.append(f"vault_config_service.py missing required pricing/baseline token: {needle}")
    if '"preferred_model": "gemini-3.5-flash"' in src:
        errors.append("vault_config_service.py still uses retired preferred_model 'gemini-3.5-flash'")
    if "gemini-3.1-pro-preview" in src:
        errors.append("vault_config_service.py still references retired 'gemini-3.1-pro-preview'")


def _check_rate_limit_guard(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("backend/security/rate_limit_guard.py")
    expected_ids = {m["model_id"] for m in manifest["models"]}
    actual_whitelist = set(_extract_python_assigned_value(src, "DEFAULT_MODEL_WHITELIST"))
    if actual_whitelist != expected_ids:
        errors.append(
            f"rate_limit_guard.DEFAULT_MODEL_WHITELIST mismatch: actual={sorted(actual_whitelist)} expected={sorted(expected_ids)}"
        )

    scopes = manifest["retry_after_scopes"]
    checks = {
        "RETRY_AFTER_BURST_MIN_SEC": scopes["BURST"]["min_seconds"],
        "RETRY_AFTER_BURST_MAX_SEC": scopes["BURST"]["max_seconds"],
        "RETRY_AFTER_DAILY_MIN_SEC": scopes["DAILY_QUOTA"]["min_seconds"],
        "RETRY_AFTER_DAILY_MAX_SEC": scopes["DAILY_QUOTA"]["max_seconds"],
        "DEFAULT_429_RETRY_AFTER_SEC": scopes["DAILY_QUOTA"]["default_429_seconds"],
    }
    for const_name, expected_val in checks.items():
        actual_val = _extract_python_assigned_value(src, const_name)
        if actual_val != expected_val:
            errors.append(f"rate_limit_guard.{const_name}={actual_val}, expected {expected_val}")

    for needle in ("0.00000150", "0.00000750", "X-Omnis-Retry-Scope"):
        if needle not in src:
            errors.append(f"rate_limit_guard.py missing required token: {needle}")


def _check_llm_cascade(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("backend/app/llm_cascade.py")
    scopes = manifest["retry_after_scopes"]
    burst = scopes["BURST"]
    for const_name, expected_val in (
        ("RETRY_AFTER_BURST_MIN_SECONDS", float(burst["min_seconds"])),
        ("RETRY_AFTER_BURST_MAX_SECONDS", float(burst["max_seconds"])),
        ("DEFAULT_429_RETRY_AFTER_SECONDS", float(burst["default_429_seconds"])),
    ):
        actual_val = float(_extract_python_assigned_value(src, const_name))
        if actual_val != expected_val:
            errors.append(f"llm_cascade.{const_name}={actual_val}, expected {expected_val}")

    gemini_fallbacks = set(_extract_python_assigned_value(src, "DEFAULT_GEMINI_FALLBACK_MODELS"))
    groq_model = _extract_python_assigned_value(src, "DEFAULT_GROQ_MODEL")
    or_model = _extract_python_assigned_value(src, "DEFAULT_OPENROUTER_MODEL")
    actual_ids = gemini_fallbacks | {groq_model, or_model}
    expected_ids = {m["model_id"] for m in manifest["models"]}
    if actual_ids != expected_ids:
        errors.append(f"llm_cascade canonical models mismatch: actual={sorted(actual_ids)} expected={sorted(expected_ids)}")

    if '"retry_scope"' not in src:
        errors.append("llm_cascade.py tier_attempts entries missing 'retry_scope' field")


def _check_ssot_schemas(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("backend/schemas/ssot.py")
    gk = manifest["gatekeeper_g1_g6"]
    for const_name, expected_val in (
        ("SHANNON_ENTROPY_WARNING_THRESHOLD", gk["shannon_entropy_nominal_max"]),
        ("SHANNON_ENTROPY_BIFURCATION_LIMIT", gk["shannon_entropy_blocked_min"]),
        ("STRESS_TENSOR_SIGMA_HARD_LIMIT", gk["stress_tensor_sigma_hard_limit"]),
    ):
        actual_val = float(_extract_python_assigned_value(src, const_name))
        if actual_val != float(expected_val):
            errors.append(f"ssot.{const_name}={actual_val}, expected {expected_val}")
    if "retry_scope" not in src:
        errors.append("backend/schemas/ssot.py TierAttemptTelemetry missing 'retry_scope'")
    if '"gemini-3.5-flash"' in src or '"gemini-3.1-pro-preview"' in src:
        errors.append("backend/schemas/ssot.py still references retired model defaults")


def _check_android_pricing(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("app/src/main/java/com/example/api/GeminiModelPricing.kt")
    if f'GEMINI_38_FLASH_PRICE_DOUBLING_DATE = "{manifest["release"]["pricing_effective_date"]}"' not in src:
        errors.append("GeminiModelPricing.kt pricing effective date mismatch")
    for model in manifest["models"]:
        mid = model["model_id"]
        pr = model["pricing_usd_per_1m"]
        inp = f"{pr['input']:.2f}" if pr["input"] > 0 else "0.0"
        out = f"{pr['output']:.2f}" if pr["output"] > 0 else "0.0"
        if f'"{mid}"' not in src:
            errors.append(f"GeminiModelPricing.kt missing model '{mid}'")
            continue
        pattern = re.compile(rf'ModelPricingSpec\(\s*"{re.escape(mid)}"\s*,\s*([0-9.]+)\s*,\s*([0-9.]+)(?:\s*,\s*([0-9.]+|null))?\s*\)')
        m = pattern.search(src)
        if not m:
            errors.append(f"GeminiModelPricing.kt could not parse ModelPricingSpec for '{mid}'")
            continue
        if float(m.group(1)) != float(inp) or float(m.group(2)) != float(out):
            errors.append(
                f"GeminiModelPricing.kt pricing mismatch for '{mid}': actual=({m.group(1)}, {m.group(2)}) expected=({inp}, {out})"
            )
        expected_cached = pr.get("cached_input")
        actual_cached = None if m.group(3) in (None, "null") else float(m.group(3))
        if expected_cached != actual_cached:
            errors.append(
                f"GeminiModelPricing.kt cached_input mismatch for '{mid}': actual={actual_cached} expected={expected_cached}"
            )


def _check_android_telemetry(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("app/src/main/java/com/example/gateway/HttpResponseTelemetry.kt")
    burst = manifest["retry_after_scopes"]["BURST"]
    daily = manifest["retry_after_scopes"]["DAILY_QUOTA"]
    required_constants = {
        "BURST_MIN_RETRY_AFTER_SEC": f"{burst['min_seconds']}L",
        "BURST_MAX_RETRY_AFTER_SEC": f"{burst['max_seconds']}L",
        "DAILY_QUOTA_MIN_RETRY_AFTER_SEC": f"{daily['min_seconds']}L",
        "DAILY_QUOTA_MAX_RETRY_AFTER_SEC": f"{daily['max_seconds']:,}L".replace(",", "_"),
        "DEFAULT_429_RETRY_AFTER_SEC": f"{daily['default_429_seconds']}L",
    }
    for name, expected_lit in required_constants.items():
        if f"const val {name} = {expected_lit}" not in src:
            errors.append(f"HttpResponseTelemetry.kt missing or mismatched constant: const val {name} = {expected_lit}")
    if "retryScope" not in src:
        errors.append("HttpResponseTelemetry.kt missing 'retryScope' telemetry field")


def _check_android_navigation(manifest: Dict[str, Any], errors: List[str]) -> None:
    nav_src = _read("app/src/main/java/com/example/ui/OmnisNavigationState.kt")
    enum_match = re.search(r"enum class OmnisTab\s*\{([^}]+)\}", nav_src)
    if not enum_match:
        errors.append("Could not parse OmnisTab enum from OmnisNavigationState.kt")
        return
    actual_tabs: Set[str] = {tok.strip() for tok in enum_match.group(1).split(",") if tok.strip()}
    expected_user = set(manifest["navigation_routes"]["user_tabs"])
    expected_admin = set(manifest["navigation_routes"]["admin_tabs"])
    expected_all = expected_user | expected_admin
    if actual_tabs != expected_all:
        errors.append(
            f"OmnisTab mismatch: extra={sorted(actual_tabs - expected_all)} missing={sorted(expected_all - actual_tabs)}"
        )

    vm_src = _read("app/src/main/java/com/example/ui/OmnisViewModel.kt")
    fn_match = re.search(r"private fun isAdminOnlyTab\([^)]*\): Boolean\s*=\s*([^}]+?)\n\s*fun setTab", vm_src, re.S)
    if not fn_match:
        errors.append("Could not parse isAdminOnlyTab() from OmnisViewModel.kt")
    else:
        actual_admin = set(re.findall(r"OmnisTab\.([A-Z0-9_]+)", fn_match.group(1)))
        if actual_admin != expected_admin:
            errors.append(
                f"OmnisViewModel.isAdminOnlyTab mismatch: actual={sorted(actual_admin)} expected={sorted(expected_admin)}"
            )


def _check_readme(manifest: Dict[str, Any], errors: List[str]) -> None:
    src = _read("README.md")
    required_tokens = [
        f"v{manifest['release']['version']}",
        "gemini-3.5-flash-lite",
        "gemini-3.8-flash",
        "llama-3.3-70b-versatile",
        "openrouter/free",
        "$1.50/$7.50",
        "$0.15",
        "[5, 300]",
        "[5, 86400]",
        str(manifest["navigation_routes"]["total_count"]),
    ]
    for token in required_tokens:
        if token not in src:
            errors.append(f"README.md missing SSOT token: {token}")


def _check_version_drift_across_artifacts(manifest: Dict[str, Any], errors: List[str]) -> None:
    expected_version = str(manifest["release"]["version"])
    expected_tag = f"v{expected_version}"

    # 1. GitHub Actions workflows
    for wf_path in (".github/workflows/deploy.yml", ".github/workflows/production-ci-cd.yml"):
        src = _read(wf_path)
        if expected_tag not in src and expected_version not in src:
            errors.append(f"{wf_path} missing expected release version '{expected_tag}'")

    # 2. AI Studio platform metadata.json
    meta = json.loads(_read("metadata.json"))
    desc = str(meta.get("description") or "")
    if expected_tag not in desc:
        errors.append(f"metadata.json description missing expected release version '{expected_tag}'")

    # 3. Topology graph JSON
    topo = json.loads(_read("_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json"))
    topo_ver = str(topo.get("topology_version") or "")
    if topo_ver != expected_version:
        errors.append(
            f"_OMNIS_VAULT/00_TOPOLOGY_GRAPH.json topology_version={topo_ver!r}, expected {expected_version!r}"
        )

    # 4. README.md headline + body check (prevent stale active v4.5.0-GA headline and 0001 -> 0004 chain)
    readme_full = _read("README.md")
    readme_head = "\n".join(readme_full.splitlines()[:15])
    if expected_tag not in readme_head:
        errors.append(f"README.md top header missing expected active release tag '{expected_tag}'")
    if "v4.5.0-GA" in readme_head:
        errors.append("README.md top header still lists retired active version 'v4.5.0-GA'")
    if "0001 -> 0004" in readme_full or "0001 → 0004" in readme_full:
        errors.append("README.md body still contains outdated migration range '0001 -> 0004'")

    # 5. DOCUMENTATION.md release tag check
    doc_src = _read("DOCUMENTATION.md")
    if expected_tag not in doc_src:
        errors.append(f"DOCUMENTATION.md missing expected release version '{expected_tag}'")

    # 6. AkgeTensorKernel.kt and backend/app/llm_cascade.py version banners
    akge_head = "\n".join(_read("app/src/main/java/com/example/engine/AkgeTensorKernel.kt").splitlines()[:115])
    if expected_tag not in akge_head:
        errors.append(f"AkgeTensorKernel.kt header missing expected release version '{expected_tag}'")
    cascade_head = "\n".join(_read("backend/app/llm_cascade.py").splitlines()[:10])
    if expected_tag not in cascade_head:
        errors.append(f"backend/app/llm_cascade.py header missing expected release version '{expected_tag}'")


def main() -> int:
    errors: List[str] = []
    if not MANIFEST_PATH.is_file():
        print(f"FAIL: Missing manifest file: {MANIFEST_PATH}", file=sys.stderr)
        return 1

    try:
        manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    except json.JSONDecodeError as exc:
        print(f"FAIL: Invalid JSON in {MANIFEST_PATH}: {exc}", file=sys.stderr)
        return 1

    _check_manifest_structure(manifest, errors)
    _check_vault_config_service(manifest, errors)
    _check_rate_limit_guard(manifest, errors)
    _check_llm_cascade(manifest, errors)
    _check_ssot_schemas(manifest, errors)
    _check_android_pricing(manifest, errors)
    _check_android_telemetry(manifest, errors)
    _check_android_navigation(manifest, errors)
    _check_readme(manifest, errors)
    _check_version_drift_across_artifacts(manifest, errors)

    if errors:
        print(f"FAIL: SSOT manifest verification detected {len(errors)} drift issue(s):", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    print(
        f"PASS: SSOT manifest v{manifest['release']['version']} verified "
        f"(models={len(manifest['models'])}, routes={manifest['navigation_routes']['total_count']}, 0 drift issues)."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
