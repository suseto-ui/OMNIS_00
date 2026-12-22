package com.example.config

import com.example.BuildConfig
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], packageName = "com.example")
class DynamicRuntimeConfigManagerTest {

    @After
    fun tearDown() {
        DynamicRuntimeConfigManager.clearOnLogout()
    }

    @Test
    fun `parseClientGateJson extracts version gate maintenance and intro highlights`() {
        val raw = """
            {
              "min_supported_version_code": 999999,
              "recommended_version_code": 999999,
              "maintenance_mode": true,
              "maintenance_message": "Probíhá plánovaná údržba",
              "online_only": true,
              "intro_highlights": [
                {"id": "h1", "title": "8D Matice", "subtitle": "Serverová orchestrace"}
              ]
            }
        """.trimIndent()

        val state = DynamicRuntimeConfigManager.parseClientGateJson(raw)
        assertTrue(state.isLoaded)
        assertTrue(state.isReachable)
        assertTrue(state.maintenanceMode)
        assertEquals("Probíhá plánovaná údržba", state.maintenanceMessage)
        assertTrue(state.onlineOnly)
        assertTrue(state.isUpdateRequired)
        assertEquals(1, state.introHighlights.size)
        assertEquals("8D Matice", state.introHighlights.first().title)

        val validGate = DynamicRuntimeConfigManager.parseClientGateJson(
            """{"min_supported_version_code": ${BuildConfig.VERSION_CODE}, "maintenance_mode": false}"""
        )
        assertFalse(validGate.isUpdateRequired)
        assertFalse(validGate.maintenanceMode)
    }

    @Test
    fun `parseBootstrapJson supports role-scoped vault summary and capabilities`() {
        val standardJson = """
            {
              "config_version": 3,
              "server_time": "2026-12-08T00:00:00Z",
              "user": {"role": "STANDARD_USER"},
              "feature_flags": {"dialectic_enabled": true, "experimental_tab": false},
              "endpoint_map": {"cascade": "/api/v1/inference/cascade"},
              "models": [
                {
                  "model_id": "gemini-3.5-flash-lite",
                  "provider": "gemini",
                  "display_name": "Gemini 3.5 Flash-Lite",
                  "tier": "eco",
                  "capabilities": ["text", "vision"],
                  "priority": 10,
                  "max_tokens": 8192,
                  "is_default_eco": true,
                  "is_default_pro": false
                },
                {
                  "model_id": "gemini-3.8-flash",
                  "provider": "gemini",
                  "display_name": "Gemini 3.8 Flash",
                  "tier": "pro",
                  "capabilities": ["text"],
                  "priority": 20,
                  "max_tokens": 16384,
                  "is_default_eco": false,
                  "is_default_pro": true
                },
                {
                  "model_id": "gemma4:e4b",
                  "provider": "gemma4_local",
                  "display_name": "Legacy Local Model",
                  "tier": "edge",
                  "capabilities": ["text"],
                  "priority": 30,
                  "max_tokens": 4096,
                  "is_default_eco": false,
                  "is_default_pro": false
                },
                {
                  "model_id": "gemini-2.5-flash",
                  "provider": "gemini",
                  "display_name": "Deprecated Gemini 2.5",
                  "tier": "eco",
                  "capabilities": ["text"],
                  "priority": 40,
                  "max_tokens": 8192,
                  "is_default_eco": false,
                  "is_default_pro": false
                }
              ],
              "personas": [
                {"policy_key": "persona_sys", "domain": "SYS", "title": "Architekt", "display_name": "Architekt", "default_weight": 1.2}
              ],
              "quotas": {"daily_requests": 120, "max_tokens_per_request": 4096, "max_concurrent_agents": 4, "allowed_tiers": ["eco"]},
              "preferences": {"language": "CS", "eco_mode": true, "preferred_model": "gemini-3.5-flash-lite", "experience_mode": "STANDARD", "priority_profile": "Balanced Core", "tts_enabled": false},
              "admin_vault_summary": []
            }
        """.trimIndent()

        val standardCfg = DynamicRuntimeConfigManager.parseBootstrapJson(standardJson)
        assertEquals("STANDARD_USER", standardCfg.role)
        assertTrue(standardCfg.adminVaultSummary.isEmpty())
        assertEquals(2, standardCfg.models.size)
        assertFalse(standardCfg.models.any { it.modelId == "gemma4:e4b" || it.modelId == "gemini-2.5-flash" })
        assertEquals(true, standardCfg.featureFlags["dialectic_enabled"])
        assertEquals(false, standardCfg.featureFlags["experimental_tab"])
        assertEquals(1.2f, standardCfg.personas.first().defaultWeight, 0.01f)

        val adminJson = standardJson.replace(
            """"admin_vault_summary": []""",
            """"admin_vault_summary": [{"id":"1","slot_name":"GEMINI_KEY_1","provider":"gemini","masked_preview":"AIzaSy...WERT","is_active":true,"priority":10,"status":"ACTIVE","fail_count":0,"success_count":5,"last_error":null,"last_tested_at":null}]"""
        ).replace(""""role": "STANDARD_USER"""", """"role": "ADMIN_OPERATOR"""")

        val adminCfg = DynamicRuntimeConfigManager.parseBootstrapJson(adminJson)
        assertEquals("ADMIN_OPERATOR", adminCfg.role)
        assertEquals(1, adminCfg.adminVaultSummary.size)
        assertEquals("AIzaSy...WERT", adminCfg.adminVaultSummary.first().maskedPreview)
        assertFalse(adminCfg.adminVaultSummary.first().maskedPreview.contains("AIzaSyAbcdef"))
    }

    @Test
    fun `endpoint builder and clearOnLogout behave safely`() {
        val url = DynamicRuntimeConfigManager.endpoint("cascade")
        assertTrue(url.endsWith("/api/v1/inference/cascade"))
        DynamicRuntimeConfigManager.clearOnLogout()
        assertNull(DynamicRuntimeConfigManager.bootstrapConfig.value)
        assertNull(DynamicRuntimeConfigManager.adminExecutionConfig.value)
        assertEquals(true, DynamicRuntimeConfigManager.isFeatureEnabled("nonexistent", true))
    }

    @Test
    fun `unified fallback models match canonical 4 cloud models and parse admin execution config`() {
        DynamicRuntimeConfigManager.clearOnLogout()
        val adminModels = DynamicRuntimeConfigManager.getUnifiedModels(isAdmin = true, userRole = "ADMIN_OPERATOR")
        val stdModels = DynamicRuntimeConfigManager.getUnifiedModels(isAdmin = false, userRole = "STANDARD_USER")
        val selectableAdmin = adminModels.filter { it.isAvailable && it.isReachable }
        val selectableStd = stdModels.filter { it.isAvailable && it.isReachable }

        assertEquals(4, adminModels.size)
        assertEquals(4, selectableAdmin.size)
        assertEquals(3, selectableStd.size)
        assertTrue(selectableAdmin.any { it.modelId == "gemini-3.5-flash-lite" })
        assertTrue(selectableAdmin.any { it.modelId == "gemini-3.8-flash" })
        assertFalse(stdModels.any { it.modelId == "gemini-3.8-flash" })
        assertTrue(selectableStd.any { it.modelId == "llama-3.3-70b-versatile" })
        assertTrue(selectableStd.any { it.modelId == "openrouter/free" })
        assertFalse(adminModels.any { it.modelId == "gemini-2.5-flash" || it.modelId.contains("gemma", ignoreCase = true) || it.provider.contains("ollama", ignoreCase = true) })

        val adminBootstrapJson = """
            {
              "config_version": 4,
              "server_time": "2026-12-12T00:00:00Z",
              "user": {"role": "ADMIN_OPERATOR"},
              "feature_flags": {},
              "endpoint_map": {"admin_vault_sequence": "/api/v1/admin/vault/sequence"},
              "models": [],
              "personas": [],
              "quotas": {"daily_requests": 500, "max_tokens_per_request": 16384, "max_concurrent_agents": 8, "allowed_tiers": ["eco", "standard", "pro"]},
              "preferences": {"language": "CS", "eco_mode": false, "preferred_model": "gemini-3.5-flash-lite", "experience_mode": "PRO", "priority_profile": "Balanced Core", "tts_enabled": false},
              "admin_vault_summary": [],
              "admin_execution_config": {
                "execution_model": "gemini-3.8-flash",
                "cascade_mode": "all",
                "key_rotation_mode": "MANUAL",
                "pinned_key_slot": "GEMINI_BACKUP_2",
                "active_key_slot": "GEMINI_BACKUP_2",
                "allow_failover_on_manual": true,
                "canonical_slots": ["GEMINI_PRIMARY", "GEMINI_BACKUP_2", "GEMINI_BACKUP_3"],
                "pool_runtime": [
                  {"slot": 1, "slot_name": "GEMINI_PRIMARY", "masked": "AIzaSy...1111", "status": "ACTIVE", "is_current": false, "is_pinned": false, "fail_count": 0, "success_count": 2, "cooldown_remaining_seconds": 0, "last_error": null},
                  {"slot": 2, "slot_name": "GEMINI_BACKUP_2", "masked": "AIzaSy...2222", "status": "ACTIVE", "is_current": true, "is_pinned": true, "fail_count": 0, "success_count": 1, "cooldown_remaining_seconds": 0, "last_error": null}
                ]
              }
            }
        """.trimIndent()

        val parsed = DynamicRuntimeConfigManager.parseBootstrapJson(adminBootstrapJson)
        val exec = parsed.adminExecutionConfig
        assertNotNull(exec)
        assertEquals("gemini-3.8-flash", exec?.executionModel)
        assertEquals("MANUAL", exec?.keyRotationMode)
        assertEquals("GEMINI_BACKUP_2", exec?.pinnedKeySlot)
        assertEquals(3, exec?.canonicalSlots?.size)
        assertEquals(2, exec?.poolRuntime?.size)
        assertTrue(exec?.poolRuntime?.get(1)?.isPinned == true)
    }
}
