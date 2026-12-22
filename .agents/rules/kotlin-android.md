---
trigger: glob
globs: "**/*.kt, **/*.kts, **/AndroidManifest.xml, detekt.yml, gradle.properties"
---

# Pravidla pro Kotlin / Android (`app/`, Gradle)

- **Zero-Secret & Online-Only**: Žádné API ani synchronizační klíče v `BuildConfig`, `SharedPreferences`, `OmnisSecureStorage` ani v APK; žádná falešná lokální AI emulace ani tichý offline fallback.
- **Role a navigace**: Zachovej oddělení rolí `STANDARD_USER` (18 tras) vs `ADMIN_OPERATOR` (26 tras `OmnisTab`).
- **API kontrakt**: Při úpravě klientských DTO nebo endpointů vždy ověř přesnou shodu s Pydantic v2 schématem v `backend/`.
- **Room DB v19+ (SQLCipher)**: Při změně schématu vždy přidej explicitní `Migration`; nikdy nepoužívej destruktivní fallback.
- **Kvalita a cílené spouštění**: Respektuj `detekt.yml`. Používej jen cílené Gradle tasky s `--quiet --console=plain` (např. `:app:testDebugUnitTest --tests "com.example.CilovyTest"`, na Windows `.\gradlew.bat`, při zaseknutí `--no-daemon`); nikdy `clean` ani `assembleRelease` bez pokynu.
