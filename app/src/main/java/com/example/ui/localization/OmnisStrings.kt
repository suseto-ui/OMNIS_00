package com.example.ui.localization

import com.example.ui.OmnisTab

/**
 * Centrální lokalizační slovník aplikace O.M.N.I.S.
 * Poskytuje sjednocené české (CS) a anglické (EN) překlady pro všechny komponenty, navigaci a dialogy.
 */
object OmnisStrings {

    val currentLang: AppLanguage
        get() = AppLocaleManager.currentLanguage.value

    // ==========================================
    // NAVIGACE A NÁZVY ZÁLOŽEK
    // ==========================================
    fun tabTitle(tab: OmnisTab, lang: AppLanguage = currentLang): String = when (lang) {
        AppLanguage.CS -> when (tab) {
            OmnisTab.CHAT -> "Chat"
            OmnisTab.NEXUS -> "Nexus"
            OmnisTab.DASHBOARD -> "Přehled"
            OmnisTab.GUIDE -> "Průvodce & Metodika"
            OmnisTab.GOALS -> "Moje Cíle"
            OmnisTab.SCENARIOS -> "Plánovač Scénářů"
            OmnisTab.ARTIFACTS -> "Uložené Výstupy"
            OmnisTab.MEMORY -> "Paměť"
            OmnisTab.ANALYTICS -> "Analytický Přehled (8D)"
            OmnisTab.ADMIN -> "Systémová Správa"
            OmnisTab.NODES -> "Kognitivní Uzly"
            OmnisTab.MATRIX -> "8D Matice & Oktagon"
            OmnisTab.TELEMETRY -> "Systémová Telemetrie"
            OmnisTab.TEST_SEMANTIC -> "Sémantické Testování"
            OmnisTab.DEV_PROMPT_LAB -> "Dev Prompt Lab"
            OmnisTab.CAUSAL_SIMULATOR -> "Kauzální Simulátor"
            OmnisTab.DIALECTICS -> "Porovnání Pohledů"
            OmnisTab.PRODUCTION_AUDIT -> "Produkční Audit & Zátěž"
            OmnisTab.TENSOR_OVERSIGHT -> "Tenzorový Dohled"
            OmnisTab.SETTINGS -> "Nastavení"
            OmnisTab.PROFILE -> "Můj Profil"
            OmnisTab.REPUTATION -> "Přehled Aktivity & Odznaky"
            OmnisTab.APEX_DASHBOARD -> "APEX Telemetrie"
            OmnisTab.MULTI_AGENT_DEBATE -> "Debata Specialistů"
            OmnisTab.SYNC_LOGS -> "Stav Synchronizace"
            OmnisTab.CORE_TELEMETRY -> "Přehled & Stav"
        }
        AppLanguage.EN -> when (tab) {
            OmnisTab.CHAT -> "Chat"
            OmnisTab.NEXUS -> "Nexus"
            OmnisTab.DASHBOARD -> "Overview"
            OmnisTab.GUIDE -> "Guide & Methodology"
            OmnisTab.GOALS -> "My Goals"
            OmnisTab.SCENARIOS -> "Scenario Planner"
            OmnisTab.ARTIFACTS -> "Saved Outputs"
            OmnisTab.MEMORY -> "Memory"
            OmnisTab.ANALYTICS -> "8D Analytical Overview"
            OmnisTab.ADMIN -> "System Admin"
            OmnisTab.NODES -> "Cognitive Nodes"
            OmnisTab.MATRIX -> "8D Matrix & Octagon"
            OmnisTab.TELEMETRY -> "System Telemetry"
            OmnisTab.TEST_SEMANTIC -> "Semantic Testing"
            OmnisTab.DEV_PROMPT_LAB -> "Dev Prompt Lab"
            OmnisTab.CAUSAL_SIMULATOR -> "Causal Simulator"
            OmnisTab.DIALECTICS -> "Perspective Arena"
            OmnisTab.PRODUCTION_AUDIT -> "Production Audit & Load"
            OmnisTab.TENSOR_OVERSIGHT -> "Tensor Oversight"
            OmnisTab.SETTINGS -> "Settings"
            OmnisTab.PROFILE -> "My Profile"
            OmnisTab.REPUTATION -> "Activity & Badges"
            OmnisTab.APEX_DASHBOARD -> "APEX Telemetry"
            OmnisTab.MULTI_AGENT_DEBATE -> "Specialist Debate"
            OmnisTab.SYNC_LOGS -> "Sync Status"
            OmnisTab.CORE_TELEMETRY -> "Overview & Status"
        }
    }

    // ==========================================
    // SPODNÍ NAVIGAČNÍ LIŠTA (BOTTOM BAR)
    // ==========================================
    fun bottomBarChat(lang: AppLanguage = currentLang) = "Chat"
    fun bottomBarNexus(lang: AppLanguage = currentLang) = "Nexus"
    fun bottomBarCockpit(lang: AppLanguage = currentLang) = if (lang == AppLanguage.EN) "Overview" else "Přehled"
    fun bottomBarGoals(lang: AppLanguage = currentLang) = if (lang == AppLanguage.EN) "Goals" else "Cíle"
    fun bottomBarAdmin(lang: AppLanguage = currentLang) = "Admin"
    fun bottomBarNodes(lang: AppLanguage = currentLang) = if (lang == AppLanguage.EN) "Nodes" else "Uzly"
    fun bottomBarMatrix(lang: AppLanguage = currentLang) = if (lang == AppLanguage.EN) "Matrix" else "Matice"
    fun bottomBarAudit(lang: AppLanguage = currentLang) = "Audit"
    fun bottomBarTelemetry(isTechnical: Boolean, lang: AppLanguage = currentLang): String = when {
        isTechnical && lang == AppLanguage.EN -> "Metrics"
        isTechnical -> "Metriky"
        lang == AppLanguage.EN -> "Overview"
        else -> "Přehled"
    }
    fun bottomBarSettings(lang: AppLanguage = currentLang) = if (lang == AppLanguage.EN) "Settings" else "Nastavení"

    // ==========================================
    // BOČNÍ MENU (DRAWER)
    // ==========================================
    fun drawerHeaderSubtitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "O.M.N.I.S. APEX v4.5 Workspace" else "O.M.N.I.S. APEX v4.5 Pracovní plocha"
    fun drawerSectionConversation(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "CONVERSATION & MEMORY" else "KONVERZACE & PAMĚŤ"
    fun drawerSectionInfo(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "OVERVIEW & PROGRESS" else "PŘEHLEDY & POKROK"
    fun drawerSectionPlanning(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "GOALS & OUTPUTS" else "CÍLE & VÝSTUPY"
    fun drawerSectionDiagnostics(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "STATUS & SETTINGS" else "STAV & NASTAVENÍ"
    fun drawerThreadsHeader(count: Int, lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "CONVERSATIONS ($count)" else "VLÁKNA KONVERZACE ($count)"
    fun drawerNewThreadBtn(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "NEW" else "NOVÉ"
    fun drawerNoThreads(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "No previous threads" else "Žádná předchozí vlákna"
    fun drawerRenameTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Rename Thread" else "Přejmenovat vlákno"
    fun drawerRenamePrompt(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Enter new thread name:" else "Zadejte nový název vlákna:"
    fun drawerSave(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Save" else "Uložit"
    fun drawerCancel(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Cancel" else "Zrušit"
    fun drawerActiveSession(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Active Session" else "Uživatelská relace"
    fun drawerOperatorMode(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Operator Mode" else "Režim Operátora"
    fun drawerStandardUser(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Standard User" else "Běžný Uživatel"
    fun drawerLogout(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Log Out" else "Odhlásit se"

    // ==========================================
    // HORNÍ LIŠTA (TOP APP BAR)
    // ==========================================
    fun topBarNewThread(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "New Thread" else "Nové Vlákno"
    fun topBarDeleteHistory(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Clear History" else "Vymazat historii"
    fun topBarCloudSync(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Server Sync" else "Synchronizace se serverem"
    fun topBarExportPdf(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Export to PDF" else "Exportovat do PDF"
    fun topBarExportMarkdown(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Export to Markdown (.md)" else "Exportovat do Markdownu (.md)"
    fun topBarCertifiedAudit(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Certified Audit" else "Certifikovaný Audit"
    fun topBarHelp(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Interactive Help" else "Interaktivní nápověda"
    fun topBarUserMode(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "User Mode" else "Uživatelský Mód"
    fun topBarAdminMode(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Admin Mode" else "Admin Mód"
    fun modeBeginner(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "🌱 Beginner" else "🌱 Začátečník"
    fun modeExpert(lang: AppLanguage = currentLang) = "⚡ Expert"

    // ==========================================
    // REŽIM ZAČÁTEČNÍK (BEGINNER MODE)
    // ==========================================
    fun beginnerAdvisorTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Smart Advisor" else "Chytrý rádce"
    fun beginnerGoalsTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "My Goals" else "Moje cíle"
    fun beginnerOverviewTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Quick Overview" else "Jednoduchý přehled"
    fun beginnerGuideTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Beginner Guide" else "Průvodce začátečníka"
    fun beginnerSwitchToExpert(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Switch to Expert ⚡" else "Přepnout na Experta ⚡"
    fun beginnerSwitchToBeginner(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Switch to Beginner 🌱" else "Přepnout na Začátečníka 🌱"

    // ==========================================
    // KOGNITIVNÍ CHAT
    // ==========================================
    fun chatInputPlaceholder(isTechnical: Boolean = false, lang: AppLanguage = currentLang): String = when {
        lang == AppLanguage.EN && isTechnical -> "Enter system query or boundary hypothesis for 8D analysis..."
        lang == AppLanguage.EN -> "Write your question or goal..."
        isTechnical -> "Zadejte systémový dotaz nebo hypotézu pro 8D analýzu..."
        else -> "Napište dotaz nebo cíl..."
    }
    fun chatSend(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "SEND [⏎]" else "ODESLAT [⏎]"
    fun chatReasoningTrace(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "REASONING TRACE (GATES G1-G6)" else "MYŠLENKOVÁ STOPA (BRÁNY G1-G6)"
    fun chatFollowUp(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "SUGGESTED FOLLOW-UP STEPS" else "DOPORUČENÉ DALŠÍ KROKY"
    fun chatEmptyGreetingTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "O.M.N.I.S. AKGE-8D Core" else "O.M.N.I.S. AKGE-8D Jádro"
    fun chatEmptyGreetingSubtitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Structured Analysis • Verified Answers • Causal Mapping" else "Strukturovaná analýza • Ověřené odpovědi • Souvislosti na jednom místě"
    fun chatAttachImage(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Scan Photo / Image" else "Vyfotit nebo vybrat obrázek"
    fun chatAttachDoc(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Attach Document" else "Přiložit dokument"
    fun chatVoiceInput(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Voice Input" else "Hlasový vstup"

    // ==========================================
    // PRODUKČNÍ AUDIT & ZÁTĚŽOVÝ BENCHMARK
    // ==========================================
    fun auditTabQuality(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "360° QUALITY AUDIT" else "360° AUDIT KVALITY"
    fun auditTabStress(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "STRESS BENCHMARK" else "ZÁTĚŽOVÝ BENCHMARK"
    fun auditReviewSystem(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "REVIEW SYSTEM" else "PŘEZKOUMAT SYSTÉM"
    fun auditPruneDb(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "PRUNE DB" else "PROČISTIT DB"
    fun auditTotalChecks(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Total Checks" else "Testů celkem"
    fun auditPassed(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Passed" else "Úspěšných"
    fun auditFailed(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Failed / Notice" else "Kritických chyb"
    fun auditRamMemory(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "RAM Memory" else "Paměť RAM"

    // ==========================================
    // ZÁTĚŽOVÝ BENCHMARK
    // ==========================================
    fun benchStorageStatus(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "STORAGE STATUS" else "STAV ÚLOŽIŠTĚ"
    fun benchTotalRecords(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Total Records" else "Záznamů celkem"
    fun benchSyntheticData(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Synthetic Benchmark" else "Syntetických dat"
    fun benchFreeHeap(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Free Heap RAM" else "Volná Heap RAM"
    fun benchGeneratorTitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "SYNTHETIC DATA GENERATOR" else "GENERÁTOR SYNTETICKÝCH DAT"
    fun benchGeneratorSubtitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Generates messages with 8D vectors, reasoning traces, and varied domains." else "Generuje zprávy s 8D vektory, myšlenkovými stopami a různými doménami."
    fun benchTestQueries(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "QUERY BENCHMARK" else "TEST DOTAZŮ"
    fun benchPurge(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "PURGE BENCHMARK" else "VYČISTIT BENCHMARK"
    fun benchGenerating(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "GENERATING DATA LOAD..." else "GENEROVÁNÍ DATOVÉ ZÁTĚŽE..."
    fun benchSpeed(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Speed" else "Rychlost"
    fun benchCancel(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "CANCEL" else "PŘERUŠIT"

    // ==========================================
    // PŘEHLED & CÍLE
    // ==========================================
    fun cockpitActiveGoals(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Active Goals" else "Aktivní Cíle"
    fun cockpitRecentArtifacts(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Recent Saved Outputs" else "Nedávné Uložené Výstupy"
    fun cockpitSystemHealth(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "System Integrity & Health" else "Integrita a Stav Systému"
    fun goalsCreateNew(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Create New Goal" else "Vytvořit Nový Cíl"

    // ==========================================
    // BOČNÍ MENU – ANALÝZA & ADMIN SEKCE
    // ==========================================
    fun drawerSectionAnalysis(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "ANALYSIS & SIMULATION" else "ANALYTIKA & SIMULACE"

    fun drawerSectionAdmin(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "ADMINISTRATION & OPS" else "ADMINISTRACE & PROVOZ"

    fun drawerAdminSubtitle(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "ADMINISTRATION & SYSTEM" else "ADMINISTRACE & SYSTÉM"

    fun drawerManageThreads(count: Int, lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "THREADS ($count)" else "SPRÁVA VLÁKEN ($count)"

    fun drawerAllThreadsFilter(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "🌐 All (Latest)" else "🌐 Všechna (Nejnovější)"

    fun drawerNoMatchingThreads(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "No threads match filter" else "Žádná vlákna neodpovídají filtru"

    fun drawerRenameTitleAdmin(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Rename Thread (Admin)" else "Přejmenovat vlákno (Admin)"

    fun drawerRenamePromptAdmin(userName: String, lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "New title for user $userName:" else "Nový název pro vlákno uživatele $userName:"

    fun drawerDeleteThread(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Delete thread" else "Smazat vlákno"

    fun drawerSemanticGateway(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "SEMANTIC GATEWAY" else "SÉMANTICKÁ BRÁNA"

    fun drawerSemanticGatewayDesc(enabled: Boolean, lang: AppLanguage = currentLang) = when {
        enabled && lang == AppLanguage.EN -> "ON (Filter & Elevate)"
        enabled -> "ZAPNUTO (Filtrování & Elevace)"
        lang == AppLanguage.EN -> "OFF (Bypass / Direct Pass)"
        else -> "VYPNUTO (Bypass / Direct Pass)"
    }

    fun drawerCircuitBreaker(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "MASTER BREAKER" else "HLAVNÍ JISTIČ"

    fun drawerCircuitBreakerDesc(tripped: Boolean, lang: AppLanguage = currentLang) = when {
        tripped && lang == AppLanguage.EN -> "TRIPPED (Blocked)"
        tripped -> "VYPNUTO (Blokáda)"
        lang == AppLanguage.EN -> "ON (Active)"
        else -> "ZAPNUTO (Aktivní)"
    }

    fun drawerAdminOperator(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Admin / Operator" else "Admin / Operátor"

    fun doubleBackExitPrompt(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Press Back again to exit O.M.N.I.S." else "Stiskněte Zpět ještě jednou pro ukončení O.M.N.I.S."

    // ==========================================
    // JAZYKOVÝ PŘEPÍNAČ
    // ==========================================
    fun languageLabel(lang: AppLanguage = currentLang) =
        if (lang == AppLanguage.EN) "Language" else "Jazyk"
}

