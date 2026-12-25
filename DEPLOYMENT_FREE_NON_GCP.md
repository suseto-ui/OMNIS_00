> **DEPRECATED_HISTORICAL_DOC_V4_5** — Tento soubor popisuje historické vydání `v4.5.0-GA` a **nesmí** být použit jako zdroj pravdy pro produkční nasazení. Aktuální SSOT dokumentace pro **`v4.6.0-GA`** je v `README.md`, `DOCUMENTATION.md` a `backend/config/omnis_manifest.json`.

# OMNIS by Suseto (O.M.N.I.S. APEX v4.5.0-GA — HISTORICKÝ MANUÁL) — Zero-Cost ($0/měsíc) OCI & Server Vault Manual

Tento manuál obsahuje kompletní postup pro prvotní i idempotentní aktualizované nasazení na **Oracle Cloud Always Free (OCI)**, nastavení bezplatné domény, generování kryptografických klíčů včetně šifrovaného **Server Vaultu** (`VAULT_MASTER_KEY`) a konfiguraci CI/CD. Všechny názvy služeb, proměnných prostředí, tříd, endpointů i skriptů jsou ověřeny proti aktuálnímu kódu verze `4.5.0-GA`.

---

## Přehled architektury, stavu přechodu a nulových nákladů ($0/měsíc)

| Vrstva systému | Původní služba | Produkční $0/měsíc architektura (`v4.5.0-GA`) | Stav v kódu & odkaz |
| :--- | :--- | :--- | :--- |
| **Cloud Server & DB** | Spravovaná cloudová DB | **Oracle Cloud Always Free ARM Ampere A1** (2 OCPU, 12 GB RAM, 100–200 GB disk) + **PostgreSQL 17 (`pgvector` + `Apache AGE` + `pgcrypto`)** | **100% připraveno** (`docker-compose.yml` služba `db`, sjednocený `backend/main.py`) · [oracle.com/europe/cloud/free](https://www.oracle.com/europe/cloud/free/) |
| **Realtime Sync** | Proprietární NoSQL sync | **ElectricSQL 1.8.1** (self-hosted nad PostgreSQL WAL) + **Room v19 SQLCipher AES-256 Cache/Outbox** | **100% připraveno** (`omnis_electric` + `omnis_sync_outbox`) · [electric-sql.com](https://electric-sql.com/) |
| **Doména & HTTPS** | Spravovaný Load Balancer | **DuckDNS** (zdarma subdoména) + **Caddy 2** (automatický Let's Encrypt TLS) | **100% připraveno** (`Caddyfile` s výchozím `omnisbysuseto.duckdns.org` přepsatelným přes `DOMAIN_NAME`) · [duckdns.org](https://www.duckdns.org/) |
| **Server Vault & LLM Kaskáda** | Lokální klíče v klientovi / placené API | **Zero-Secret APK + PostgreSQL `secret_vault`** (`VAULT_MASTER_KEY` AES-GCM) -> **Groq -> Gemini -> OpenRouter** | **100% připraveno** (`backend/vault_config_service.py`, `backend/app/llm_cascade.py`) |
| **Android Client Auth & Proxy** | Lokální SDK klíče | **Pre-Auth Gate (`GET /api/v1/client-gate`) -> JWT / Google Sign-In (`POST /api/auth/login`, `/register`, `/google`) -> `GET /api/v1/config/bootstrap`** | **100% připraveno** (`app/build.gradle.kts`, `OmnisAuthService.kt`, `DynamicRuntimeConfigManager.kt`) |
| **CI/CD & Analýza** | Cloud Build + placená analýza | **GitHub Actions** (`production-ci-cd.yml`, `deploy.yml`) + **SonarQube Cloud Free** | **100% připraveno** · [sonarcloud.io](https://sonarcloud.io/) |

---

## Krok 1: Vygenerování SSH klíčů na vašem lokálním počítači

Před vytvořením virtuálního serveru si vygenerujte moderní `ed25519` SSH klíč, kterým se budete přihlašovat na server i přes GitHub Actions / skripty nasazení:

```bash
#!/usr/bin/env bash
set -euo pipefail

mkdir -p "$HOME/.ssh"
chmod 700 "$HOME/.ssh"
ssh-keygen -t ed25519 -C "omnis-apex-oci-deploy" -f "$HOME/.ssh/omnis_oci_ed25519" -N ""
chmod 600 "$HOME/.ssh/omnis_oci_ed25519"
chmod 644 "$HOME/.ssh/omnis_oci_ed25519.pub"

echo "=== VEREJNY KLIC (vlozte do Oracle Cloud pri tvorbe VM) ==="
cat "$HOME/.ssh/omnis_oci_ed25519.pub"
```

---

## Krok 2: Založení Oracle Cloud Always Free účtu a ARM Ampere A1 VM

1. **Registrace účtu:**
   - Otevřete [https://www.oracle.com/europe/cloud/free/](https://www.oracle.com/europe/cloud/free/) a klikněte na **Start for free**.
   - **Home Region (kritické pro GDPR a latenci z ČR):** Zvolte **Germany Central (Frankfurt)** (`eu-frankfurt-1`) nebo **Netherlands Northwest (Amsterdam)** (`eu-amsterdam-1`). Domovský region nelze později změnit.
   - Ověřte identitu platební kartou (Oracle provede pouze dočasnou autorizaci ~1 EUR, kterou vrátí; dokud účet ručně nepovýšíte na *Pay As You Go*, nic nenaúčtuje).
2. **Vytvoření virtuálního serveru (Compute Instance):**
   - V OCI Konzoli otevřete menu vlevo nahoře: **Compute -> Instances -> Create instance**.
   - **Name:** `omnis-apex-core-01`
   - **Image and shape -> Edit:**
     - **Image:** Klikněte *Change image* -> vyberte **Canonical Ubuntu** -> verze **24.04 Minimal aarch64** (ARM64).
     - **Shape:** Klikněte *Change shape* -> vyberte **Ampere** -> zaškrtněte **VM.Standard.A1.Flex** -> nastavte **2 OCPUs** a **12 GB memory** (hluboko v limitu Always Free: 4 OCPU + 24 GB RAM zdarma 24/7).
   - **Networking:** Ponechte výchozí VCN a zaškrtněte **Assign a public IPv4 address**.
   - **Add SSH keys:** Vyberte *Paste public keys* a vložte obsah souboru `~/.ssh/omnis_oci_ed25519.pub` z Kroku 1.
   - **Boot volume:** Zaškrtněte *Specify a custom boot volume size* a zadejte **100 GB** (Always Free povoluje až 200 GB zdarma).
   - Klikněte na **Create** a poznamenejte si **Public IP address** (např. `130.61.xxx.xxx`).
   - *Tip při hlášce "Out of capacity":* Změňte *Availability Domain* (`AD-1`, `AD-2`, `AD-3`) v sekci Placement.

---

## Krok 3: Otevření portů 80 a 443 v Oracle Cloud VCN Firewallu

Oracle Cloud blokuje HTTP (`80`) a HTTPS (`443`) na dvou úrovních — v cloudovém VCN Security Listu a uvnitř Ubuntu `iptables`. Porty `5432`, `3000` a `8000` z internetu neotvírejte (jsou v `docker-compose.yml` navázány pouze na `127.0.0.1` a veškerý veřejný provoz jde bezpečně přes Caddy na `443`).

1. V detailu instance `omnis-apex-core-01` klikněte na odkaz u **Subnet** (např. `subnet-xxxxxxxx`).
2. Klikněte na **Default Security List for vcn-xxxxxxxx** -> **Add Ingress Rules**.
3. Přidejte dvě pravidla:
   - **Pravidlo 1 (HTTP pro Let's Encrypt ACME):** Source CIDR `0.0.0.0/0`, IP Protocol `TCP`, Destination Port Range `80`.
   - **Pravidlo 2 (HTTPS pro O.M.N.I.S. API & ElectricSQL):** Source CIDR `0.0.0.0/0`, IP Protocol `TCP`, Destination Port Range `443`.
4. Klikněte **Add Ingress Rules**.

---

## Krok 4: Získání bezplatné domény (DuckDNS) pro automatické HTTPS

Android zakazuje nešifrovaný HTTP provoz. Doména DuckDNS umožní kontejneru `caddy` automaticky vystavit platný Let's Encrypt TLS certifikát (bez potřeby speciálního DNS pluginu).

1. Otevřete [https://www.duckdns.org/](https://www.duckdns.org/) a přihlaste se přes GitHub nebo Google účet.
2. Zkopírujte svůj **token** z horní části stránky (`DUCKDNS_TOKEN`).
3. Do pole **sub domain** zadejte `omnisbysuseto` (nebo vlastní subdoménu) a klikněte **add domain** -> vznikne `omnisbysuseto.duckdns.org`.
4. Do pole **current ip** vložte **Public IPv4 adresu** svého OCI serveru z Kroku 2 a klikněte **update ip**.

---

## Krok 5: Získání bezplatných API klíčů pro Server Vault ($0)

Klíče se **nikdy nevkládají do mobilního APK**. Uloží se do `.env` na serveru (při prvním startu se automaticky naimportují do šifrované PostgreSQL tabulky `secret_vault`) nebo je lze kdykoli přidat či rotovat živě přímo v aplikaci v **Admin Hub -> Server Vault** (`POST /api/v1/admin/vault/keys`):

1. **GroqCloud (Tier 1 — ultra-rychlá inference zdarma):** [https://console.groq.com/keys](https://console.groq.com/keys) -> `GROQ_API_KEY`.
2. **Gemini API (Tier 2 — podpora více klíčů pro automatickou rotaci):** [https://aistudio.google.com/apikey](https://aistudio.google.com/apikey) -> `GEMINI_API_KEY`, volitelně `GEMINI_API_KEY_2`, `GEMINI_API_KEY_3` (nebo čárkou oddělený seznam `GEMINI_API_KEYS`).
3. **OpenRouter (Tier 3 — záložní router `:free` modelů):** [https://openrouter.ai/settings/keys](https://openrouter.ai/settings/keys) -> `OPENROUTER_API_KEY`.

---

## Krok 6: Inicializace OCI Serveru (Docker, Firewall & Klonování Repozitáře)

Připojte se přes SSH na váš OCI server (nahraďte `<OCI_PUBLIC_IP>` skutečnou IP adresou):

```bash
ssh -i "$HOME/.ssh/omnis_oci_ed25519" ubuntu@<OCI_PUBLIC_IP>
```

Na serveru spusťte:

```bash
#!/usr/bin/env bash
set -euo pipefail

# 1. Aktualizace systemu a zakladni nastroje
sudo apt-get update && sudo apt-get upgrade -y
sudo apt-get install -y ca-certificates curl git iptables-persistent openssl

# 2. Instalace oficialniho Docker Engine a Docker Compose v2 (ARM64)
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo \
  "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/ubuntu \
  $(. /etc/os-release && echo "$VERSION_CODENAME") stable" | \
  sudo tee /etc/apt/sources.list.d/docker.list > /dev/null
sudo apt-get update
sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin
sudo usermod -aG docker "$USER"

# 3. Otevreni portu 80 a 443 v OCI Ubuntu iptables
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 80 -j ACCEPT
sudo iptables -I INPUT 6 -m state --state NEW -p tcp --dport 443 -j ACCEPT
sudo netfilter-persistent save

# 4. Klonovani repozitare do /opt/omnis
sudo mkdir -p /opt/omnis
sudo chown -R "$USER":"$USER" /opt/omnis
git clone https://github.com/suseto-ui/OMNIS_00.git /opt/omnis
```

*(Pokud používáte vlastní fork repozitáře, upravte URL v `git clone`.)* Odhlaste se (`exit`) a znovu se přihlaste přes SSH, aby se aktivovalo členství ve skupině `docker`.

---

## Krok 7: Konfigurace `.env` a spuštění stacku (včetně `VAULT_MASTER_KEY`)

Na OCI serveru v `/opt/omnis` vygenerujte `.env` podle všech povinných proměnných z `docker-compose.yml`, `.env.example`, `backend/config.py` a `Caddyfile`:

> [!CAUTION]
> **Ochrana `VAULT_MASTER_KEY`:** Tento 64znakový hex klíč šifruje všechny záznamy v PostgreSQL tabulce `secret_vault`. Při opakované aktualizaci jej **nikdy nepřepisujte** novou náhodnou hodnotou (idempotentní skripty `deploy_oci_ps.ps1` i `deploy_oracle_cloud.sh` jej automaticky chrání a zachovávají).

```bash
#!/usr/bin/env bash
set -euo pipefail

cd /opt/omnis

PG_MASTER_PW="$(openssl rand -hex 16)"
PG_APP_PW="$(openssl rand -hex 16)"
PG_AUDIT_PW="$(openssl rand -hex 16)"
PG_SYNC_PW="$(openssl rand -hex 16)"

cat <<EOF > .env
# === O.M.N.I.S. APEX v4.5.0-GA PRODUCTION ENVIRONMENT ($0 OSS) ===
ENV=production
USE_OSS_POSTGRES_SYNC=true
REQUIRE_APP_CHECK=false
AGE_GRAPH_NAME=omnis_causal_graph

DOMAIN_NAME=omnisbysuseto.duckdns.org
DUCKDNS_TOKEN=<VAS_DUCKDNS_TOKEN>

# PostgreSQL 17 (služba 'db' v docker-compose.yml, DB 'omnis_db', least-privilege role)
POSTGRES_DB=omnis_db
POSTGRES_USER=postgres
POSTGRES_PASSWORD=${PG_MASTER_PW}
POSTGRES_APP_USER=omnis_app_rw
POSTGRES_APP_PASSWORD=${PG_APP_PW}
POSTGRES_AUDIT_USER=omnis_audit_append
POSTGRES_AUDIT_PASSWORD=${PG_AUDIT_PW}
POSTGRES_SYNC_USER=omnis_sync_repl
POSTGRES_SYNC_PASSWORD=${PG_SYNC_PW}

DATABASE_URL=postgresql+asyncpg://omnis_app_rw:${PG_APP_PW}@db:5432/omnis_db
AUDIT_DATABASE_URL=postgresql+asyncpg://omnis_audit_append:${PG_AUDIT_PW}@db:5432/omnis_db

# ElectricSQL 1.8.1 Sync Engine
ELECTRIC_URL=http://electric:3000
ELECTRIC_INSECURE=false
ELECTRIC_SECRET=$(openssl rand -hex 32)

# Google Identity (volitelné pro POST /api/auth/google)
GOOGLE_CLIENT_ID=

# Zero-Cost Multi-Provider LLM Cascade (automaticky seedováno do Server Vaultu)
LLM_PROVIDER_MODE=all
GROQ_API_KEY=<VAS_GROQ_API_KEY>
GEMINI_API_KEY=<VAS_GEMINI_API_KEY>
GEMINI_API_KEY_2=
GEMINI_API_KEY_3=
GEMINI_API_KEYS=
OPENROUTER_API_KEY=<VAS_OPENROUTER_API_KEY>

# Povinné produkční kryptografické klíče, CORS, Admin Bootstrap & Guardrails
SECRET_KEY=$(openssl rand -hex 32)
AUDIT_HMAC_KEY=$(openssl rand -hex 32)
OMNIS_SYNC_API_KEY=$(openssl rand -hex 24)
OMNIS_ADMIN_SECRET_HASHES=
VAULT_MASTER_KEY=$(openssl rand -hex 32)
ALLOWED_ORIGINS=https://omnisbysuseto.duckdns.org
ALLOWED_ORIGIN_REGEX=
BOOTSTRAP_ADMIN_EMAIL=<VAS_ADMIN_EMAIL>
ADMIN_BOOTSTRAP_TOKEN=$(openssl rand -hex 24)

# Alembic migrace & limity inference / nahrávání
ALEMBIC_RUN_MIGRATIONS=true
MAX_UPLOAD_DECODED_BYTES=10485760
RATE_LIMIT_REQUESTS_PER_MINUTE=30
RATE_LIMIT_DAILY_TOKENS=250000
EOF

chmod 600 .env
```

*(Nahraďte `<VAS_DUCKDNS_TOKEN>`, `<VAS_ADMIN_EMAIL>` a API klíče svými skutečnými hodnotami; volitelně vyplňte `GOOGLE_CLIENT_ID` a SHA-256 otisk admin kódu v `OMNIS_ADMIN_SECRET_HASHES`. Hodnoty `BOOTSTRAP_ADMIN_EMAIL` a `ADMIN_BOOTSTRAP_TOKEN` slouží pro jednorázovou aktivaci prvního účtu `ADMIN_OPERATOR` přes `POST /api/auth/bootstrap-admin`.)*

Nastavte cron job pro udržování DuckDNS záznamu (každých 5 minut) a denní zálohování PostgreSQL 17:

```bash
mkdir -p /opt/omnis/duckdns /opt/omnis/backups
cat <<'EOF' > /opt/omnis/duckdns/duck.sh
#!/usr/bin/env bash
set -euo pipefail
source /opt/omnis/.env
SUBDOMAIN="${DOMAIN_NAME%%.duckdns.org}"
curl -fsS "https://www.duckdns.org/update?domains=${SUBDOMAIN}&token=${DUCKDNS_TOKEN}&ip=" -o /opt/omnis/duckdns/duck.log
EOF
chmod +x /opt/omnis/duckdns/duck.sh
(crontab -l 2>/dev/null; echo "*/5 * * * * /opt/omnis/duckdns/duck.sh >/dev/null 2>&1") | crontab -
(crontab -l 2>/dev/null; echo "0 3 * * * docker exec omnis_pg17 pg_dump -U postgres omnis_db | gzip > /opt/omnis/backups/omnis_db_\$(date +\%F).sql.gz") | crontab -
/opt/omnis/duckdns/duck.sh
```

Spusťte sestavení všech 4 kontejnerů (`db`, `electric`, `backend`, `caddy`) a naplňte otevřené datové sady (Retraction Watch, CISA KEV/MITRE, OpenAlex):

```bash
cd /opt/omnis
chmod +x scripts/pre_deletion_gate.sh scripts/verify_cutover.sh scripts/deploy_oracle_cloud.sh
./scripts/pre_deletion_gate.sh

# Idempotentní nasazení / aktualizace bez ztráty dat a bez přepsání Server Vault klíčů:
./scripts/deploy_oracle_cloud.sh

# Naplnění veřejných databází (Brána G5, kauzální hrany G3, 64D RAG rag_memory_64d)
docker compose exec backend python3 /app/scripts/ingest_open_data.py
```

### Idempotentní aktualizace běžícího OCI serveru z Windows PowerShellu nebo Linuxu
Při jakékoli budoucí aktualizaci kódu či databázového schématu na běžícím OCI serveru spusťte připravený idempotentní orchestrátor:
- **Z Windows PowerShellu:** `pwsh -File scripts/deploy_oci_ps.ps1` (volitelně s `-SkipBackup`, `-BuildAndroid`, `-RollbackOnFail`)
- **Přímo na OCI / z Linuxu:** `./scripts/deploy_oracle_cloud.sh`

Oba skripty před aktualizací automaticky pořídí zálohu PostgreSQL 17 (`pg_dump`), zachovají existující `VAULT_MASTER_KEY` a klíče v `secret_vault` (doplní pouze chybějící proměnné z `.env.example`), aktualizují nejprve databázi (`db`) a schéma (včetně verzovaných migrací **Alembic** `0001_initial_schema` → `0002_schema_variable_parity` → `0003_vault_telemetry_and_slot_aliases` → `0004_iam_users_sessions_quotas` s automatickým rozšířením `alembic_version.version_num` na `VARCHAR(64)` a bez stínícího `alembic/__init__.py`, a sjednocených append-only grantů `omnis_app_rw` na `zk_audit_ledger`), ověří datovou paritu před/po aktualizaci a zkontrolují živé sondy a endpointy (`/livez`, `/readyz`, `/healthz`, `/api/v1/health`, `/sync/health/ping`, `/api/v1/client-gate`, `/api/v1/inference/analyze`) přes `scripts/verify_cutover.sh`. `Caddyfile` směruje jak backendové trasy (`/api/*`, `/sync/*`, `/download/*`), tak streaming ElectricSQL (`reverse_proxy /v1/shape* electric:3000` s `flush_interval -1`). V produkci je `DB_SSL_ALLOW_SELF_SIGNED=true` zakázáno (`build_pg_ssl_context()` vynucuje ověřený TLS certifikát i pro Apache AGE `asyncpg.connect`) a endpoint `/download/apk` vyžaduje JWT autentizaci bez fallbacku na `app-debug.apk`. Backendový kontejner běží v jedno-workerové topologii Gunicorn (`--workers 1 --threads 4`), která zachovává konzistentní process-local in-memory `InferenceRateLimiter` bez nutnosti nasazovat Redis; Android klient navíc sonduje `GET /readyz` a v reálném čase zobrazuje odpočet `HTTP 429 Retry-After` (`[5, 86400]` s včetně přesného UTC půlnočního resetu pro denní kvóty) a `X-RateLimit-*` hlavičky. Před otevřením pilotního nebo produkčního provozu vždy proveďte kompletní kontrolu podle **`TEST_OPERATION_PROTOCOL.md`** (včetně Go/No-Go kritérií).

---

## Krok 8: Nastavení GitHub Secrets pro automatické CI/CD ($0)

V repozitáři na GitHubu otevřete **Settings -> Secrets and variables -> Actions -> New repository secret** a přidejte klíče podle konsolidovaných workflows `.github/workflows/production-ci-cd.yml` a `.github/workflows/deploy.yml`:

| Název Secretu | Hodnota | Použití |
| :--- | :--- | :--- |
| `OCI_VM_HOST` | Veřejná IPv4 adresa vašeho OCI serveru (např. `130.61.xxx.xxx`) | `deploy.yml` deterministický SSH deploy (`TARGET_SHA` + `/readyz` auto-rollback) na OCI Ampere |
| `OCI_VM_USER` | `ubuntu` | `deploy.yml` SSH deploy |
| `OCI_SSH_PRIVATE_KEY` | Kompletní obsah privátního klíče `~/.ssh/omnis_oci_ed25519` | `deploy.yml` SSH deploy |
| `OMNIS_BACKEND_URL` | `https://omnisbysuseto.duckdns.org` | Build Android Release AAB/APK v `production-ci-cd.yml` & `deploy.yml` |
| `OMNIS_KEYSTORE_BASE64` *(povinné pro release)* | Base64 zakódovaný `.jks` keystore (`base64 -w0 release.jks`) | Povinný kryptografický podpis APK/AAB pro tagy `v*.*.*` a větve `release/*` (`SIGNING_STATUS=SIGNED`; při absenci release job selže `exit 1`) |
| `OMNIS_KEYSTORE_PASSWORD` *(povinné pro release)* | Heslo ke keystore souboru | Release signing v CI |
| `OMNIS_KEY_ALIAS` *(povinné pro release)* | Alias klíče v keystore | Release signing v CI |
| `OMNIS_KEY_PASSWORD` *(povinné pro release)* | Heslo ke klíči v keystore | Release signing v CI |

> **Podpisová politika & Supply-Chain:** Na produkčních tazích `v*.*.*` a větvích `release/*` pipeline bez platného keystore okamžitě skončí chybou (`exit 1`). Nepodepsané artefakty jsou povoleny výhradně pro neprodukční/manuální běhy (`workflow_dispatch` s `allow_unsigned_debug=true` v `deploy.yml` nebo PR v `production-ci-cd.yml`), kde se ukládají s prefixem `UNSIGNED-DEBUG-` (`SIGNING_STATUS=UNSIGNED_DEBUG_ONLY`) a nikdy se nepublikují do GitHub Releases. Všechny GitHub Actions v `.github/workflows/*.yml` jsou připnuty na ověřené 40znaké commit SHA (týdenní aktualizace hlídá `.github/dependabot.yml`). Každý běh generuje `SIGNING_STATUS.txt` a `SHA256SUMS.txt`.

### Volitelné: Bezplatná statická analýza kódu (SonarQube Cloud Free)
1. Přihlaste se přes GitHub na [https://sonarcloud.io/](https://sonarcloud.io/).
2. Importujte repozitář (analýza veřejných repozitářů je trvale zdarma).
3. Zkopírujte vygenerovaný `SONAR_TOKEN` do GitHub Secrets.

---

## Krok 9: Propojení a kompilace Zero-Secret Android klienta (Kotlin 2.0)

Soubor `app/build.gradle.kts` čte cílovou adresu serveru z Gradle property `-POMNIS_BACKEND_URL` nebo proměnné prostředí `OMNIS_BACKEND_URL` (výchozí `https://omnisbysuseto.duckdns.org`; nikdy se nevkládají tajemství do `local.properties` ani do `BuildConfig`).

Spusťte testy a sestavení APK/AAB nasměrované na váš server:

```bash
gradle :app:testDebugUnitTest --no-daemon
gradle :app:assembleDebug -POMNIS_BACKEND_URL=https://omnisbysuseto.duckdns.org --no-daemon
gradle :app:bundleRelease -POMNIS_BACKEND_URL=https://omnisbysuseto.duckdns.org --no-daemon
```

Hotový APK balíček najdete v `app/build/outputs/apk/debug/app-debug.apk`. Zdrojový kód neobsahuje žádný hardcoded administrátorský e-mail (`[FIX-09]`): první administrátorský účet `ADMIN_OPERATOR` je nutné aktivovat jednorázově přes `POST /api/auth/bootstrap-admin` pomocí `ADMIN_BOOTSTRAP_TOKEN` a `BOOTSTRAP_ADMIN_EMAIL` z `.env` (po vytvoření prvního administrátora se endpoint trvale uzamkne s odpovědí `HTTP 409 Conflict`). Běžní uživatelé se registrují přes `POST /api/auth/register` (minimálně 12 znaků hesla, výchozí stav `STANDARD_USER` čekající na schválení) nebo přihlašují přes `POST /api/auth/login` a Google Identity (`POST /api/auth/google`).

### Stav suverénní Zero-Secret architektury
- Serverový stack (`PostgreSQL 17 + ElectricSQL + FastAPI + Caddy`) i Android klient běží **100 % nezávisle na externích proprietárních BaaS platformách**.
- Veškerá autentizace probíhá přes OMNIS backend (`OmnisAuthService.kt`: `/api/auth/login`, `/api/auth/register`, `/api/auth/google`, `/api/user/profile`) pomocí OMNIS JWT, konfigurace a modely se po přihlášení načítají přes `DynamicRuntimeConfigManager` (`GET /api/v1/config/bootstrap`), a všechny AI/OCR proxy dotazy míří na backend bez jediného tajemství v APK. Administrátor může kdykoli živě přidat, otestovat nebo rotovat API klíče v **Admin Hub -> Server Vault** (`/api/v1/admin/vault/keys`).

---

## Runbook krizové obnovy (Disaster Recovery — 3 scénáře)

### Scénář 1: Obnova celé OCI VM ze zálohy `pg_dump` + externího `VAULT_MASTER_KEY`
1. Na nové OCI VM (Ubuntu 24.04 aarch64, porty 80/443) naklonujte repozitář do `/opt/omnis`.
2. Obnovte `.env` s **původní** externí kopií `VAULT_MASTER_KEY` (nikdy negenerujte nový klíč, jinak nepůjde dešifrovat `public.secret_vault`).
3. Ověřte zálohu nedestruktivně:
   ```bash
   ./scripts/dr_verify_backup.sh /opt/omnis/backups/omnis_db_YYYY-MM-DD.sql.gz --test-restore
   ```
4. Spusťte pouze databázi a obnovte dump:
   ```bash
   docker compose up -d db
   gzip -dc /opt/omnis/backups/omnis_db_YYYY-MM-DD.sql.gz | docker compose exec -T db psql -v ON_ERROR_STOP=1 -U postgres -d omnis_db
   docker compose up -d
   ```
5. Ověřte `/readyz` (`HTTP 200`) a integritu `public.zk_audit_ledger`.

### Scénář 2: Obnova ElectricSQL 1.8.1 po invalidaci replikačního slotu (`max_slot_wal_keep_size=2GB`)
1. Zkontrolujte stav replikačních slotů v PostgreSQL 17:
   ```bash
   docker compose exec -T db psql -U postgres -d omnis_db -c "SELECT slot_name, active, wal_status, restart_lsn FROM pg_replication_slots;"
   ```
2. Pokud je slot ve stavu `lost` / `unreserved`, zastavte pouze ElectricSQL, vymažte jeho dočasný stav a znovu jej nastartujte (uživatelská data v PG17 zůstanou nedotčena):
   ```bash
   docker compose stop electric
   docker compose exec -T db psql -U postgres -d omnis_db -c "SELECT pg_drop_replication_slot(slot_name) FROM pg_replication_slots WHERE wal_status = 'lost';"
   docker compose rm -f electric
   docker volume rm omnis_electric_data
   docker compose up -d electric
   ```
3. Ověřte `curl -sf http://127.0.0.1:3000/v1/health` a `GET /readyz`.

### Scénář 3: Bezpečný manuální rollback na předchozí commit/image SHA bez ztráty dat
1. V `/opt/omnis` zkontrolujte poslední zdravý commit SHA a přepněte pouze kód (nikdy nemažte volume `pg17_data`):
   ```bash
   git checkout --force "<PREV_HEALTHY_SHA>"
   docker compose up --build -d backend caddy
   curl -fsS http://127.0.0.1:8000/readyz
   ```
2. Zkontrolujte, že soubor `/opt/omnis/.env` i klíč `VAULT_MASTER_KEY` zůstaly beze změny.

---

## Bezplatný externí monitoring `/livez`, `/readyz` a TLS certifikátu

Pro nepřetržité sledování výpadku delšího než 2 minuty a blížící se expirace TLS certifikátu nastavte bezplatnou externí službu (např. UptimeRobot Free nebo Better Stack Free):
- **Monitor 1 (Liveness):** `GET https://omnisbysuseto.duckdns.org/livez`, interval `60 s`, očekávané HTTP `200`, upozornění po `2` selháních (2 min).
- **Monitor 2 (Readiness + DB/Vault):** `GET https://omnisbysuseto.duckdns.org/readyz`, interval `60 s`, očekávané HTTP `200` + řetězec `"ready"`.
- **Kontrola TLS:** zapněte varování při platnosti certifikátu `< 14 dní`.
- **Rozpočtové stropy u poskytovatelů LLM (`P-03`):** *(HISTORICKÁ POZNÁMKA OPRAVENA PRO `v4.6.0-GA`: produkce běží pod Gunicorn **`--workers 4`** s persistentní PostgreSQL 17 logged tabulkou `public.daily_quota_usage`, nikoli in-memory `--workers 1 --threads 4`.)* Přesto nastavte tvrdé měsíční/denní limity výdajů přímo v konzolích **GroqCloud**, **Google AI Studio (Gemini)** a **OpenRouter**.

