package com.example.engine

import com.example.model.CommentRecord
import com.example.model.CommentStatus
import com.example.model.TargetUserProfile
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

data class ParsedProxy(
    val okHttpProxy: Proxy,
    val username: String? = null,
    val password: String? = null,
    val normalizedUrl: String
)

data class TimeRuleResult(
    val status: CommentStatus,
    val reason: String,
    val timeSummary: String,
    val diffHours: Double?
)

data class CmtDateFields(
    val cmtTs: Double? = null,
    val cmtDate: String = "",
    val cmtDateVn: String = "",
    val cmtDay: Int? = null
)

data class DateParts(
    val iso: String,
    val day: Int,
    val month: Int,
    val year: Int?
)

data class UrlParts(
    val videoId: String?,
    val commentId: String?,
    val author: String,
    val mediaType: String
)

data class CommenterIdentity(
    val nick: String,
    val handle: String,
    val uid: String
)

object TikTokTextUtils {
    val VN_TZ: TimeZone = TimeZone.getTimeZone("GMT+07:00")

    val TIKTOK_URL_RE = Regex("^https?://(?:[a-z0-9-]+\\.)?tiktok\\.com/", RegexOption.IGNORE_CASE)
    val SHORT_TIKTOK_RE = Regex(
        "^https?://(?:(?:vm|vt|t|lite)\\.tiktok\\.com/|(?:www\\.|m\\.)?tiktok\\.com/t/)",
        RegexOption.IGNORE_CASE
    )
    val EXTRACT_TIKTOK_URLS_RE = Regex(
        "(?:https?://)?(?:[a-z0-9-]+\\.)?tiktok\\.com/[^\\s<>\"'\\])]+",
        RegexOption.IGNORE_CASE
    )
    val VIDEO_PATH_RE = Regex("/(?:@[^/?#]+/)?(?:video|photo|v)/(\\d+)", RegexOption.IGNORE_CASE)
    val EMBED_VIDEO_PATH_RE = Regex("/(?:embed/v2|i18n/share/video)/(\\d+)", RegexOption.IGNORE_CASE)
    val SHORT_CODE_RE = Regex(
        "https?://(?:(?:vm|vt|t|lite)\\.tiktok\\.com|(?:www\\.|m\\.)?tiktok\\.com/t)/([A-Za-z0-9_-]+)",
        RegexOption.IGNORE_CASE
    )
    val ZERO_WIDTH_RE = Regex("[\\u200b-\\u200f\\u202a-\\u202e\\u2060\\ufeff]")
    val COMBINING_MARKS_RE = Regex("\\p{InCombiningDiacriticalMarks}+")
    val ASCII_TOKEN_RE = Regex("[A-Za-z0-9._-]{3,}")
    val DIGITS_RE = Regex("^\\d+(?:\\.\\d+)?$")
    val ISO_DATE_RE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    val FALLBACK_CMT_DATE_RE = Regex("Cmt:\\s*(\\d{1,2})/(\\d{1,2})", RegexOption.IGNORE_CASE)

    val SKIP_VIDEO_AUTHOR_KEYS = setOf(
        "video_author", "aweme_author", "item_author",
        "video_info", "aweme_info", "video_owner"
    )

    private val TRIM_TRAILING_CHARS = charArrayOf(
        '.', ',', ';', ':', '!', '?', '"', '\'', '”', '’', ')', '>', ']', '}', '…'
    )

    fun cleanSingleLine(text: String?): String {
        val cleaned = ZERO_WIDTH_RE.replace(text ?: "", "")
        return cleaned.replace(Regex("\\s+"), " ").trim()
    }

    fun normIdentity(text: String?): String {
        val noZw = ZERO_WIDTH_RE.replace(text ?: "", "")
        val nfkc = Normalizer.normalize(noZw, Normalizer.Form.NFKC)
        return nfkc.trim().replace(Regex("\\s+"), " ").trimStart('@').lowercase(Locale.ROOT)
    }

    fun stripAccents(text: String?): String {
        val nfd = Normalizer.normalize(text ?: "", Normalizer.Form.NFD)
        return COMBINING_MARKS_RE.replace(nfd, "")
    }

    fun matchesCommentKeyword(content: String?, kwCmt: String?): Boolean {
        val kw = cleanSingleLine(kwCmt).lowercase(Locale.ROOT)
        if (kw.isEmpty()) return true
        val txt = cleanSingleLine(content).lowercase(Locale.ROOT)
        if (txt.contains(kw)) return true
        return stripAccents(txt).contains(stripAccents(kw))
    }

    fun extractSafeSearchToken(displayName: String?, handle: String = ""): String {
        val h = cleanSingleLine(handle)
        if (h.isNotEmpty() && ASCII_TOKEN_RE.matches(h)) return h
        val clean = cleanSingleLine(displayName)
        if (clean.isEmpty()) return ""
        val trimSet = ".,-_|/()[]".toCharArray()
        val parts = clean.split(" ")
            .map { it.trim(*trimSet) }
            .filter { it.length >= 2 }
        val pureAscii = parts.filter { ASCII_TOKEN_RE.matches(it) }
        if (pureAscii.isNotEmpty()) return pureAscii.maxByOrNull { it.length } ?: ""
        if (parts.isNotEmpty()) return parts.maxByOrNull { it.length } ?: ""
        return clean
    }

    fun normalizeCookieInput(rawText: String?): String {
        val s = (rawText ?: "").trim()
        if (s.isEmpty()) return ""
        if (s.lowercase(Locale.ROOT).startsWith("curl ")) {
            val unescaped = s
                .replace("^%^", "%")
                .replace("^\\^\"", "\"")
                .replace("^", "")
            val m1 = Regex("(?:-b|--cookie)\\s+[\"']([^\"']+(?:\\\\\"[^\"']*)*)[\"']").find(unescaped)
            if (m1 != null) return m1.groupValues[1].trim()
            val m2 = Regex("-H\\s+[\"']cookie:\\s*([^\"']+(?:\\\\\"[^\"']*)*)[\"']", RegexOption.IGNORE_CASE)
                .find(unescaped)
            if (m2 != null) return m2.groupValues[1].trim()
        }
        return s.replace(Regex("^cookie:\\s*", RegexOption.IGNORE_CASE), "").trim()
    }

    fun extractSessionId(rawInput: String?): String {
        val s = (rawInput ?: "").trim()
        if (s.isEmpty()) return ""
        for (key in listOf("sessionid", "sessionid_ss", "sid_tt")) {
            val m = Regex("(?:^|;\\s*)$key=([^;\\s]+)").find(s)
            if (m != null) return m.groupValues[1].trim('"')
        }
        if (!s.contains("=") && !s.contains(";") && !s.contains(" ")) return s
        return ""
    }

    fun extractUidFromCookie(cookieStr: String?): String {
        val s = (cookieStr ?: "").trim()
        for (key in listOf("uid_tt", "uid_tt_ss", "sessionid", "sid_tt", "odin_tt")) {
            val m = Regex("(?:^|;\\s*)$key=([^;\\s]+)").find(s)
            if (m != null) return m.groupValues[1].trim('"').take(12)
        }
        if (s.isNotEmpty() && !s.contains("=") && !s.contains(";")) return s.take(12)
        return ""
    }

    fun buildTikTokCookieHeader(rawInput: String?): String {
        val s = (rawInput ?: "").trim()
        if (s.isEmpty()) return ""
        if (s.contains("=")) return s
        return "sessionid=$s; sessionid_ss=$s; sid_tt=$s"
    }

    fun parseProxy(proxyVal: String?): ParsedProxy? {
        var p = (proxyVal ?: "").trim()
        if (p.isEmpty()) return null
        if (!p.contains("://")) {
            val parts = p.split(":")
            p = when {
                p.contains("@") -> "http://$p"
                parts.size == 4 -> "http://${parts[2]}:${parts[3]}@${parts[0]}:${parts[1]}"
                else -> "http://$p"
            }
        }
        return runCatching {
            val uri = URI(p)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 8080
            val proxyType = if (uri.scheme?.lowercase(Locale.ROOT)?.startsWith("socks") == true) {
                Proxy.Type.SOCKS
            } else {
                Proxy.Type.HTTP
            }
            val userInfo = uri.userInfo
            var user: String? = null
            var pwd: String? = null
            if (!userInfo.isNullOrEmpty()) {
                val idx = userInfo.indexOf(':')
                if (idx >= 0) {
                    user = userInfo.substring(0, idx)
                    pwd = userInfo.substring(idx + 1)
                } else {
                    user = userInfo
                }
            }
            ParsedProxy(
                okHttpProxy = Proxy(proxyType, InetSocketAddress(host, port)),
                username = user,
                password = pwd,
                normalizedUrl = p
            )
        }.getOrNull()
    }

    fun cleanExtractedUrl(urlStr: String?): String {
        var u = ZERO_WIDTH_RE.replace(urlStr ?: "", "").trim()
        u = u.trimEnd(*TRIM_TRAILING_CHARS)
        if (u.isEmpty()) return ""
        if (!u.lowercase(Locale.ROOT).startsWith("http://") &&
            !u.lowercase(Locale.ROOT).startsWith("https://")
        ) {
            u = "https://$u"
        }
        return u
    }

    /** Lowercase host, preserve path case so Base62 short codes remain distinct. */
    fun canonicalDedupeKey(urlStr: String?): String {
        val u = (urlStr ?: "").trim()
        if (u.isEmpty()) return ""
        val parsed = runCatching {
            URI(if (u.contains("://")) u else "https://$u")
        }.getOrNull()
        val host = parsed?.host?.lowercase(Locale.ROOT).orEmpty()
        if (host.isNotEmpty()) {
            val port = if (parsed != null && parsed.port > 0) ":${parsed.port}" else ""
            val path = (parsed?.rawPath ?: "").trimEnd('/')
            val query = if (!parsed?.rawQuery.isNullOrEmpty()) "?${parsed?.rawQuery}" else ""
            return "$host$port$path$query"
        }
        return u.replace(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/')
    }

    fun extractLinksFromText(rawText: String?): List<String> {
        val raw = (rawText ?: "").trim()
        if (raw.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        val out = mutableListOf<String>()
        for (line in raw.lineSequence()) {
            val cleanLine = ZERO_WIDTH_RE.replace(line, "").trim()
            if (cleanLine.isEmpty()) continue
            val matches = EXTRACT_TIKTOK_URLS_RE.findAll(cleanLine).toList()
            if (matches.isNotEmpty()) {
                for (m in matches) {
                    val u = cleanExtractedUrl(m.value)
                    if (u.isEmpty()) continue
                    val key = canonicalDedupeKey(u)
                    if (seen.add(key)) out.add(u)
                }
            } else {
                val key = canonicalDedupeKey(cleanLine)
                if (seen.add(key)) out.add(cleanLine)
            }
        }
        return out
    }

    fun sanitizeDisplayName(rawName: Any?): String {
        if (rawName == null || rawName === JSONObject.NULL ||
            rawName is JSONObject || rawName is JSONArray || rawName is Boolean
        ) {
            return ""
        }
        var name = ZERO_WIDTH_RE.replace(rawName.toString(), "")
        name = Normalizer.normalize(name, Normalizer.Form.NFC).trim()
        if (name.isEmpty()) return ""
        if (name.startsWith("@")) name = name.substring(1).trim()
        if (name.all { it.isDigit() }) return ""
        return name
    }

    // --- Target user clustering & matching ---

    private fun hasUserIdentity(r: CommentRecord): Boolean {
        return normIdentity(r.userName).isNotEmpty() ||
            normIdentity(r.userUniqueId).isNotEmpty() ||
            r.userUid.trim().isNotEmpty()
    }

    fun matchesTargetProfile(
        userName: String,
        userUniqueId: String,
        userUid: String,
        profile: TargetUserProfile?
    ): Boolean {
        if (profile == null) return true
        val nameNorm = normIdentity(userName)
        val handleNorm = normIdentity(userUniqueId)
        val uidStr = userUid.trim()
        if (nameNorm.isEmpty() && handleNorm.isEmpty() && uidStr.isEmpty()) return false

        if (profile.mode == "manual") {
            val kw = profile.kwNorm.ifEmpty { normIdentity(profile.display) }
            if (kw.isEmpty()) return true
            if (nameNorm.contains(kw) || handleNorm.contains(kw)) return true
            val kwNoAcc = stripAccents(kw)
            if (kwNoAcc.isNotEmpty() &&
                (stripAccents(nameNorm).contains(kwNoAcc) || stripAccents(handleNorm).contains(kwNoAcc))
            ) {
                return true
            }
            return false
        }

        if (uidStr.isNotEmpty() && uidStr in profile.uids) return true
        if (handleNorm.isNotEmpty() && (handleNorm in profile.uniqueIds || handleNorm in profile.names)) {
            return true
        }
        if (nameNorm.isNotEmpty() && (nameNorm in profile.names || nameNorm in profile.uniqueIds)) {
            return true
        }
        return false
    }

    fun matchesTargetProfile(record: CommentRecord, profile: TargetUserProfile?): Boolean =
        matchesTargetProfile(record.userName, record.userUniqueId, record.userUid, profile)

    private class UserCluster {
        val uids = mutableSetOf<String>()
        val uniqueIds = mutableSetOf<String>()
        val names = mutableSetOf<String>()
        val displayCounts = mutableMapOf<String, Int>()
        val handleCounts = mutableMapOf<String, Int>()
        var exactHits = 0
        var totalHits = 0
    }

    fun computeTargetUserProfile(
        records: List<CommentRecord>,
        manualTargetKw: String,
        onlyTargetUser: Boolean,
        isFinal: Boolean = false
    ): TargetUserProfile? {
        val manual = manualTargetKw.trim()
        if (manual.isNotEmpty()) {
            val kwNorm = normIdentity(manual)
            return TargetUserProfile(
                mode = "manual",
                display = manual,
                confident = true,
                kwNorm = kwNorm,
                apiKw = manual,
                apiToken = extractSafeSearchToken(manual),
                signature = "manual:$kwNorm"
            )
        }
        if (!onlyTargetUser) return null

        val clusters = mutableListOf<UserCluster>()
        val uidMap = mutableMapOf<String, UserCluster>()
        val keyMap = mutableMapOf<String, UserCluster>()

        for (r in records) {
            if (r.rawStatus == CommentStatus.DEAD || !hasUserIdentity(r)) continue
            val uidS = r.userUid.trim()
            val hRaw = cleanSingleLine(r.userUniqueId)
            val nRaw = cleanSingleLine(r.userName)
            val hNorm = normIdentity(hRaw)
            val nNorm = normIdentity(nRaw)

            val cl = (if (uidS.isNotEmpty()) uidMap[uidS] else null)
                ?: (if (hNorm.isNotEmpty()) keyMap[hNorm] else null)
                ?: (if (nNorm.isNotEmpty()) keyMap[nNorm] else null)
                ?: UserCluster().also { clusters.add(it) }

            if (uidS.isNotEmpty()) {
                cl.uids.add(uidS)
                uidMap[uidS] = cl
            }
            if (hNorm.isNotEmpty()) {
                cl.uniqueIds.add(hNorm)
                keyMap[hNorm] = cl
            }
            if (nNorm.isNotEmpty()) {
                cl.names.add(nNorm)
                keyMap[nNorm] = cl
            }
            val rawDisp = nRaw.ifEmpty { hRaw }
            if (rawDisp.isNotEmpty()) {
                cl.displayCounts[rawDisp] = (cl.displayCounts[rawDisp] ?: 0) + 1
            }
            if (hRaw.isNotEmpty()) {
                cl.handleCounts[hRaw] = (cl.handleCounts[hRaw] ?: 0) + 1
            }
            if (r.cidMatched) cl.exactHits++
            cl.totalHits++
        }

        if (clusters.isEmpty()) return null

        val best = clusters.maxWithOrNull(
            compareBy(
                { it.exactHits * 6 + it.totalHits },
                { it.exactHits },
                { it.totalHits }
            )
        ) ?: return null

        val displayName = best.displayCounts.maxByOrNull { it.value }?.key
            ?: best.names.firstOrNull()
            ?: best.uniqueIds.firstOrNull()
            ?: "User"
        val bestHandle = best.handleCounts.maxByOrNull { it.value }?.key ?: ""

        val confident = best.exactHits >= 1 || best.totalHits >= 2 || isFinal
        val signature = buildString {
            append("auto|")
            append(best.uids.sorted().joinToString(","))
            append("|")
            append(best.uniqueIds.sorted().joinToString(","))
            append("|")
            append(best.names.sorted().joinToString(","))
        }
        return TargetUserProfile(
            mode = "auto",
            display = displayName,
            confident = confident,
            uids = best.uids.toSet(),
            uniqueIds = best.uniqueIds.toSet(),
            names = best.names.toSet(),
            apiKw = displayName.ifEmpty { bestHandle },
            apiHandle = bestHandle,
            apiToken = extractSafeSearchToken(displayName, bestHandle),
            signature = signature
        )
    }

    // --- Time & Timestamp Parsing ---

    private val DATE_FORMATS = listOf(
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "dd/MM/yyyy HH:mm:ss",
        "dd/MM/yyyy HH:mm",
        "dd-MM-yyyy HH:mm:ss",
        "dd-MM-yyyy HH:mm",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm",
        "yyyy-MM-dd'T'HH:mm:ssX",
        "yyyy-MM-dd'T'HH:mm:ss.SSSX"
    )

    fun normalizeTimestamp(value: Any?): Double? {
        if (value == null || value === JSONObject.NULL || value is Boolean) return null
        var ts: Double? = when (value) {
            is Number -> value.toDouble()
            is String -> {
                val s = value.trim()
                if (s.isEmpty()) return null
                if (DIGITS_RE.matches(s)) {
                    s.toDoubleOrNull()
                } else {
                    var parsed: Double? = null
                    val isoCandidate = s.replace("Z", "+00:00")
                    for (fmt in listOf(
                        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
                        "yyyy-MM-dd'T'HH:mm:ssXXX"
                    )) {
                        runCatching {
                            val sdf = SimpleDateFormat(fmt, Locale.US)
                            parsed = (sdf.parse(isoCandidate)?.time ?: return@runCatching) / 1000.0
                        }
                        if (parsed != null) break
                    }
                    if (parsed == null) {
                        for (fmt in DATE_FORMATS) {
                            runCatching {
                                val sdf = SimpleDateFormat(fmt, Locale.US).apply {
                                    timeZone = VN_TZ
                                }
                                parsed = (sdf.parse(s)?.time ?: return@runCatching) / 1000.0
                            }
                            if (parsed != null) break
                        }
                    }
                    parsed
                }
            }
            else -> null
        }
        if (ts == null || ts.isNaN() || ts.isInfinite()) return null
        if (ts > 1e11) ts /= 1000.0
        if (ts < 1_451_606_400.0 || ts > 4_102_444_800.0) return null
        return ts
    }

    fun timestampFromSnowflake(idStr: String?): Double? {
        val s = idStr?.trim() ?: return null
        if (s.isEmpty() || !s.all { it.isDigit() }) return null
        return runCatching {
            val raw = s.toLong()
            if (raw <= (1L shl 32)) return null
            val ts = raw ushr 32
            normalizeTimestamp(ts)
        }.getOrNull()
    }

    fun formatTs(ts: Double?): String {
        if (ts == null) return "?"
        return runCatching {
            val sdf = SimpleDateFormat("dd/MM HH:mm", Locale.US).apply { timeZone = VN_TZ }
            sdf.format(Date((ts * 1000.0).toLong()))
        }.getOrDefault("?")
    }

    fun formatCmtDateFields(cmtTs: Double?): CmtDateFields {
        if (cmtTs == null) return CmtDateFields()
        return runCatching {
            val date = Date((cmtTs * 1000.0).toLong())
            val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = VN_TZ }.format(date)
            val vn = SimpleDateFormat("dd/MM/yyyy", Locale.US).apply { timeZone = VN_TZ }.format(date)
            val cal = Calendar.getInstance(VN_TZ).apply { time = date }
            CmtDateFields(
                cmtTs = cmtTs,
                cmtDate = iso,
                cmtDateVn = vn,
                cmtDay = cal.get(Calendar.DAY_OF_MONTH)
            )
        }.getOrDefault(CmtDateFields())
    }

    fun getTodayVnIso(): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = VN_TZ }
        return sdf.format(Date())
    }

    fun formatMaxHours(maxHours: Double): String {
        return if (maxHours == maxHours.toLong().toDouble()) {
            maxHours.toLong().toString()
        } else {
            String.format(Locale.US, "%.2f", maxHours).trimEnd('0').trimEnd('.')
        }
    }

    fun formatDuration(diffSeconds: Double): String {
        val sec = max(0, diffSeconds.roundToInt())
        if (sec < 60) return "$sec giây"
        if (sec < 3600) return "${sec / 60} phút"
        if (sec < 86400) {
            val h = sec / 3600
            val m = (sec % 3600) / 60
            return String.format(Locale.US, "%dh %02dp", h, m)
        }
        val days = sec / 86400
        val remH = (sec % 86400) / 3600
        val totalH = diffSeconds / 3600.0
        return String.format(Locale.US, "%d ngày %02dh (%.1fh)", days, remH, totalH)
    }

    fun evaluateTimeRule(videoTs: Double?, cmtTs: Double?, maxHours: Double): TimeRuleResult {
        if (videoTs == null || cmtTs == null) {
            return if (cmtTs != null) {
                val f = formatTs(cmtTs)
                TimeRuleResult(CommentStatus.VALID, "Sống (Cmt: $f)", "Cmt: $f", null)
            } else {
                TimeRuleResult(CommentStatus.VALID, "Sống", "Cmt tồn tại", null)
            }
        }
        val diffSec = max(0.0, cmtTs - videoTs)
        val diffHours = diffSec / 3600.0
        val maxSec = maxHours * 3600.0
        val durStr = formatDuration(diffSec)
        val vidStr = formatTs(videoTs)
        val cmtStr = formatTs(cmtTs)
        val timeSummary = "Sau $durStr | Video: $vidStr → Cmt: $cmtStr"
        val hLabel = formatMaxHours(maxHours)
        return if (diffSec <= maxSec) {
            TimeRuleResult(CommentStatus.VALID, "Hợp lệ (≤${hLabel}h)", timeSummary, diffHours)
        } else {
            TimeRuleResult(CommentStatus.INVALID, "Quá ${hLabel}h ($durStr)", timeSummary, diffHours)
        }
    }

    // --- URL & Query Parsing ---

    fun deepUnquote(text: String?, maxRounds: Int = 3): String {
        var cur = text ?: ""
        repeat(maxRounds) {
            val nxt = runCatching {
                URLDecoder.decode(cur.replace("+", "%2B"), StandardCharsets.UTF_8.name())
            }.getOrDefault(cur)
            if (nxt == cur) return cur
            cur = nxt
        }
        return cur
    }

    fun parseQueryParams(query: String?): Map<String, List<String>> {
        if (query.isNullOrEmpty()) return emptyMap()
        val map = mutableMapOf<String, MutableList<String>>()
        for (pair in query.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            val key = if (idx >= 0) pair.substring(0, idx) else pair
            val rawVal = if (idx >= 0) pair.substring(idx + 1) else ""
            val decodedKey = runCatching { URLDecoder.decode(key, "UTF-8") }.getOrDefault(key)
            val decodedVal = runCatching { URLDecoder.decode(rawVal, "UTF-8") }.getOrDefault(rawVal)
            map.getOrPut(decodedKey) { mutableListOf() }.add(decodedVal)
        }
        return map
    }

    private fun extractPathAndQuery(rawUrl: String): Triple<String, String, String> {
        val parsed = runCatching { URI(rawUrl) }.getOrNull()
        if (parsed != null && parsed.rawPath != null) {
            return Triple(parsed.rawPath ?: "", parsed.rawQuery ?: "", parsed.rawFragment ?: "")
        }
        // Fallback manual split for malformed TikTok URLs
        var rest = rawUrl
        val hashIdx = rest.indexOf('#')
        val frag = if (hashIdx >= 0) {
            val f = rest.substring(hashIdx + 1)
            rest = rest.substring(0, hashIdx)
            f
        } else ""
        val qIdx = rest.indexOf('?')
        val query = if (qIdx >= 0) {
            val q = rest.substring(qIdx + 1)
            rest = rest.substring(0, qIdx)
            q
        } else ""
        val schemeIdx = rest.indexOf("://")
        if (schemeIdx >= 0) rest = rest.substring(schemeIdx + 3)
        val slashIdx = rest.indexOf('/')
        val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""
        return Triple(path, query, frag)
    }

    fun extractNestedRedirectUrls(rawUrl: String?): List<String> {
        if (rawUrl.isNullOrEmpty()) return emptyList()
        val (_, query, _) = extractPathAndQuery(rawUrl)
        val qs = parseQueryParams(query)
        val out = mutableListOf<String>()
        for (nestedK in listOf("redirect_url", "u", "url", "target", "next")) {
            for (v in qs[nestedK].orEmpty()) {
                val decoded = deepUnquote(v).trim()
                val low = decoded.lowercase(Locale.ROOT)
                if (low.startsWith("http://") || low.startsWith("https://") || low.contains("tiktok.com")) {
                    out.add(decoded)
                }
            }
        }
        return out
    }

    fun extractShortCode(rawUrl: String?): String {
        return SHORT_CODE_RE.find(rawUrl ?: "")?.groupValues?.getOrNull(1) ?: ""
    }

    fun extractCommentIdFromUrl(rawUrl: String?): String? {
        if (rawUrl.isNullOrEmpty()) return null
        val candidates = mutableListOf(rawUrl)
        val deepDec = deepUnquote(rawUrl)
        if (deepDec != rawUrl) candidates.add(deepDec)
        candidates.addAll(extractNestedRedirectUrls(rawUrl))

        val queryKeys = listOf(
            "reply_comment_id", "share_reply_id", "reply_id",
            "comment_id", "share_comment_id", "top_comment_id", "cid", "commentId"
        )
        val fragKeys = listOf(
            "reply_comment_id", "share_reply_id", "comment_id", "share_comment_id", "cid"
        )
        for (urlText in candidates) {
            val (_, query, frag) = extractPathAndQuery(urlText)
            val qs = parseQueryParams(query)
            for (k in queryKeys) {
                val v = qs[k]?.firstOrNull()?.trim() ?: continue
                if (v.isNotEmpty() && v != "0" && v.all { it.isDigit() }) return v
            }
            if (frag.isNotEmpty()) {
                val fqs = parseQueryParams(frag)
                for (k in fragKeys) {
                    val v = fqs[k]?.firstOrNull()?.trim() ?: continue
                    if (v.isNotEmpty() && v != "0" && v.all { it.isDigit() }) return v
                }
            }
        }
        return null
    }

    fun isReplyUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrEmpty()) return false
        val candidates = mutableListOf(rawUrl)
        val deepDec = deepUnquote(rawUrl)
        if (deepDec != rawUrl) candidates.add(deepDec)
        candidates.addAll(extractNestedRedirectUrls(rawUrl))

        val qKeys = listOf("reply_comment_id", "share_reply_id", "reply_id", "replyCommentId", "replyId")
        val fKeys = listOf("reply_comment_id", "share_reply_id", "reply_id")
        for (urlText in candidates) {
            val (_, query, frag) = extractPathAndQuery(urlText)
            val qs = parseQueryParams(query)
            for (k in qKeys) {
                val v = qs[k]?.firstOrNull()?.trim() ?: continue
                if (v.isNotEmpty() && v != "0" && v.all { it.isDigit() }) return true
            }
            if (frag.isNotEmpty()) {
                val fqs = parseQueryParams(frag)
                for (k in fKeys) {
                    val v = fqs[k]?.firstOrNull()?.trim() ?: continue
                    if (v.isNotEmpty() && v != "0" && v.all { it.isDigit() }) return true
                }
            }
        }
        return false
    }

    fun parseTikTokUrlParts(rawUrl: String?): UrlParts {
        if (rawUrl.isNullOrEmpty()) return UrlParts(null, null, "", "video")
        val candidates = mutableListOf(rawUrl)
        val deepDec = deepUnquote(rawUrl)
        if (deepDec != rawUrl) candidates.add(deepDec)
        candidates.addAll(extractNestedRedirectUrls(rawUrl))

        var videoId: String? = null
        var mediaType = "video"
        var author = ""
        val authorRe = Regex("/@([^/?#&]+)")

        for (cand in candidates) {
            val (path, query, _) = extractPathAndQuery(cand)
            val qs = parseQueryParams(query)

            if (videoId == null) {
                val mVid = VIDEO_PATH_RE.find(path)
                if (mVid != null) {
                    videoId = mVid.groupValues[1]
                    if (path.lowercase(Locale.ROOT).contains("/photo/")) mediaType = "photo"
                } else {
                    val mEmbed = EMBED_VIDEO_PATH_RE.find(path)
                    if (mEmbed != null) videoId = mEmbed.groupValues[1]
                }
            }
            if (videoId == null) {
                for (k in listOf("share_item_id", "item_id", "aweme_id", "video_id")) {
                    val v = qs[k]?.firstOrNull()?.trim() ?: continue
                    if (v.isNotEmpty() && v.all { it.isDigit() }) {
                        videoId = v
                        break
                    }
                }
            }
            if (author.isEmpty()) {
                authorRe.find(cand)?.let { author = it.groupValues[1] }
            }
        }
        val cid = extractCommentIdFromUrl(rawUrl)
        return UrlParts(videoId, cid, author, mediaType)
    }

    fun normalizeUrlKey(urlStr: String?): String {
        var s = (urlStr ?: "").trim()
        if (s.isEmpty()) return ""
        s = s.replace(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^(?:www\\.|m\\.)", RegexOption.IGNORE_CASE), "")
        return s.trimEnd('/')
    }

    // --- JSON helpers ---

    fun deepFindFirst(
        obj: Any?,
        candidateKeys: List<String>,
        skipParentKeys: Set<String> = emptySet()
    ): Any? {
        when (obj) {
            is JSONObject -> {
                for (k in candidateKeys) {
                    if (obj.has(k) && !isJsonEmpty(obj.opt(k))) {
                        return obj.opt(k)
                    }
                }
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k in skipParentKeys) continue
                    val v = obj.opt(k)
                    if (v is JSONObject || v is JSONArray) {
                        val found = deepFindFirst(v, candidateKeys, skipParentKeys)
                        if (found != null) return found
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until obj.length()) {
                    val item = obj.opt(i)
                    if (item is JSONObject || item is JSONArray) {
                        val found = deepFindFirst(item, candidateKeys, skipParentKeys)
                        if (found != null) return found
                    }
                }
            }
        }
        return null
    }

    private fun isJsonEmpty(v: Any?): Boolean {
        if (v == null || v === JSONObject.NULL) return true
        if (v is String) return v.isEmpty()
        if (v is JSONArray) return v.length() == 0
        if (v is JSONObject) return v.length() == 0
        return false
    }

    fun detectIsReply(
        obj: JSONObject?,
        sourceTag: String = "",
        urlIsReply: Boolean = false
    ): Boolean {
        if (urlIsReply) return true
        if (sourceTag.uppercase(Locale.ROOT).contains("REP")) return true
        if (obj == null) return false
        if (obj.optBoolean("_nested_reply", false)) return true

        val ownCid = listOf("cid", "comment_id", "id")
            .firstNotNullOfOrNull { obj.optString(it, "").takeIf { s -> s.isNotEmpty() && s != "null" } }
            ?: ""

        for (boolK in listOf("is_reply", "isReply", "is_sub_comment", "isSubComment", "is_child")) {
            if (!obj.has(boolK)) continue
            val v = obj.opt(boolK)
            if (v is Boolean && v) return true
            if (v is Number && v.toInt() == 1) return true
            if (v is String && v.trim().lowercase(Locale.ROOT) in setOf("true", "1", "yes")) return true
        }

        val parentKeys = listOf(
            "reply_id", "replyId", "parent_id", "parentId",
            "parent_comment_id", "parentCommentId", "root_comment_id", "rootCommentId",
            "reply_to_reply_id", "replyToReplyId", "reply_comment_id", "replyCommentId",
            "to_comment_id"
        )
        for (pk in parentKeys) {
            if (!obj.has(pk)) continue
            val v = obj.opt(pk)
            if (v == null || v === JSONObject.NULL || v is JSONObject || v is JSONArray || v is Boolean) {
                continue
            }
            val sVal = v.toString().trim()
            if (sVal.isNotEmpty() && sVal !in setOf("0", "null", "None", "none", "false", "False")) {
                if (pk in setOf("reply_comment_id", "replyCommentId") || sVal != ownCid) {
                    return true
                }
            }
        }

        val targetKeys = listOf(
            "reply_to_username", "reply_to_nickname", "reply_to_user_id",
            "reply_to_userid", "reply_to_user", "replyToUser", "reply_to", "at_user"
        )
        for (tk in targetKeys) {
            if (!obj.has(tk)) continue
            val v = obj.opt(tk)
            if (v is JSONObject && v.length() > 0) return true
            if (v is String && v.trim().isNotEmpty() && v.trim() !in setOf("0", "null", "None")) return true
            if (v is Number && v.toDouble() > 0) return true
        }

        for (lvlK in listOf("level", "comment_level", "depth")) {
            if (!obj.has(lvlK)) continue
            val v = obj.opt(lvlK)
            if (v is Number) {
                val n = v.toInt()
                if ((lvlK == "depth" && n >= 1) || (lvlK != "depth" && n >= 2)) return true
            }
        }

        val cType = (obj.optString("comment_type", "").ifEmpty { obj.optString("type", "") })
            .trim().lowercase(Locale.ROOT)
        if (cType in setOf("reply", "sub_comment", "subcomment", "child", "reply_comment")) return true

        return false
    }

    fun extractCommenterIdentity(commentObj: JSONObject?): CommenterIdentity {
        if (commentObj == null) return CommenterIdentity("", "", "")
        val userDict = commentObj.optJSONObject("user")
        val target = userDict ?: commentObj

        var rawNick = deepFindFirst(
            target,
            listOf("nickname", "nick_name", "display_name", "commenter_name", "user_nickname", "author_nickname", "author_name"),
            SKIP_VIDEO_AUTHOR_KEYS
        )
        if (rawNick == null && userDict != null) {
            rawNick = deepFindFirst(
                commentObj,
                listOf("nickname", "nick_name", "display_name", "commenter_name", "user_nickname"),
                SKIP_VIDEO_AUTHOR_KEYS
            )
        }

        var rawHandle = deepFindFirst(
            target,
            listOf("unique_id", "uniqueId", "username", "user_handle", "screen_name"),
            SKIP_VIDEO_AUTHOR_KEYS
        )
        if (rawHandle == null && userDict != null) {
            rawHandle = deepFindFirst(
                commentObj,
                listOf("unique_id", "uniqueId", "username", "user_handle"),
                SKIP_VIDEO_AUTHOR_KEYS
            )
        }

        val rawUid = deepFindFirst(
            target,
            if (userDict != null) listOf("uid", "user_id", "sec_uid", "id")
            else listOf("uid", "user_id", "sec_uid"),
            SKIP_VIDEO_AUTHOR_KEYS
        )

        var cleanNick = sanitizeDisplayName(rawNick)
        val cleanHandle = sanitizeDisplayName(rawHandle)
        if (cleanNick.isEmpty()) {
            val rawFallback = deepFindFirst(
                target,
                listOf("user_name", "screen_name", "author"),
                SKIP_VIDEO_AUTHOR_KEYS
            )
            cleanNick = sanitizeDisplayName(rawFallback).ifEmpty { cleanHandle }
        }
        val cleanUid = if (rawUid != null && rawUid !== JSONObject.NULL &&
            rawUid !is JSONObject && rawUid !is JSONArray && rawUid !is Boolean
        ) rawUid.toString().trim() else ""

        return CommenterIdentity(cleanNick, cleanHandle, cleanUid)
    }

    // --- Date & Format Helpers for UI & Export ---

    fun getCommentDateParts(r: CommentRecord): DateParts? {
        if (r.cmtDate.isNotEmpty() && ISO_DATE_RE.matches(r.cmtDate)) {
            val parts = r.cmtDate.split("-")
            return DateParts(
                iso = r.cmtDate,
                day = parts[2].toIntOrNull() ?: return null,
                month = parts[1].toIntOrNull() ?: return null,
                year = parts[0].toIntOrNull()
            )
        }
        val m = FALLBACK_CMT_DATE_RE.find(r.timeSummary)
        if (m != null) {
            return DateParts(
                iso = "",
                day = m.groupValues[1].toIntOrNull() ?: return null,
                month = m.groupValues[2].toIntOrNull() ?: return null,
                year = null
            )
        }
        return null
    }

    fun matchesDateFilter(r: CommentRecord, filterDate: String, filterDay: String): Boolean {
        val fDate = filterDate.trim()
        val fDay = filterDay.trim()
        if (fDate.isEmpty() && fDay.isEmpty()) return true
        if (r.status == CommentStatus.DEAD) return false
        val parts = getCommentDateParts(r) ?: return false
        if (fDate.isNotEmpty()) {
            if (parts.iso.isNotEmpty()) return parts.iso == fDate
            val segs = fDate.split("-")
            if (segs.size == 3) {
                return parts.day == segs[2].toIntOrNull() && parts.month == segs[1].toIntOrNull()
            }
            return true
        }
        if (fDay.isNotEmpty()) {
            val targetDay = fDay.toIntOrNull() ?: return true
            if (targetDay < 1 || targetDay > 31) return true
            return parts.day == targetDay
        }
        return true
    }

    fun formatPair(r: CommentRecord): String {
        val name = cleanSingleLine(r.userName)
        val content = cleanSingleLine(r.content)
        val tag = if (name.isNotEmpty()) {
            if (name.startsWith("@")) name else "@$name"
        } else ""
        return when {
            tag.isNotEmpty() && content.isNotEmpty() -> "$tag: $content"
            tag.isNotEmpty() -> tag
            else -> content
        }
    }

    fun extractObjCommentId(obj: JSONObject?): String {
        if (obj == null) return ""
        for (k in listOf("comment_id", "cid", "reply_comment_id", "share_comment_id")) {
            val v = obj.opt(k)
            if (v != null && v !== JSONObject.NULL) {
                val s = v.toString().trim()
                if (s.isNotEmpty() && s.all { it.isDigit() }) return s
            }
        }
        if (obj.has("text") || obj.has("comment") || obj.has("user")) {
            val rawId = obj.opt("id")
            if (rawId != null && rawId !== JSONObject.NULL) {
                val s = rawId.toString().trim()
                if (s.isNotEmpty() && s.all { it.isDigit() }) return s
            }
        }
        return ""
    }
}
