package app.foxify.vpn.data

import java.util.Locale

/**
 * Resolves ISO 3166-1 alpha-2 and alpha-3 country codes to bundled PNG flag assets
 * (`assets/flags/<iso2>.png`) and localized country names (English & Persian).
 */
object FlagCatalog {

    private val alpha3ToAlpha2 = mapOf(
        "ALB" to "al", "ARE" to "ae", "ARG" to "ar", "ARM" to "am", "AUS" to "au",
        "AUT" to "at", "AZE" to "az", "BEL" to "be", "BGR" to "bg", "BRA" to "br",
        "CAN" to "ca", "CHE" to "ch", "CHL" to "cl", "COL" to "co", "CRI" to "cr",
        "CYP" to "cy", "CZE" to "cz", "DEU" to "de", "DNK" to "dk", "ESP" to "es",
        "EST" to "ee", "FIN" to "fi", "FRA" to "fr", "GBR" to "gb", "GEO" to "ge",
        "GRC" to "gr", "HKG" to "hk", "HRV" to "hr", "HUN" to "hu", "IDN" to "id",
        "IND" to "in", "IRL" to "ie", "ISL" to "is", "ISR" to "il", "ITA" to "it",
        "JPN" to "jp", "KOR" to "kr", "LTU" to "lt", "LUX" to "lu", "LVA" to "lv",
        "MDA" to "md", "MEX" to "mx", "MKD" to "mk", "MLT" to "mt", "MYS" to "my",
        "NGA" to "ng", "NLD" to "nl", "NOR" to "no", "NZL" to "nz", "PER" to "pe",
        "PHL" to "ph", "POL" to "pl", "PRT" to "pt", "ROU" to "ro", "SGP" to "sg",
        "SRB" to "rs", "SVK" to "sk", "SVN" to "si", "SWE" to "se", "THA" to "th",
        "TUR" to "tr", "TWN" to "tw", "UKR" to "ua", "USA" to "us", "VNM" to "vn",
        "ZAF" to "za"
    )

    private val persianCountryNames = mapOf(
        "REC" to "پیشنهادی (سریع‌ترین)",
        "AL" to "آلبانی",
        "AR" to "آرژانتین",
        "AT" to "اتریش",
        "AU" to "استرالیا",
        "BE" to "بلژیک",
        "BG" to "بلغارستان",
        "BR" to "برزیل",
        "CA" to "کانادا",
        "CH" to "سوئیس",
        "CL" to "شیلی",
        "CO" to "کلمبیا",
        "CY" to "قبرس",
        "CZ" to "جمهوری چک",
        "DE" to "آلمان",
        "DK" to "دانمارک",
        "EE" to "استونی",
        "ES" to "اسپانیا",
        "FI" to "فنلاند",
        "FR" to "فرانسه",
        "GB" to "بریتانیا",
        "GR" to "یونان",
        "HK" to "هنگ‌کنگ",
        "HR" to "کرواسی",
        "HU" to "مجارستان",
        "IE" to "ایرلند",
        "IL" to "اسرائیل",
        "IN" to "هند",
        "IS" to "ایسلند",
        "IT" to "ایتالیا",
        "JP" to "ژاپن",
        "KR" to "کره جنوبی",
        "LT" to "لیتوانی",
        "LU" to "لوکزامبورگ",
        "LV" to "لتونی",
        "MD" to "مولداوی",
        "MX" to "مکزیک",
        "MY" to "مالزی",
        "NL" to "هلند",
        "NO" to "نروژ",
        "NZ" to "نیوزیلند",
        "PE" to "پرو",
        "PL" to "لهستان",
        "PT" to "پرتغال",
        "RO" to "رومانی",
        "RS" to "صربستان",
        "SE" to "سوئد",
        "SG" to "سنگاپور",
        "SI" to "اسلوونی",
        "SK" to "اسلواکی",
        "TH" to "تایلند",
        "TR" to "ترکیه",
        "TW" to "تایوان",
        "UA" to "اوکراین",
        "US" to "ایالات متحده",
        "ZA" to "آفریقای جنوبی"
    )

    fun flagAssetPath(countryCode: String): String? {
        val normalized = countryCode.trim().uppercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized == "REC" || normalized == "AUTO") return null
        val iso2 = when (normalized.length) {
            2 -> normalized.lowercase(Locale.ROOT)
            3 -> alpha3ToAlpha2[normalized] ?: return null
            else -> return null
        }
        val mapped = if (iso2 == "uk") "gb" else iso2
        return "flags/$mapped.png"
    }

    fun localizedCountryName(code: String, fallbackEnglishName: String, isPersian: Boolean): String {
        val upper = code.trim().uppercase(Locale.ROOT)
        if (!isPersian) {
            return if (upper == "REC") "Recommended" else fallbackEnglishName
        }
        val iso2 = if (upper.length == 3) alpha3ToAlpha2[upper]?.uppercase(Locale.ROOT) ?: upper else upper
        return persianCountryNames[iso2] ?: fallbackEnglishName
    }
}
