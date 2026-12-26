package com.tvapp.domain

import java.text.Normalizer

/**
 * Strips noisy IPTV prefixes, country codes, brackets, and resolution/codec tags so that
 * searching "espn" cleanly ranks "US| ESPN 1 FHD [60FPS]" right at the top.
 */
object NameNormalizer {
    private val leadingNumberRegex = Regex("^\\s*\\d{1,5}\\s*[.\\-|:)]\\s*")
    private val countryPrefixRegex = Regex(
        "^\\s*(?:US|USA|UK|GB|CA|CAN|IN|IND|PK|EU|FR|DE|ES|IT|PT|AR|BR|MX|NL|VIP|EN|ENG|RAW|INT|4K)\\s*[|:\\-/>]+\\s*",
        RegexOption.IGNORE_CASE
    )
    private val bracketTagRegex = Regex(
        "\\[(?:4K|UHD|FHD|HD|SD|HEVC|H\\.?265|H\\.?264|60FPS|50FPS|RAW|VIP|BACKUP|ALT|MULTI|SUB|DUB|EN|US|UK)[^]]*]",
        RegexOption.IGNORE_CASE
    )
    private val standaloneTagRegex = Regex(
        "\\b(?:FHD|UHD|HD|SD|4K|8K|1080P|720P|2160P|HEVC|H\\.?265|H\\.?264|60FPS|50FPS|RAW|VIP|HQ|LQ|H265)\\b",
        RegexOption.IGNORE_CASE
    )
    private val punctuationRegex = Regex("[|_•·/\\\\:()\\[\\]{},]+")
    private val multiSpaceRegex = Regex("\\s+")

    fun clean(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        s = leadingNumberRegex.replace(s, "")
        // Some channels stack prefixes like "US| VIP| ESPN HD"
        repeat(2) {
            s = countryPrefixRegex.replace(s, "")
        }
        s = bracketTagRegex.replace(s, " ")
        s = standaloneTagRegex.replace(s, " ")
        s = punctuationRegex.replace(s, " ")
        s = multiSpaceRegex.replace(s, " ").trim()
        return if (s.isBlank()) raw.trim() else s
    }

    fun searchKey(raw: String): String =
        clean(raw).lowercase().replace(Regex("[^a-z0-9\\s]"), " ").replace(multiSpaceRegex, " ").trim()

    fun toFtsPrefixQuery(rawQuery: String): String {
        val tokens = rawQuery.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .trim()
            .split(multiSpaceRegex)
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "$it*" }
    }

    data class TmdbQueryCandidate(
        val title: String,
        val year: String = ""
    )

    private val tmdbLeadingPrefixRegex = Regex(
        "^\\s*(?:HINDI|PUNJABI|ENGLISH|TAMIL|TELUGU|MARATHI|GUJARATI|MALAYALAM|BENGALI|KANNADA|URDU|FRENCH|SPANISH|GERMAN|ITALIAN|PORTUGUESE|POLISH|ARABIC|RUSSIAN|TURKISH|PERSIAN|FARSI|DUTCH|SWEDISH|THAI|VIETNAMESE|INDONESIAN|GREEK|HEBREW|UKRAINIAN|ROMANIAN|CZECH|HUNGARIAN|NORWEGIAN|DANISH|FINNISH|FILIPINO|TAGALOG|KOREAN|JAPANESE|CHINESE|MANDARIN|CANTONESE|BHOJPURI|ODIA|ORIYA|ASSAMESE|BOLLYWOOD|HOLLYWOOD|SOUTH|INDIAN|PAKISTANI|US|USA|UK|GB|CA|CAN|IN|IND|PK|EU|FR|DE|ES|IT|PT|PL|RU|AR|BR|MX|NL|TR|KR|JP|CN|VIP|EN|ENG|RAW|INT|4K|UHD|FHD|HD|SONY\\s+SET|STAR\\s*PLUS|ZEE\\s*TV|COLORS(?:\\s*TV)?)\\s*[|:\\-/>]+\\s*",
        RegexOption.IGNORE_CASE
    )
    private val tmdbYearExtractRegex = Regex("(?:\\(|\\[|\\b)((?:19|20)\\d{2})(?:\\)|\\]|\\b)")
    private val tmdbParenTagRegex = Regex(
        "\\((?:[^)]*(?:hindi|english|punjabi|tamil|telugu|marathi|gujarati|malayalam|bengali|bangla|kannada|urdu|bhojpuri|odia|oriya|assamese|french|francais|spanish|espanol|german|deutsch|italian|italiano|portuguese|portugues|polish|polski|arabic|russian|korean|japanese|chinese|mandarin|cantonese|turkish|persian|farsi|dutch|swedish|thai|vietnamese|indonesian|greek|hebrew|ukrainian|romanian|czech|hungarian|norwegian|danish|finnish|filipino|tagalog|dubbed|dual\\s*audio|multi\\s*audio|subbed|vostfr|unrated|extended|director'?s\\s*cut|4k|uhd|fhd|hd|cam|remastered)[^)]*|(?:en|eng|hi|hin|fr|fre|fra|es|esp|spa|pt|por|de|ger|deu|it|ita|pl|pol|ru|rus|ar|ara|ko|kor|ja|jpn|jap|zh|chi|tr|tur|ta|tam|te|tel|pa|pun|ml|mal|kn|kan|bn|ben|mr|mar|gu|guj|ur|urd|nl|dut|sv|swe|th|tha|vi|vie|id|ind|el|gre|he|heb|uk|ukr|ro|rom|cs|cze|hu|hun|no|nor|da|dan|fi|fin|multi|sub|dub|vostfr)|\\d{4})\\)",
        RegexOption.IGNORE_CASE
    )
    private val tmdbTrailingLangRegex = Regex(
        "\\s*[\\-–—|]+\\s*(?:hindi|english|punjabi|tamil|telugu|marathi|gujarati|malayalam|bengali|bangla|kannada|urdu|bhojpuri|odia|oriya|assamese|french|spanish|german|italian|portuguese|polish|arabic|russian|korean|japanese|chinese|turkish|persian|farsi|dutch|swedish|thai|vietnamese|indonesian|greek|hebrew|ukrainian|romanian|czech|hungarian|norwegian|danish|finnish|filipino|tagalog|dubbed|dual\\s*audio|multi\\s*audio)\\s*$",
        RegexOption.IGNORE_CASE
    )
    private val tmdbBracketTagRegex = Regex("\\[[^]]*]")
    private val tmdbSeasonEpisodeRegex = Regex(
        "\\b(?:S\\d{1,2}(?:\\s*E\\d{1,2})?|Season\\s*\\d{1,2}|Complete\\s+Series|Ep\\.?\\s*\\d{1,3})\\b",
        RegexOption.IGNORE_CASE
    )
    private val tmdbNoiseTokenRegex = Regex(
        "\\b(?:FHD|UHD|HD|SD|4K|8K|1080P|720P|2160P|480P|HEVC|H\\.?265|H\\.?264|X264|X265|WEB[\\-\\s]?DL|WEB[\\-\\s]?RIP|BLURAY|BLU[\\-\\s]?RAY|BRRIP|HDR|HDR10|DV|ATMOS|DD5\\.?1|AAC|DUAL\\s+AUDIO|MULTI\\s+AUDIO|DUBBED|RAW|VIP|HQ|LQ|H265|CAM|TS|HDCAM)\\b",
        RegexOption.IGNORE_CASE
    )
    private val tmdbTrailingDashCamRegex = Regex("\\s*[\\-–—|]+\\s*(?:CAM|TS|HDTS|PRE[\\-]?DVD|SCREENER|NEW)?\\s*$", RegexOption.IGNORE_CASE)
    private val tmdbLeadingLangOnlyRegex = Regex(
        "^\\s*(?:HINDI|PUNJABI|ENGLISH|TAMIL|TELUGU|MARATHI|GUJARATI|MALAYALAM|BENGALI|URDU)\\s+",
        RegexOption.IGNORE_CASE
    )

    private fun stripDiacritics(raw: String): String {
        if (raw.isEmpty()) return ""
        return Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }

    private fun stripTitleForTmdb(raw: String): String {
        var s = stripDiacritics(raw.trim())
        if (s.isEmpty()) return ""
        s = leadingNumberRegex.replace(s, "")
        // Stack up to 3 leading IPTV prefixes like "HINDI | 4K | SONY SET: Title"
        repeat(3) {
            s = tmdbLeadingPrefixRegex.replace(s, "")
        }
        s = tmdbBracketTagRegex.replace(s, " ")
        s = tmdbParenTagRegex.replace(s, " ")
        s = tmdbSeasonEpisodeRegex.replace(s, " ")
        s = tmdbNoiseTokenRegex.replace(s, " ")
        s = tmdbYearExtractRegex.replace(s) { m ->
            val yr = m.groupValues[1]
            // Preserve legitimate numeric titles like "1917" or "2012" only when that's the entire title
            if (s.trim() == yr) yr else " "
        }
        s = tmdbTrailingLangRegex.replace(s, "")
        s = tmdbTrailingDashCamRegex.replace(s, "")
        // Replace separators like "|", "_" with spaces while keeping "&", "'", "-" inside words
        s = s.replace(Regex("[|_•·/\\\\]+"), " ")
        s = s.replace(Regex("[:;,]+"), " ")
        s = multiSpaceRegex.replace(s, " ").trim().trim('-', '–', '—', ' ')
        // If stripping left a single leading language word before a multi-word title, keep as-is unless obvious IPTV prefix
        if (s.split(' ').size >= 3 && tmdbLeadingLangOnlyRegex.containsMatchIn(raw) && !raw.trimStart().startsWith("English Patient", true)) {
            val withoutLang = tmdbLeadingLangOnlyRegex.replace(s, "").trim()
            if (withoutLang.length >= 3 && !raw.contains(":")) {
                // Keep original unless it's clearly tagged (handled above via prefix regex)
            }
        }
        return s
    }

    private fun extractYear(fallbackYear: String, vararg sources: String): String {
        val cleanFallback = fallbackYear.trim()
        tmdbYearExtractRegex.find(cleanFallback)?.groupValues?.getOrNull(1)?.let { return it }
        for (src in sources) {
            val parenMatch = Regex("[(\\[]\\s*((?:19|20)\\d{2})\\s*[)\\]]").find(src)?.groupValues?.getOrNull(1)
            if (parenMatch != null) return parenMatch
            // Only extract trailing unparenthesized year (so "2012" or "1917" isn't stolen as a release year)
            val trimmed = src.trim()
            val trailingMatch = Regex("\\s+((?:19|20)\\d{2})\\s*$").find(trimmed)?.groupValues?.getOrNull(1)
            if (trailingMatch != null) return trailingMatch
        }
        return ""
    }

    fun cleanForTmdb(
        name: String,
        originalName: String = "",
        fallbackYear: String = ""
    ): TmdbQueryCandidate {
        val year = extractYear(fallbackYear, name, originalName)
        val primary = stripTitleForTmdb(name)
        val chosen = if (primary.isNotBlank()) primary else stripTitleForTmdb(originalName)
        return TmdbQueryCandidate(
            title = chosen.ifBlank { name.trim() },
            year = year
        )
    }

    fun fallbackTmdbCandidate(
        name: String,
        originalName: String,
        fallbackYear: String = ""
    ): TmdbQueryCandidate? {
        if (originalName.isBlank()) return null
        val primary = cleanForTmdb(name, originalName, fallbackYear)
        val altTitle = stripTitleForTmdb(originalName)
        if (altTitle.isBlank()) return null
        if (altTitle.equals(primary.title, ignoreCase = true)) return null
        return TmdbQueryCandidate(title = altTitle, year = primary.year)
    }

    fun tmdbCacheKey(
        type: String,
        name: String,
        originalName: String = "",
        year: String = ""
    ): String {
        val cand = cleanForTmdb(name, originalName, year)
        val normTitle = stripDiacritics(cand.title).lowercase()
            .replace(Regex("['’]"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(multiSpaceRegex, " ")
            .trim()
        val mediaKind = if (type.equals("SERIES", ignoreCase = true) || type.equals("TV", ignoreCase = true)) {
            "tv"
        } else {
            "movie"
        }
        return "$mediaKind:$normTitle:${cand.year}"
    }

    data class MediaVariantInfo(
        val baseKey: String,
        val displayTitle: String,
        val year: String,
        val languageCode: String,
        val languageLabel: String,
        val quality: String,
        val isDualAudio: Boolean,
        val isDubbed: Boolean,
        val sortRank: Int
    )

    private val languagePatterns: List<Triple<Regex, String, String>> = listOf(
        Triple(Regex("\\b(?:dual\\s*audio|multi\\s*audio)\\b", RegexOption.IGNORE_CASE), "DUAL", "Dual Audio"),
        Triple(Regex("\\b(?:english|eng)\\b", RegexOption.IGNORE_CASE), "EN", "English"),
        Triple(Regex("\\b(?:hindi|hin)\\b", RegexOption.IGNORE_CASE), "HI", "Hindi"),
        Triple(Regex("\\b(?:tamil|tam)\\b", RegexOption.IGNORE_CASE), "TA", "Tamil"),
        Triple(Regex("\\b(?:telugu|tel)\\b", RegexOption.IGNORE_CASE), "TE", "Telugu"),
        Triple(Regex("\\b(?:punjabi|pun)\\b", RegexOption.IGNORE_CASE), "PA", "Punjabi"),
        Triple(Regex("\\b(?:urdu|urd)\\b", RegexOption.IGNORE_CASE), "UR", "Urdu"),
        Triple(Regex("\\b(?:spanish|esp|espanol|spa)\\b", RegexOption.IGNORE_CASE), "ES", "Spanish"),
        Triple(Regex("\\b(?:french|francais|fre|fra)\\b", RegexOption.IGNORE_CASE), "FR", "French"),
        Triple(Regex("\\b(?:portuguese|portugues|por)\\b", RegexOption.IGNORE_CASE), "PT", "Portuguese"),
        Triple(Regex("\\b(?:polish|polski|pol)\\b", RegexOption.IGNORE_CASE), "PL", "Polish"),
        Triple(Regex("\\b(?:german|deutsch|ger|deu)\\b", RegexOption.IGNORE_CASE), "DE", "German"),
        Triple(Regex("\\b(?:italian|italiano|ita)\\b", RegexOption.IGNORE_CASE), "IT", "Italian"),
        Triple(Regex("\\b(?:russian|rus)\\b", RegexOption.IGNORE_CASE), "RU", "Russian"),
        Triple(Regex("\\b(?:arabic|ara)\\b", RegexOption.IGNORE_CASE), "AR", "Arabic"),
        Triple(Regex("\\b(?:korean|kor)\\b", RegexOption.IGNORE_CASE), "KO", "Korean"),
        Triple(Regex("\\b(?:japanese|jpn|jap)\\b", RegexOption.IGNORE_CASE), "JA", "Japanese"),
        Triple(Regex("\\b(?:chinese|mandarin|cantonese|chi)\\b", RegexOption.IGNORE_CASE), "ZH", "Chinese"),
        Triple(Regex("\\b(?:turkish|tur)\\b", RegexOption.IGNORE_CASE), "TR", "Turkish"),
        Triple(Regex("\\b(?:persian|farsi)\\b", RegexOption.IGNORE_CASE), "FA", "Persian"),
        Triple(Regex("\\b(?:dutch|dut)\\b", RegexOption.IGNORE_CASE), "NL", "Dutch"),
        Triple(Regex("\\b(?:swedish|swe)\\b", RegexOption.IGNORE_CASE), "SV", "Swedish"),
        Triple(Regex("\\b(?:thai|tha)\\b", RegexOption.IGNORE_CASE), "TH", "Thai"),
        Triple(Regex("\\b(?:vietnamese|vie)\\b", RegexOption.IGNORE_CASE), "VI", "Vietnamese"),
        Triple(Regex("\\b(?:indonesian|ind)\\b", RegexOption.IGNORE_CASE), "ID", "Indonesian"),
        Triple(Regex("\\b(?:greek|gre)\\b", RegexOption.IGNORE_CASE), "EL", "Greek"),
        Triple(Regex("\\b(?:hebrew|heb)\\b", RegexOption.IGNORE_CASE), "HE", "Hebrew"),
        Triple(Regex("\\b(?:ukrainian|ukr)\\b", RegexOption.IGNORE_CASE), "UK", "Ukrainian"),
        Triple(Regex("\\b(?:romanian|rom)\\b", RegexOption.IGNORE_CASE), "RO", "Romanian"),
        Triple(Regex("\\b(?:czech|cze)\\b", RegexOption.IGNORE_CASE), "CS", "Czech"),
        Triple(Regex("\\b(?:hungarian|hun)\\b", RegexOption.IGNORE_CASE), "HU", "Hungarian"),
        Triple(Regex("\\b(?:norwegian|nor)\\b", RegexOption.IGNORE_CASE), "NO", "Norwegian"),
        Triple(Regex("\\b(?:danish|dan)\\b", RegexOption.IGNORE_CASE), "DA", "Danish"),
        Triple(Regex("\\b(?:finnish|fin)\\b", RegexOption.IGNORE_CASE), "FI", "Finnish"),
        Triple(Regex("\\b(?:filipino|tagalog)\\b", RegexOption.IGNORE_CASE), "TL", "Filipino"),
        Triple(Regex("\\b(?:marathi|mar)\\b", RegexOption.IGNORE_CASE), "MR", "Marathi"),
        Triple(Regex("\\b(?:gujarati|guj)\\b", RegexOption.IGNORE_CASE), "GU", "Gujarati"),
        Triple(Regex("\\b(?:malayalam|mal)\\b", RegexOption.IGNORE_CASE), "ML", "Malayalam"),
        Triple(Regex("\\b(?:bengali|bangla|ben)\\b", RegexOption.IGNORE_CASE), "BN", "Bengali"),
        Triple(Regex("\\b(?:kannada|kan)\\b", RegexOption.IGNORE_CASE), "KN", "Kannada"),
        Triple(Regex("\\bbhojpuri\\b", RegexOption.IGNORE_CASE), "BHO", "Bhojpuri"),
        Triple(Regex("\\b(?:odia|oriya)\\b", RegexOption.IGNORE_CASE), "OR", "Odia"),
        Triple(Regex("\\bassamese\\b", RegexOption.IGNORE_CASE), "AS", "Assamese")
    )

    private val shortCodeLabels = mapOf(
        "EN" to "English",
        "HI" to "Hindi",
        "FR" to "French",
        "ES" to "Spanish",
        "PT" to "Portuguese",
        "PL" to "Polish",
        "DE" to "German",
        "IT" to "Italian",
        "RU" to "Russian",
        "AR" to "Arabic",
        "KO" to "Korean",
        "JA" to "Japanese",
        "ZH" to "Chinese",
        "TR" to "Turkish",
        "FA" to "Persian",
        "NL" to "Dutch",
        "SV" to "Swedish",
        "TH" to "Thai",
        "VI" to "Vietnamese",
        "ID" to "Indonesian",
        "EL" to "Greek",
        "HE" to "Hebrew",
        "UK" to "Ukrainian",
        "RO" to "Romanian",
        "CS" to "Czech",
        "HU" to "Hungarian",
        "NO" to "Norwegian",
        "DA" to "Danish",
        "FI" to "Finnish",
        "TL" to "Filipino",
        "TA" to "Tamil",
        "TE" to "Telugu",
        "PA" to "Punjabi",
        "UR" to "Urdu",
        "MR" to "Marathi",
        "GU" to "Gujarati",
        "ML" to "Malayalam",
        "BN" to "Bengali",
        "KN" to "Kannada"
    )
    private val taggedShortCodeRegex = Regex(
        "(?:[(\\[]\\s*([A-Z]{2})\\s*[)\\]]|^\\s*([A-Z]{2})\\s*[|:\\-/>]+)",
        RegexOption.IGNORE_CASE
    )

    private fun detectLanguage(text: String): Triple<String, String, Boolean>? {
        if (text.isBlank()) return null
        val ascii = stripDiacritics(text)
        // Only match short 2-letter codes inside parens/brackets or leading "XX |" prefix
        // so bare words like "It", "No", "Or", "In" in movie titles never false-match.
        for (match in taggedShortCodeRegex.findAll(ascii)) {
            val code = (match.groupValues[1].ifBlank { match.groupValues[2] }).uppercase()
            val label = shortCodeLabels[code]
            if (label != null) {
                return Triple(code, label, false)
            }
        }
        // Check explicit "Hindi", "English", "Portuguese", "Polish", etc. inside tags, prefixes, or words
        val padded = ascii.replace(Regex("[|()\\[\\]{}:/_\\-]+"), " ")
        for ((regex, code, label) in languagePatterns) {
            if (regex.containsMatchIn(padded)) {
                return Triple(code, label, code == "DUAL")
            }
        }
        return null
    }

    private fun detectQuality(text: String): String {
        if (text.isBlank()) return ""
        return when {
            Regex("\\b(?:4K|UHD|2160P)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "4K"
            Regex("\\b(?:FHD|1080P)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "FHD"
            Regex("\\b(?:HD|720P)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "HD"
            Regex("\\b(?:CAM|HDCAM|TS|HDTS)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) -> "CAM"
            else -> ""
        }
    }

    fun extractMediaVariant(
        name: String,
        originalName: String = "",
        year: String = "",
        categoryTitle: String = ""
    ): MediaVariantInfo {
        val cand = cleanForTmdb(name, originalName, year)
        val baseKey = stripDiacritics(cand.title).lowercase()
            .replace(Regex("['’]"), "")
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(multiSpaceRegex, " ")
            .trim()
            .ifBlank { name.trim().lowercase() }

        val titleLang = detectLanguage(name)
        val catLang = if (titleLang == null) detectLanguage(categoryTitle) else null
        val langTriple = titleLang ?: catLang ?: Triple("EN", "English", false)
        val isDubbed = Regex("\\b(?:dub|dubbed)\\b", RegexOption.IGNORE_CASE).containsMatchIn(name) ||
            Regex("\\b(?:dub|dubbed)\\b", RegexOption.IGNORE_CASE).containsMatchIn(categoryTitle)
        val quality = detectQuality(name).ifBlank { detectQuality(categoryTitle) }

        val langRank = when (langTriple.first) {
            "EN" -> 0
            "DUAL" -> 1
            "HI" -> 2
            else -> 3
        }
        val qualRank = when (quality) {
            "4K" -> 0
            "FHD" -> 1
            "HD" -> 2
            "" -> 3
            "CAM" -> 9
            else -> 4
        }
        val camPenalty = if (quality == "CAM") 100 else 0
        val dubPenalty = if (isDubbed) 1 else 0
        val sortRank = camPenalty + (langRank * 10) + qualRank + dubPenalty

        return MediaVariantInfo(
            baseKey = baseKey,
            displayTitle = cand.title.ifBlank { name.trim() },
            year = cand.year,
            languageCode = langTriple.first,
            languageLabel = langTriple.second,
            quality = quality,
            isDualAudio = langTriple.third,
            isDubbed = isDubbed,
            sortRank = sortRank
        )
    }
}
