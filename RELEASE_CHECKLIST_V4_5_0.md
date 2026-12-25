> **DEPRECATED_HISTORICAL_DOC_V4_5** — Tento checklist popisuje historické vydání `v4.5.0-GA` / `v4.5.0-rc1` (vč. migrací `0001 -> 0004`) a **nesmí** být použit jako aktivní release checklist. Aktuální SSOT pro **`v4.6.0-GA`** je v `README.md`, `DOCUMENTATION.md` a `backend/config/omnis_manifest.json`.

# RELEASE CHECKLIST — OMNIS by Suseto (`v4.5.0-GA` — HISTORICKÝ)

Cílová aplikace: `com.aistudio.omnis.app.bnndfx` (`versionCode = 450`, `versionName = "4.5.0"`, Room `v19`, SQLCipher).

## 1. Podepsané APK/AAB sestavení (CI i lokálně)

1. Zkontrolujte GitHub Secrets pro podpis:
   - `OMNIS_KEYSTORE_BASE64`
   - `OMNIS_KEYSTORE_PASSWORD`
   - `OMNIS_KEY_ALIAS`
   - `OMNIS_KEY_PASSWORD`
   - `OMNIS_BACKEND_URL` (výchozí `https://omnisbysuseto.duckdns.org`)
2. Ověřte artefakty běhu pipeline (`.github/workflows/deploy.yml` a `.github/workflows/production-ci-cd.yml`):
   - `SIGNING_STATUS.txt` obsahuje `SIGNING_STATUS=SIGNED`, `KEYSTORE_PRESENT=true`, `R8_MINIFICATION=ENABLED`.
   - Soubory nemají prefix `UNSIGNED-DEBUG-`.
   - Ověřte integritu kontrolních součtů:
     ```bash
     cd release-artifacts && sha256sum -c SHA256SUMS.txt
     ```
3. Lokální ověření podepsaného buildu (pouze pokud máte release keystore mimo Git):
   ```bash
   export OMNIS_KEYSTORE_FILE="/cesta/k/omnis-release.jks"
   ./gradlew :app:bundleRelease :app:assembleRelease -POMNIS_BACKEND_URL=https://omnisbysuseto.duckdns.org --no-daemon
   ```

## 2. Kontrola SHA-1 release certifikátu pro Google Sign-In OAuth

1. Vypište otisk SHA-1 z release keystore (nikdy nepublikujte hesla do chatu/logu):
   ```bash
   keytool -list -v -keystore /cesta/k/omnis-release.jks -alias "$OMNIS_KEY_ALIAS" | grep -E "SHA1:|SHA256:"
   ```
2. V Google Cloud Console -> *APIs & Services -> Credentials* ověřte Android OAuth 2.0 Client ID pro:
   - Package name: `com.aistudio.omnis.app.bnndfx`
   - SHA-1 fingerprint odpovídá přesně výpisu výše (a pokud používáte Play App Signing, doplňte i SHA-1 z *Google Play Console -> Setup -> App signing*).

## 3. Upgrade-in-place test (migrace šifrované Room DB na v19)

1. Nainstalujte předchozí produkční APK se starší verzí Room DB.
2. Přihlaste se, vytvořte minimálně 1 vlákno, 1 cíl a 1 záznam v `omnis_sync_outbox`.
3. Bez odinstalace nainstalujte nové podepsané `v4.5.0-GA` APK (`adb install -r Omnis-release.apk`).
4. Ověřte:
   - Aplikace se spustí bez pádu (`SQLCipher` migrace na `v19`).
   - Existující konverzace a cíle jsou zachovány.
   - Z lokálního úložiště byly odstraněny staré položky `custom_gemini_key_1..3` (Zero-Secret klient).

## 4. Ruční field test na reálném telefonu

| Scénář | Očekávaný výsledek | Stav |
| :--- | :--- | :---: |
| Režim letadlo -> odeslání zprávy -> obnova sítě | Záznam čeká v `omnis_sync_outbox`, po obnově sítě jej `OmnisBatchSyncWorker` odešle bez duplicit | `UNVERIFIED_ENV` |
| Zabití aplikace na pozadí / Doze mode | Po návratu se načtou vlákna z šifrované DB i backendu bez ztráty přihlášení | `UNVERIFIED_ENV` |
| Rotace obrazovky během probíhajícího dotazu | Dotaz se neztratí ani nezduplikuje, UI zůstane responzivní | `UNVERIFIED_ENV` |
| Role `STANDARD_USER` | Vidí přesně 18 povolených `OmnisTab` tras, nedostane se do admin sekce (`403`/`401` na API) | `UNVERIFIED_ENV` |
| Role `ADMIN_OPERATOR` | Vidí všech 26 `OmnisTab` tras včetně Server Vault a auditu `zk_audit_ledger` | `UNVERIFIED_ENV` |
| GDPR export & smazání účtu | `GET /api/user/export` vrátí JSON bez hesel/secretů; `DELETE /api/user/account?confirm=true` smaže profil/vlákna a zachová řetězec `zk_audit_ledger` | `UNVERIFIED_ENV` |
| Hlasový vstup (`RECORD_AUDIO`) | Průvodce oprávněními i `SpeechToTextManager` / `SpeechController` zobrazí rationale, respektují zamítnutí bez `SecurityException` a při trvalém zamítnutí nabídnou nastavení aplikace | `UNVERIFIED_ENV` |
| `HTTP 429` denní kvóta (`Retry-After`) | Hodnota `Retry-After` nad `300` s (až `86400` s) se neořezává a zobrazuje přesný sdílený odpočet v jističi | `UNVERIFIED_ENV` |
| `/download/apk` & ElectricSQL `/v1/shape*` | `/download/apk` v produkci bez JWT vrátí `401` a nikdy neservíruje `app-debug.apk`; `/v1/shape*` projde přes Caddy na `electric:3000` | `UNVERIFIED_ENV` |

## 5. První zkušební release tag (`v4.5.0-rc1`)

Poznámka: workflow `.github/workflows/deploy.yml` nyní automaticky označuje tagy obsahující `-` (např. `v4.5.0-rc1`) jako `prerelease: true`. Před tagováním ověřte `alembic upgrade head` (`0001` → `0004` s `alembic_version.version_num` `VARCHAR(64)` a bez `alembic/__init__.py`), spusťte `python3 -B -m py_compile` a `./scripts/pre_deletion_gate.sh`, případně přepočítejte SHA-256 v `_OMNIS_VAULT/` po dalších úpravách.

```bash
git tag -a v4.5.0-rc1 -m "OMNIS APEX v4.5.0-rc1 release candidate"
git push origin v4.5.0-rc1
python3 scripts/uat_live_smoke.py --base-url https://omnisbysuseto.duckdns.org
```
