package com.aistra.hail.app

/** A saved Apps-tab category selection; filtering uses the final device-aware rating. */
enum class AppRiskFilter(val preferenceValue: String, val level: RiskLevel?) {
    ALL("all", null),
    RECOMMENDED("recommended", RiskLevel.RECOMMENDED),
    CAUTION("caution", RiskLevel.CAUTION),
    RISKY("risky", RiskLevel.RISKY),
    UNSAFE("unsafe", RiskLevel.UNSAFE),
    UNKNOWN("unknown", RiskLevel.UNKNOWN);

    fun matches(risk: RiskLevel): Boolean = level == null || level == risk

    companion object {
        fun fromPreference(value: String?): AppRiskFilter =
            entries.firstOrNull { it.preferenceValue == value } ?: ALL
    }
}
