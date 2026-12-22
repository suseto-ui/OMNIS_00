package com.example.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.localization.AppLanguage
import com.example.ui.localization.AppLocaleManager
import com.example.ui.theme.*

@Composable
fun OmnisSmartHelpDialog(
    onDismiss: () -> Unit
) {
    val currentLang by AppLocaleManager.currentLanguage.collectAsStateWithLifecycle()
    val isEnglish = currentLang == AppLanguage.EN

    var selectedTab by remember { mutableStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var customAnswer by remember { mutableStateOf<String?>(null) }

    val defaultGreeting = if (isEnglish) {
        "I am your O.M.N.I.S. Smart Assistant. Tap any question below to see how threads, privacy protection, and multi-perspective analysis work."
    } else {
        "Jsem váš chytrý průvodce O.M.N.I.S. Klepnutím na některou z otázek níže zjistíte, jak pracovat s vlákny, soukromím i podrobnou analýzou."
    }
    val assistantAnswer = customAnswer ?: defaultGreeting

    val faqs = remember(isEnglish) {
        if (isEnglish) {
            listOf(
                "How do I start a new conversation?" to "Open the side menu (top-left icon) and tap '+ New Thread'. You can rename any conversation anytime using the pencil icon.",
                "How do I attach a file or photo?" to "In the bottom chat bar, tap '+' to attach documents (PDF, text, code) or the camera icon to select an image safely via Android Photo Picker.",
                "How can I export a conversation?" to "Tap the three dots (⋮) in the top chat bar and choose Export to PDF or Markdown (.md).",
                "How does O.M.N.I.S. protect my data and verify answers?" to "Before sending any query, O.M.N.I.S. automatically masks sensitive personal details and checks consistency across 8 key perspectives. Generated answers are also reviewed before display.",
                "What happens if the server is busy (HTTP 429)?" to "O.M.N.I.S. runs strictly online via the Server Vault cascade. If a provider hits HTTP 429 or a brief outage, the banner shows the cooldown timer, pauses retries in Circuit Breaker standby, and automatically switches to healthy server keys once available."
            )
        } else {
            listOf(
                "Jak vytvořit novou konverzaci?" to "V bočním menu (ikona vlevo nahoře) klepněte na tlačítko 'NOVÉ' v sekci vláken. Název konverzace můžete kdykoliv upravit ikonou tužky.",
                "Jak přiložit dokument nebo obrázek?" to "Ve spodní liště chatu použijte tlačítko '+' pro přiložení souboru (PDF, text, poznámky) nebo ikonu fotoaparátu pro bezpečný výběr fotky přes systémový Android Photo Picker.",
                "Jak uložit nebo sdílet konverzaci?" to "V horní liště chatu otevřete nabídku tří teček (⋮) a zvolte export do PDF nebo Markdownu (.md).",
                "Jak O.M.N.I.S. chrání soukromí a ověřuje odpovědi?" to "Před odesláním dotazu aplikace automaticky zakrývá citlivé osobní údaje a vyhodnocuje téma z 8 klíčových úhlů pohledu. Každý výstup navíc prochází kontrolou spolehlivosti.",
                "Co se stane při přetížení nebo výpadku sítě?" to "O.M.N.I.S. pracuje výhradně online přes serverovou kaskádu. Při přetížení (HTTP 429) nebo výpadku se zobrazí informační pruh s časovačem, aktivuje se pohotovostní režim jističe a server automaticky zkusí další aktivní klíč v Server Vaultu."
            )
        }
    }

    val filteredFaqs = faqs.filter {
        it.first.contains(searchQuery, ignoreCase = true) || it.second.contains(searchQuery, ignoreCase = true)
    }

    val quickAdvisorPairs = remember(isEnglish) {
        if (isEnglish) {
            listOf(
                "How does 8-angle analysis work?" to "O.M.N.I.S. evaluates your topic across 8 practical perspectives (Systems, Economy, Psychology, Ecology, Law, Security, Physical limits, Society) so important trade-offs are never overlooked.",
                "How do I get the clearest answers?" to "State your goal, key constraints (budget, deadline, location), and what decision you need to make. For everyday wording, keep Standard mode active in Settings.",
                "Where is my history stored?" to "Your conversation history is saved in your PostgreSQL 17 O.M.N.I.S. backend account and mirrored in an encrypted SQLCipher AES-256 cache on your device.",
            )
        } else {
            listOf(
                "Jak funguje analýza z 8 úhlů pohledu?" to "O.M.N.I.S. posoudí vaše téma napříč 8 oblastmi (systém, finance, lidé, příroda, právo, bezpečnost, fyzické limity, společnost), aby vám neunikly důležité souvislosti.",
                "Jak psát dotazy pro nejlepší výsledek?" to "Napište stručně svůj cíl, hlavní omezení (rozpočet, termín) a jaký výstup potřebujete. Pro běžnou srozumitelnou mluvu ponechte v Nastavení režim Běžný uživatel.",
                "Kde se ukládají moje konverzace?" to "Historie je uložena na vašem účtu v serverové databázi PostgreSQL 17 a zároveň bezpečně zašifrována v lokální mezipaměti telefonu (SQLCipher AES-256)."
            )
        }
    }

    val tabTitles = if (isEnglish) {
        listOf("🚀 Quick Start", "❓ FAQ", "🤖 Guide", "⚡ Tips")
    } else {
        listOf("🚀 Rychlý start", "❓ Časté dotazy", "🤖 Průvodce", "⚡ Tipy")
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.85f)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .testTag("smart_help_dialog"),
            shape = RoundedCornerShape(20.dp),
            color = OmnisPanelDark,
            border = BorderStroke(1.dp, OmnisCyan.copy(alpha = 0.6f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(36.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = OmnisCyan.copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, OmnisCyan)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.SmartToy, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(20.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isEnglish) "O.M.N.I.S. SMART HELP" else "O.M.N.I.S. CHYTRÁ NÁPOVĚDA",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 14.sp
                            )
                            Text(
                                text = if (isEnglish) "Interactive guide & everyday tips" else "Interaktivní průvodce a praktické tipy",
                                color = OmnisTextMuted,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("smart_help_close_button")
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = if (isEnglish) "Close" else "Zavřít",
                            tint = OmnisTextLight
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(OmnisBgDark)
                        .horizontalScroll(rememberScrollState())
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tabTitles.forEachIndexed { index, title ->
                        val isSelected = selectedTab == index
                        Surface(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { selectedTab = index }
                                .testTag("smart_help_tab_$index"),
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) OmnisCyan else Color.Transparent
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                            ) {
                                Text(
                                    text = title,
                                    color = if (isSelected) Color.Black else OmnisTextLight,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    when (selectedTab) {
                        0 -> {
                            LazyColumn(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxSize()
                            ) {
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "1. Ask clearly with context" else "1. Zeptejte se jasně a s kontextem",
                                        description = if (isEnglish) {
                                            "Describe what you want to solve, your goal, and any limits. Suggestions above the input box help sharpen short questions automatically."
                                        } else {
                                            "Napište, co řešíte, jaký je váš cíl a případná omezení. Nad vstupním polem vám případně naskočí rychlé návrhy pro upřesnění."
                                        }
                                    )
                                }
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "2. Organize topics into threads" else "2. Rozdělujte témata do vláken",
                                        description = if (isEnglish) {
                                            "In the side drawer, create separate threads for different projects, rename them anytime, or remove old threads."
                                        } else {
                                            "V levém menu si založte samostatné vlákno pro každý projekt nebo téma, kdykoliv je přejmenujte nebo nepotřebné smažte."
                                        }
                                    )
                                }
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "3. Attach documents & scan photos" else "3. Nahrávejte dokumenty a fotky",
                                        description = if (isEnglish) {
                                            "Attach PDFs and text files or pick a photo safely via Photo Picker to extract text through the authenticated O.M.N.I.S. Server OCR proxy."
                                        } else {
                                            "Přiložte PDF nebo textové podklady, případně vyberte obrázek přes systémový Photo Picker pro bezpečné serverové rozpoznání textu (OCR proxy)."
                                        }
                                    )
                                }
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "4. Export to PDF or Markdown" else "4. Exportujte do PDF i Markdownu",
                                        description = if (isEnglish) {
                                            "Save any complete conversation as a formatted PDF report or Markdown (.md) file from the top-right menu (⋮)."
                                        } else {
                                            "Celou konverzaci můžete kdykoliv přes nabídku tří teček (⋮) uložit nebo sdílet jako přehledné PDF či Markdown (.md)."
                                        }
                                    )
                                }
                            }
                        }
                        1 -> {
                            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = {
                                        Text(
                                            text = if (isEnglish) "Search help topics..." else "Hledat v nápovědě...",
                                            color = OmnisTextMuted,
                                            fontSize = 12.sp
                                        )
                                    },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = OmnisCyan) },
                                    singleLine = true,
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = OmnisCyan,
                                        unfocusedBorderColor = OmnisBorderDark,
                                        focusedTextColor = Color.White,
                                        unfocusedTextColor = Color.White,
                                        focusedContainerColor = OmnisBgDark,
                                        unfocusedContainerColor = OmnisBgDark
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                )

                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    items(filteredFaqs) { faq ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = OmnisBgDark,
                                            border = BorderStroke(1.dp, OmnisBorderDark)
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp)) {
                                                Text(
                                                    text = faq.first,
                                                    color = OmnisCyan,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 13.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                                Spacer(modifier = Modifier.height(4.dp))
                                                Text(
                                                    text = faq.second,
                                                    color = OmnisTextLight,
                                                    fontSize = 12.sp,
                                                    fontFamily = FontFamily.Monospace
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        2 -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 120.dp),
                                    shape = RoundedCornerShape(12.dp),
                                    color = OmnisBgDark,
                                    border = BorderStroke(1.dp, OmnisBorderDark)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Icon(Icons.Default.Psychology, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(18.dp))
                                            Text(
                                                text = if (isEnglish) "Guide answer:" else "Odpověď průvodce:",
                                                color = OmnisCyan,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 12.sp,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }
                                        Text(
                                            text = assistantAnswer,
                                            color = Color.White,
                                            fontSize = 13.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                }

                                Text(
                                    text = if (isEnglish) "Quick questions:" else "Rychlé dotazy:",
                                    color = OmnisTextMuted,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace
                                )

                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    quickAdvisorPairs.forEach { (q, a) ->
                                        Surface(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { customAnswer = a },
                                            shape = RoundedCornerShape(8.dp),
                                            color = OmnisPanelDark,
                                            border = BorderStroke(1.dp, OmnisBorderDark)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(12.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween
                                            ) {
                                                Text(q, color = OmnisTextLight, fontSize = 12.sp, fontFamily = FontFamily.Monospace, modifier = Modifier.weight(1f))
                                                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = OmnisCyan, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        3 -> {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "⚡ Everyday Tips" else "⚡ Praktické tipy pro každý den",
                                        description = if (isEnglish) {
                                            "• Tap the microphone icon to dictate your question.\n• Switch between CZ and EN anytime in Settings or the top bar.\n• Export important conversations to Markdown or PDF for easy sharing."
                                        } else {
                                            "• Pro rychlé diktování dotazu použijte ikonu mikrofonu.\n• Mezi češtinou a angličtinou můžete kdykoliv přepnout v horní liště nebo Nastavení.\n• Důležitá vlákna si vyexportujte do PDF nebo Markdownu pro snadnou archivaci."
                                        }
                                    )
                                }
                                item {
                                    HelpCard(
                                        title = if (isEnglish) "🛡️ Privacy & Protection" else "🛡️ Soukromí a ochrana dat",
                                        description = if (isEnglish) {
                                            "O.M.N.I.S. uses a Zero-Secret APK (no LLM API keys stored on device), protects local cache with Android KeyStore + SQLCipher, and enforces role-based access control."
                                        } else {
                                            "O.M.N.I.S. používá Zero-Secret APK bez lokálních API klíčů, chrání lokální mezipaměť pomocí Android KeyStore + SQLCipher a důsledně vymáhá přístupová oprávnění."
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = OmnisCyan, contentColor = Color.Black),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = if (isEnglish) "Got it, close help" else "Rozumím, zavřít nápovědu",
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
fun HelpCard(title: String, description: String) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = OmnisBgDark,
        border = BorderStroke(1.dp, OmnisBorderDark),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                color = OmnisCyan,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = description,
                color = OmnisTextLight,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}
