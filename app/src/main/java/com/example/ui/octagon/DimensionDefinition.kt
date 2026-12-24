package com.example.ui.octagon

import androidx.compose.ui.graphics.Color
import com.example.data.OmnisRecord

data class DimensionDefinition(
    val key: String,
    val name: String,
    val desc: String,
    val color: Color,
    val getter: (OmnisRecord) -> Float
)

val OMNIS_8D_DIMENSIONS = listOf(
    DimensionDefinition("Sys", "Systémová topologie", "Úzká hrdla, SPOF a vazby", Color(0xFF60A5FA)) { it.valSys },
    DimensionDefinition("Econ", "Ekonomika zdrojů", "Cena/výkon, tokeny a ROI", Color(0xFFFBBF24)) { it.valEcon },
    DimensionDefinition("Psych", "Kognitivní zátěž", "Tření a chyby operátora", Color(0xFFC084FC)) { it.valPsych },
    DimensionDefinition("Eco", "Entropie a dluh", "Udržitelnost a degradace", Color(0xFF34D399)) { it.valEco },
    DimensionDefinition("Law", "Pravidla a limity", "GDPR, AI Act, SLA a invarianty", Color(0xFFFB7185)) { it.valLaw },
    DimensionDefinition("Sec", "Odolnost a selhání", "Red Team a Black Swan", Color(0xFFEF4444)) { it.valSec },
    DimensionDefinition("Phys", "Exekuční realita", "Latence, paměť a I/O limity", Color(0xFFFB923C)) { it.valPhys },
    DimensionDefinition("Soc", "Dopad na aktéry", "Rozhraní a konflikty zájmů", Color(0xFFF472B6)) { it.valSoc }
)
