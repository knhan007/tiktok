package com.example.engine

import com.example.model.CheckParams
import com.example.model.CheckerEvent
import com.example.model.CommentRecord
import com.example.model.CommentStatus
import com.example.model.IndexedLink
import com.example.model.LinkMeta
import com.example.model.TargetUserProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/**
 * Full 4-tier Android port of checker_engine.py:
 * - Tier 1: Resolve short URLs (4 strategies) + nested redirect_url + SSR JSON extraction
 * - Tier 2: Direct TikTok Comment API (insert_ids + nested replies + reply endpoint + user fallback)
 * - Tier 3: checkcmt.cc streaming SSE (Phase A - DATE)
 * - Tier 4: Auto-retry missed links (Phase B - TOP, Phase C - original URL local filter)
 */
class TikTokCommentCheckerEngine(
    private val params: CheckParams,
    private val onEvent: (CheckerEvent) -> Unit
) {
    companion object {
        private const val CHECKCMT_ENDPOINT = "https://checkcmt.cc/"
        private const val TIKTOK_COMMENT_LIST_API = "https://www.tiktok.com/api/comment/list/"
        private const val TIKTOK_COMMENT_REPLY_API = "https://www.tiktok.com/api/comment/list/reply/"

        private const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MOBILE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_6 like Mac OS X) AppleWebKit/605.1.15 " +
                "(KHTML, like Gecko) Version/17.6 Mobile/15E148 Safari/604.1"
        private const val PREVIEW_BOT_UA = "WhatsApp/2.24.18.78 A"

        private val EMBEDDED_TIKTOK_URL_RE = Regex(
            "https?:\\\\?/\\\\?/(?:www\\.|m\\.)?tiktok\\.com\\\\?/(?:@[^\"'\\s<>]+\\\\?/)?(?:video|photo|v)\\\\?/\\d+[^\"'\\s<>]*",
            RegexOption.IGNORE_CASE
        )
        private val CANONICAL_HREF_RE = Regex(
            "<link[^>]+rel=[\"']canonical[\"'][^>]+href=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        )
        private val OG_URL_RE = Regex(
            "<meta[^>]+property=[\"']og:url[\"'][^>]+content=[\"']([^\"']+)[\"']",
            RegexOption.IGNORE_CASE
        )
        private val META_REFRESH_RE = Regex(
            "<meta[^>]+http-equiv=[\"']refresh[\"'][^>]+content=[\"'][^\"']*url=([^\"';>\\s]+)",
            RegexOption.IGNORE_CASE
        )
        private val JS_ID_VID_RE = Regex("\"(?:aweme_id|itemId|item_id|videoId)\"\\s*:\\s*\"?(\\d{15,22})\"?")
        private val JS_ID_CID_RE = Regex("\"(?:comment_id|share_comment_id|reply_comment_id|cid)\"\\s*:\\s*\"?(\\d{15,22})\"?")
        private val UNIVERSAL_JSON_RE = Regex(
            "<script[^>]+id=[\"'](?:__UNIVERSAL_DATA_FOR_REHYDRATION__|SIGI_STATE)[\"'][^>]*>(.*?)</script>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
    }

    private val stopped = AtomicBoolean(false)
    private val activeCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap())

    private val onlyTargetUser = params.onlyTargetUser
    private val manualTargetKw = params.kwNick.trim()
    private val kwCmt = params.kwCmt.trim()

    private val metaCache = ConcurrentHashMap<String, LinkMeta>()
    private val targetUserLock = Any()
    @Volatile
    private var targetUserProfile: TargetUserProfile? = null

    private val directApiBlocks = AtomicInteger(0)
    private val directApiDisabled = AtomicBoolean(false)
    private val tiktokWarmed = AtomicBoolean(false)

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val sessionCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            val list = cookieStore.getOrPut(host) { Collections.synchronizedList(mutableListOf()) }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name && it.path == c.path }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val out = mutableListOf<Cookie>()
            for ((host, list) in cookieStore) {
                if (url.host == host || url.host.endsWith(".$host")) {
                    synchronized(list) {
                        out.addAll(list.filter { it.expiresAt >= now })
                    }
                }
            }
            return out
        }
    }

    private val parsedProxy = TikTokTextUtils.parseProxy(params.proxy)

    private fun buildClient(
        followRedirects: Boolean,
        readTimeoutSec: Long,
        useProxy: Boolean
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .cookieJar(sessionCookieJar)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)

        if (useProxy && parsedProxy != null) {
            builder.proxy(parsedProxy.okHttpProxy)
            val u = parsedProxy.username
            val p = parsedProxy.password
            if (!u.isNullOrEmpty() && p != null) {
                builder.proxyAuthenticator { _, response ->
                    val cred = Credentials.basic(u, p)
                    response.request.newBuilder()
                        .header("Proxy-Authorization", cred)
                        .build()
                }
            }
        }
        return builder.build()
    }

    private val directRedirectClient by lazy {
        buildClient(followRedirects = true, readTimeoutSec = 10, useProxy = true)
    }
    private val directNoRedirectClient by lazy {
        buildClient(followRedirects = false, readTimeoutSec = 9, useProxy = true)
    }
    private val streamClient by lazy {
        buildClient(followRedirects = true, readTimeoutSec = 140, useProxy = false)
    }

    fun stop() {
        stopped.set(true)
        val snapshot = activeCalls.toList()
        for (call in snapshot) {
            runCatching { call.cancel() }
        }
    }

    private fun executeCall(client: OkHttpClient, request: Request): okhttp3.Response? {
        if (stopped.get()) return null
        val call = client.newCall(request)
        activeCalls.add(call)
        return try {
            if (stopped.get()) {
                call.cancel()
                null
            } else {
                call.execute()
            }
        } catch (_: Exception) {
            null
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun emitRaw(line: String) {
        onEvent(CheckerEvent.Raw(line.take(600)))
    }

    // --- Tier 1: SSR extraction & Short URL resolution ---

    private data class SsrCommentInfo(
        val nick: String = "",
        val uniqueId: String = "",
        val uid: String = "",
        val text: String = "",
        val cmtTs: Double? = null,
        val isReply: Boolean = false
    )

    private fun extractSsrCommentInfo(
        htmlText: String,
        commentId: String,
        urlIsReply: Boolean
    ): SsrCommentInfo {
        if (htmlText.isEmpty() || commentId.isEmpty()) return SsrCommentInfo(isReply = urlIsReply)

        for (m in UNIVERSAL_JSON_RE.findAll(htmlText)) {
            val raw = m.groupValues[1].trim()
            if (raw.isEmpty()) continue
            val blob = runCatching { JSONObject(raw) }.getOrNull() ?: continue

            var foundNick = ""
            var foundUniqueId = ""
            var foundUid = ""
            var foundText = ""
            var foundTs: Double? = null
            var foundIsReply = urlIsReply

            fun walk(node: Any?) {
                if (foundNick.isNotEmpty() || foundUniqueId.isNotEmpty()) return
                when (node) {
                    is JSONObject -> {
                        val cidVal = node.optString("cid", "").ifEmpty { node.optString("id", "") }
                        if (cidVal == commentId && (node.has("text") || node.has("user"))) {
                            val userObj = node.optJSONObject("user")
                            val nick = TikTokTextUtils.sanitizeDisplayName(
                                userObj?.opt("nickname") ?: node.opt("nickname")
                            )
                            val handle = TikTokTextUtils.sanitizeDisplayName(
                                userObj?.opt("unique_id")
                                    ?: userObj?.opt("uniqueId")
                                    ?: node.opt("unique_id")
                            )
                            val uid = (userObj?.opt("uid")
                                ?: userObj?.opt("id")
                                ?: userObj?.opt("sec_uid")
                                ?: "").toString().trim().let { if (it == "null") "" else it }
                            foundNick = nick.ifEmpty { handle }
                            foundUniqueId = handle
                            foundUid = uid
                            foundText = node.optString("text", "").trim()
                            foundTs = TikTokTextUtils.normalizeTimestamp(
                                node.opt("create_time") ?: node.opt("createTime")
                            )
                            foundIsReply = TikTokTextUtils.detectIsReply(node, urlIsReply = urlIsReply)
                            return
                        }
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            walk(node.opt(keys.next()))
                        }
                    }
                    is JSONArray -> {
                        for (i in 0 until node.length()) {
                            walk(node.opt(i))
                        }
                    }
                }
            }

            walk(blob)
            if (foundNick.isNotEmpty() || foundUniqueId.isNotEmpty() || foundText.isNotEmpty()) {
                return SsrCommentInfo(foundNick, foundUniqueId, foundUid, foundText, foundTs, foundIsReply)
            }
        }
        return SsrCommentInfo(isReply = urlIsReply)
    }

    private suspend fun resolveSingleLinkMetadata(origUrl: String): LinkMeta {
        metaCache[origUrl]?.let { if (it.videoId.isNotEmpty()) return it }

        var current = origUrl.trim()
        if (!current.lowercase(Locale.ROOT).startsWith("http://") &&
            !current.lowercase(Locale.ROOT).startsWith("https://")
        ) {
            current = "https://$current"
        }

        val shortCode = TikTokTextUtils.extractShortCode(current)
        var (preservedVid, preservedCid, preservedOwner, preservedMedia) =
            TikTokTextUtils.parseTikTokUrlParts(current)
        var urlIsReply = TikTokTextUtils.isReplyUrl(current)
        var resolvedUrl = current
        var ssrInfo = SsrCommentInfo(isReply = urlIsReply)

        fun harvestUrl(candidate: String?) {
            if (candidate.isNullOrBlank()) return
            if (TikTokTextUtils.isReplyUrl(candidate)) urlIsReply = true
            val parts = TikTokTextUtils.parseTikTokUrlParts(candidate)
            if (!parts.videoId.isNullOrEmpty()) {
                preservedVid = parts.videoId
                preservedMedia = parts.mediaType.ifEmpty { preservedMedia }
                resolvedUrl = candidate
            }
            if (!parts.commentId.isNullOrEmpty()) preservedCid = parts.commentId
            if (parts.author.isNotEmpty()) preservedOwner = parts.author
        }

        fun harvestHtml(htmlTxt: String) {
            if (htmlTxt.isEmpty()) return
            if (preservedVid.isNullOrEmpty()) {
                val regexes = listOf(
                    CANONICAL_HREF_RE to 1,
                    OG_URL_RE to 1,
                    META_REFRESH_RE to 1,
                    EMBEDDED_TIKTOK_URL_RE to 0
                )
                for ((rx, groupIdx) in regexes) {
                    val m = rx.find(htmlTxt)
                    if (m != null) {
                        val cand = m.groupValues[groupIdx].replace("\\/", "/")
                        harvestUrl(cand)
                        if (!preservedVid.isNullOrEmpty()) break
                    }
                }
            }
            if (preservedVid.isNullOrEmpty()) {
                JS_ID_VID_RE.find(htmlTxt)?.let { preservedVid = it.groupValues[1] }
            }
            if (preservedCid.isNullOrEmpty()) {
                JS_ID_CID_RE.find(htmlTxt)?.let { preservedCid = it.groupValues[1] }
            }
            val cidSnap = preservedCid
            if (!cidSnap.isNullOrEmpty() && ssrInfo.nick.isEmpty() && ssrInfo.uniqueId.isEmpty()) {
                ssrInfo = extractSsrCommentInfo(htmlTxt, cidSnap, urlIsReply)
            }
        }

        if (TikTokTextUtils.SHORT_TIKTOK_RE.containsMatchIn(current) || preservedVid.isNullOrEmpty()) {
            data class Strategy(val method: String, val ua: String, val autoRedir: Boolean)
            val strategies = listOf(
                Strategy("HEAD", MOBILE_UA, false),
                Strategy("GET", MOBILE_UA, false),
                Strategy("GET", PREVIEW_BOT_UA, false),
                Strategy("GET", DESKTOP_UA, true)
            )

            for (strat in strategies) {
                if (stopped.get() || (!preservedVid.isNullOrEmpty() && !preservedCid.isNullOrEmpty())) {
                    break
                }
                if (strat.autoRedir) {
                    val req = Request.Builder()
                        .url(current)
                        .header("User-Agent", strat.ua)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8,en;q=0.7")
                        .get()
                        .build()
                    executeCall(directRedirectClient, req)?.use { resp ->
                        var prior = resp.priorResponse
                        while (prior != null) {
                            harvestUrl(prior.header("Location"))
                            harvestUrl(prior.request.url.toString())
                            prior = prior.priorResponse
                        }
                        harvestUrl(resp.request.url.toString())
                        if (resp.code == 200) {
                            val body = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
                            harvestHtml(body)
                        }
                    }
                } else {
                    var hopUrl = current
                    for (hop in 0 until 10) {
                        if (stopped.get()) break
                        val reqBuilder = runCatching { Request.Builder().url(hopUrl) }.getOrNull() ?: break
                        reqBuilder
                            .header("User-Agent", strat.ua)
                            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                            .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8,en;q=0.7")
                        if (strat.method == "HEAD") reqBuilder.head() else reqBuilder.get()

                        var continueLoop = false
                        executeCall(directNoRedirectClient, reqBuilder.build())?.use { resp ->
                            val code = resp.code
                            if (code in listOf(301, 302, 303, 307, 308)) {
                                var loc = resp.header("Location") ?: ""
                                if (loc.isEmpty()) return@use
                                if (loc.startsWith("/")) loc = "https://www.tiktok.com$loc"
                                harvestUrl(loc)
                                if (loc.lowercase(Locale.ROOT).contains("/login")) {
                                    val nested = TikTokTextUtils.extractNestedRedirectUrls(loc)
                                    if (nested.isNotEmpty()) {
                                        harvestUrl(nested[0])
                                        hopUrl = nested[0]
                                        if (preservedVid.isNullOrEmpty()) {
                                            continueLoop = true
                                        }
                                        return@use
                                    }
                                }
                                hopUrl = loc
                                val lowLoc = loc.lowercase(Locale.ROOT)
                                if (!preservedVid.isNullOrEmpty() &&
                                    (!preservedCid.isNullOrEmpty() || lowLoc.contains("/video/") || lowLoc.contains("/photo/"))
                                ) {
                                    return@use
                                }
                                continueLoop = true
                            } else if (code == 200 && strat.method == "GET") {
                                harvestUrl(resp.request.url.toString())
                                val body = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
                                harvestHtml(body)
                            }
                        }
                        if (!continueLoop) break
                    }
                }
                if (!preservedVid.isNullOrEmpty()) break
                if (stopped.get()) break
                delay(Random.nextLong(60, 160))
            }
        }

        val finalParts = TikTokTextUtils.parseTikTokUrlParts(resolvedUrl)
        val vidId = finalParts.videoId ?: preservedVid ?: ""
        val cmtId = finalParts.commentId ?: preservedCid ?: ""
        val owner = finalParts.author.ifEmpty { preservedOwner }
        val mediaType = finalParts.mediaType.ifEmpty { preservedMedia }.ifEmpty { "video" }

        val canonicalUrl = if (vidId.isNotEmpty()) {
            val ownerSlug = if (owner.isNotEmpty()) "@$owner" else "@_"
            buildString {
                append("https://www.tiktok.com/").append(ownerSlug).append("/")
                    .append(mediaType).append("/").append(vidId)
                if (cmtId.isNotEmpty()) append("?comment_id=").append(cmtId)
            }
        } else {
            resolvedUrl
        }

        val meta = LinkMeta(
            origUrl = origUrl,
            shortCode = shortCode,
            resolvedUrl = resolvedUrl,
            canonicalUrl = canonicalUrl,
            videoId = vidId,
            commentId = cmtId,
            urlIsReply = urlIsReply || ssrInfo.isReply,
            videoOwner = owner,
            videoTs = TikTokTextUtils.timestampFromSnowflake(vidId),
            cmtTs = ssrInfo.cmtTs ?: TikTokTextUtils.timestampFromSnowflake(cmtId),
            ssrNick = ssrInfo.nick,
            ssrUniqueId = ssrInfo.uniqueId,
            ssrUid = ssrInfo.uid,
            ssrText = ssrInfo.text,
            ssrIsReply = ssrInfo.isReply || urlIsReply
        )
        if (vidId.isNotEmpty()) {
            metaCache[origUrl] = meta
        }
        return meta
    }

    // --- Tier 2: Direct TikTok Comment API ---

    private fun warmUpTikTokSession() {
        if (!tiktokWarmed.compareAndSet(false, true)) return
        val req = Request.Builder()
            .url("https://www.tiktok.com/explore")
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8")
            .get()
            .build()
        executeCall(directRedirectClient, req)?.use { /* cookies stored in cookieJar */ }
    }

    private fun buildDirectRecord(
        origIdx: Int,
        origUrl: String,
        meta: LinkMeta,
        foundObj: JSONObject,
        cidMatched: Boolean,
        maxHours: Double,
        sourceTag: String
    ): CommentRecord {
        val (nick, handle, uid) = TikTokTextUtils.extractCommenterIdentity(foundObj)
        val cmtText = foundObj.optString("text", "").trim()
        val objCid = foundObj.optString("cid", "").ifEmpty { meta.commentId }
        val isReply = TikTokTextUtils.detectIsReply(
            foundObj,
            sourceTag = sourceTag,
            urlIsReply = meta.urlIsReply
        )
        val cmtTs = TikTokTextUtils.normalizeTimestamp(foundObj.opt("create_time"))
            ?: meta.cmtTs
            ?: TikTokTextUtils.timestampFromSnowflake(objCid)
        val videoTs = meta.videoTs ?: TikTokTextUtils.timestampFromSnowflake(meta.videoId)
        val tr = TikTokTextUtils.evaluateTimeRule(videoTs, cmtTs, maxHours)
        val dateFields = TikTokTextUtils.formatCmtDateFields(cmtTs)

        emitRaw("[$sourceTag] vid=${meta.videoId} cid=$objCid reply=$isReply exact=$cidMatched user=${nick.ifEmpty { handle }}")

        return CommentRecord(
            idx = origIdx,
            url = origUrl,
            canonicalUrl = meta.canonicalUrl.ifEmpty { origUrl },
            userName = nick.ifEmpty { handle },
            userUniqueId = handle,
            userUid = uid,
            cidMatched = cidMatched,
            isReply = isReply,
            content = cmtText,
            rawStatus = tr.status,
            status = tr.status,
            reason = tr.reason,
            timeSummary = tr.timeSummary,
            diffHours = tr.diffHours,
            cmtTs = dateFields.cmtTs,
            cmtDate = dateFields.cmtDate,
            cmtDateVn = dateFields.cmtDateVn,
            cmtDay = dateFields.cmtDay,
            source = sourceTag
        )
    }

    private fun fetchCommentDirectTikTok(
        origIdx: Int,
        origUrl: String,
        meta: LinkMeta,
        rawCookie: String,
        maxHours: Double,
        lockedProfile: TargetUserProfile?
    ): CommentRecord? {
        val vidId = meta.videoId
        val cmtId = meta.commentId
        if (vidId.isEmpty()) return null

        if (cmtId.isNotEmpty() && (meta.ssrNick.isNotEmpty() || meta.ssrUniqueId.isNotEmpty())) {
            if (!TikTokTextUtils.matchesCommentKeyword(meta.ssrText, kwCmt)) return null
            val tr = TikTokTextUtils.evaluateTimeRule(meta.videoTs, meta.cmtTs, maxHours)
            val dateFields = TikTokTextUtils.formatCmtDateFields(meta.cmtTs)
            return CommentRecord(
                idx = origIdx,
                url = origUrl,
                canonicalUrl = meta.canonicalUrl.ifEmpty { origUrl },
                userName = meta.ssrNick.ifEmpty { meta.ssrUniqueId },
                userUniqueId = meta.ssrUniqueId,
                userUid = meta.ssrUid,
                cidMatched = true,
                isReply = meta.ssrIsReply || meta.urlIsReply,
                content = meta.ssrText,
                rawStatus = tr.status,
                status = tr.status,
                reason = tr.reason,
                timeSummary = tr.timeSummary,
                diffHours = tr.diffHours,
                cmtTs = dateFields.cmtTs,
                cmtDate = dateFields.cmtDate,
                cmtDateVn = dateFields.cmtDateVn,
                cmtDay = dateFields.cmtDay,
                source = "SSR"
            )
        }

        if (cmtId.isEmpty() && !(lockedProfile != null && lockedProfile.confident)) return null
        if (directApiDisabled.get()) return null

        if (rawCookie.isEmpty()) warmUpTikTokSession()

        val urlBuilder = TIKTOK_COMMENT_LIST_API.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("aid", "1988")
            ?.addQueryParameter("aweme_id", vidId)
            ?.addQueryParameter("count", "50")
            ?.addQueryParameter("cursor", "0")
            ?.addQueryParameter("current_region", "VN")
            ?.addQueryParameter("app_language", "vi-VN")
            ?: return null
        if (cmtId.isNotEmpty()) urlBuilder.addQueryParameter("insert_ids", cmtId)

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", DESKTOP_UA)
            .header("Accept", "application/json, text/plain, */*")
            .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8")
            .header("Referer", meta.canonicalUrl.ifEmpty { "https://www.tiktok.com/@_/video/$vidId" })

        val cookieHdr = TikTokTextUtils.buildTikTokCookieHeader(rawCookie)
        if (cookieHdr.isNotEmpty()) reqBuilder.header("Cookie", cookieHdr)

        executeCall(directRedirectClient, reqBuilder.get().build())?.use { resp ->
            val body = runCatching { resp.body?.string() ?: "" }.getOrDefault("")
            if (resp.code == 403 || resp.code == 429 || body.isEmpty()) {
                if (directApiBlocks.incrementAndGet() >= 12) directApiDisabled.set(true)
                return null
            }
            if (resp.code != 200) return null

            val data = runCatching { JSONObject(body) }.getOrNull() ?: return null
            val comments = data.optJSONArray("comments")
            if (comments == null || comments.length() == 0) {
                val stCode = data.optInt("status_code", 0)
                if (stCode != 0) {
                    if (directApiBlocks.incrementAndGet() >= 12) directApiDisabled.set(true)
                }
                return null
            }

            directApiBlocks.set(0)

            if (cmtId.isNotEmpty()) {
                for (i in 0 until comments.length()) {
                    val cObj = comments.optJSONObject(i) ?: continue
                    if (cObj.optString("cid", "") == cmtId) {
                        if (!TikTokTextUtils.matchesCommentKeyword(cObj.optString("text", ""), kwCmt)) {
                            return null
                        }
                        return buildDirectRecord(origIdx, origUrl, meta, cObj, true, maxHours, "DIRECT")
                    }
                    val replies = cObj.optJSONArray("reply_comment") ?: continue
                    for (j in 0 until replies.length()) {
                        val rep = replies.optJSONObject(j) ?: continue
                        if (rep.optString("cid", "") == cmtId) {
                            if (!TikTokTextUtils.matchesCommentKeyword(rep.optString("text", ""), kwCmt)) {
                                return null
                            }
                            return buildDirectRecord(origIdx, origUrl, meta, rep, true, maxHours, "DIRECT-REP")
                        }
                    }
                }

                // Scan nested replies on top 5 parent comments (max 3 API calls)
                var checkedParents = 0
                val maxParents = minOf(5, comments.length())
                for (i in 0 until maxParents) {
                    if (stopped.get() || checkedParents >= 3) break
                    val candParent = comments.optJSONObject(i) ?: continue
                    val parentCid = candParent.optString("cid", "")
                    val replyTotal = candParent.optInt("reply_comment_total", 0)
                    val loadedReps = candParent.optJSONArray("reply_comment")?.length() ?: 0
                    if (parentCid.isEmpty() || replyTotal <= loadedReps) continue
                    checkedParents++

                    val repUrl = TIKTOK_COMMENT_REPLY_API.toHttpUrlOrNull()?.newBuilder()
                        ?.addQueryParameter("aid", "1988")
                        ?.addQueryParameter("item_id", vidId)
                        ?.addQueryParameter("comment_id", parentCid)
                        ?.addQueryParameter("count", "50")
                        ?.addQueryParameter("cursor", "0")
                        ?.addQueryParameter("current_region", "VN")
                        ?.build() ?: continue

                    val repReq = Request.Builder()
                        .url(repUrl)
                        .header("User-Agent", DESKTOP_UA)
                        .header("Accept", "application/json, text/plain, */*")
                        .header("Accept-Language", "vi-VN,vi;q=0.9,en-US;q=0.8")
                        .header("Referer", meta.canonicalUrl.ifEmpty { "https://www.tiktok.com/@_/video/$vidId" })
                        .apply { if (cookieHdr.isNotEmpty()) header("Cookie", cookieHdr) }
                        .get()
                        .build()

                    executeCall(directRedirectClient, repReq)?.use { rRep ->
                        if (rRep.code == 200) {
                            val rBody = runCatching { rRep.body?.string() ?: "" }.getOrDefault("")
                            val repList = runCatching { JSONObject(rBody).optJSONArray("comments") }.getOrNull()
                            if (repList != null) {
                                for (k in 0 until repList.length()) {
                                    val rep = repList.optJSONObject(k) ?: continue
                                    if (rep.optString("cid", "") == cmtId) {
                                        if (!TikTokTextUtils.matchesCommentKeyword(rep.optString("text", ""), kwCmt)) {
                                            return null
                                        }
                                        return buildDirectRecord(origIdx, origUrl, meta, rep, true, maxHours, "DIRECT-REP2")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (lockedProfile != null && lockedProfile.confident && (onlyTargetUser || manualTargetKw.isNotEmpty())) {
                for (i in 0 until comments.length()) {
                    val cObj = comments.optJSONObject(i) ?: continue
                    val id = TikTokTextUtils.extractCommenterIdentity(cObj)
                    if (TikTokTextUtils.matchesTargetProfile(id.nick, id.handle, id.uid, lockedProfile) &&
                        TikTokTextUtils.matchesCommentKeyword(cObj.optString("text", ""), kwCmt)
                    ) {
                        return buildDirectRecord(origIdx, origUrl, meta, cObj, false, maxHours, "DIRECT-USR")
                    }
                    val replies = cObj.optJSONArray("reply_comment") ?: continue
                    for (j in 0 until replies.length()) {
                        val rep = replies.optJSONObject(j) ?: continue
                        val rid = TikTokTextUtils.extractCommenterIdentity(rep)
                        if (TikTokTextUtils.matchesTargetProfile(rid.nick, rid.handle, rid.uid, lockedProfile) &&
                            TikTokTextUtils.matchesCommentKeyword(rep.optString("text", ""), kwCmt)
                        ) {
                            return buildDirectRecord(origIdx, origUrl, meta, rep, false, maxHours, "DIRECT-USR-REP")
                        }
                    }
                }
            }
        }
        return null
    }

    // --- Tier 3 & 4: checkcmt.cc streaming SSE API ---

    private fun findBatchPositionSmart(
        batchItems: List<IndexedLink>,
        metaMap: Map<Int, LinkMeta>,
        finalizedPositions: Set<Int>,
        unresolvedVidBinding: MutableMap<String, Int>,
        rawLink: String,
        resolvedFromApi: String,
        apiVidId: String,
        apiCmtId: String,
        payload: JSONObject
    ): Pair<Int?, Boolean> {
        if (apiCmtId.isNotEmpty()) {
            for ((pos, item) in batchItems.withIndex()) {
                val expCid = metaMap[item.idx]?.commentId.orEmpty()
                if (expCid.isNotEmpty() && expCid == apiCmtId) {
                    return pos to true
                }
            }
        }

        val candUrls = listOf(rawLink, resolvedFromApi).filter { it.isNotEmpty() }
        val candNormUrls = candUrls.map { TikTokTextUtils.normalizeUrlKey(it) }.toSet()
        val candShortCodes = candUrls.map { TikTokTextUtils.extractShortCode(it) }.filter { it.isNotEmpty() }.toSet()

        if (candNormUrls.isNotEmpty() || candShortCodes.isNotEmpty()) {
            for (preferOpen in listOf(true, false)) {
                for ((pos, item) in batchItems.withIndex()) {
                    if (preferOpen && pos in finalizedPositions) continue
                    val m = metaMap[item.idx]
                    if (candShortCodes.isNotEmpty() && m?.shortCode in candShortCodes) {
                        return pos to false
                    }
                    val knownKeys = listOf(
                        TikTokTextUtils.normalizeUrlKey(item.url),
                        TikTokTextUtils.normalizeUrlKey(m?.resolvedUrl),
                        TikTokTextUtils.normalizeUrlKey(m?.canonicalUrl)
                    ).filter { it.isNotEmpty() }.toSet()
                    if (candNormUrls.intersect(knownKeys).isNotEmpty()) {
                        return pos to false
                    }
                }
            }
        }

        if (apiVidId.isNotEmpty()) {
            unresolvedVidBinding[apiVidId]?.let { return it to false }
            for (preferOpen in listOf(true, false)) {
                for ((pos, item) in batchItems.withIndex()) {
                    if (preferOpen && pos in finalizedPositions) continue
                    if (metaMap[item.idx]?.videoId == apiVidId) {
                        return pos to false
                    }
                }
            }
        }

        for (idxK in listOf("link_index", "index", "idx")) {
            if (payload.has(idxK)) {
                val rawI = payload.opt(idxK)
                if (rawI is Int) {
                    if (rawI in batchItems.indices) return rawI to false
                    if (idxK == "link_index" && rawI in 1..batchItems.size) return (rawI - 1) to false
                }
            }
        }

        if (batchItems.size == 1) return 0 to false

        if (apiVidId.isNotEmpty()) {
            val boundPositions = unresolvedVidBinding.values.toSet()
            for ((pos, item) in batchItems.withIndex()) {
                if (pos in finalizedPositions || pos in boundPositions) continue
                if (metaMap[item.idx]?.videoId.isNullOrEmpty()) {
                    unresolvedVidBinding[apiVidId] = pos
                    return pos to false
                }
            }
        }
        return null to false
    }

    private fun extractCommentCandidatesFromPayload(payload: JSONObject): Pair<List<JSONObject>, Boolean> {
        val arr = TikTokTextUtils.deepFindFirst(payload, listOf("comments", "comment_list", "items"))
        if (arr is JSONArray) {
            val out = mutableListOf<JSONObject>()
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                out.add(c)
                val nestedReps = c.optJSONArray("reply_comment") ?: c.optJSONArray("replies") ?: continue
                for (j in 0 until nestedReps.length()) {
                    val rep = nestedReps.optJSONObject(j) ?: continue
                    val copy = runCatching { JSONObject(rep.toString()) }.getOrDefault(rep)
                    copy.put("_nested_reply", true)
                    out.add(copy)
                }
            }
            return out to true
        }
        return listOf(payload) to false
    }

    private fun unpackJsonRecords(raw: String): List<JSONObject> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (trimmed.startsWith("[")) {
            val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { add(it) }
                }
            }
        }
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
        for (wrapK in listOf("results", "records", "data")) {
            val arr = obj.optJSONArray(wrapK) ?: continue
            if (arr.length() > 0) {
                val list = mutableListOf<JSONObject>()
                var allObj = true
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    if (o == null) {
                        allObj = false
                        break
                    }
                    list.add(o)
                }
                if (allObj) return list
            }
        }
        return listOf(obj)
    }

    private suspend fun queryCheckCmtBatch(
        batchItems: List<IndexedLink>,
        metaMap: ConcurrentHashMap<Int, LinkMeta>,
        sessionIdVal: String,
        proxyVal: String,
        kwNick: String,
        fetchMode: String,
        commentsPerLink: Int,
        useOrigUrl: Boolean,
        maxHours: Double,
        lockedProfile: TargetUserProfile?,
        onFinalized: ((CommentRecord) -> Unit)?
    ): Map<Int, CommentRecord> {
        if (stopped.get() || batchItems.isEmpty()) return emptyMap()

        val linksForApi = batchItems.map { item ->
            if (useOrigUrl) item.url
            else metaMap[item.idx]?.canonicalUrl?.ifEmpty { item.url } ?: item.url
        }
        val linksBlock = linksForApi.joinToString("\r\n")
        val targetMatch = maxOf(1000, batchItems.size * maxOf(commentsPerLink, 50)).toString()

        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("action", "stream")
            .addFormDataPart("sessionid", sessionIdVal)
            .addFormDataPart("proxy", proxyVal)
            .addFormDataPart("fetch_mode", fetchMode)
            .addFormDataPart("target_match", targetMatch)
            .addFormDataPart("comments_per_link", commentsPerLink.toString())
            .addFormDataPart("date_from", "")
            .addFormDataPart("date_to", "")
            .addFormDataPart("kw_nickname", kwNick)
            .addFormDataPart("kw_comment", kwCmt)
            .addFormDataPart("filter_mode", "OR")
            .addFormDataPart("links", linksBlock)
            .build()

        val bestByPos = mutableMapOf<Int, Pair<Int, CommentRecord>>()
        val finalizedPositions = mutableSetOf<Int>()
        val unresolvedVidBinding = mutableMapOf<String, Int>()

        val skipEventTypes = setOf(
            "ping", "heartbeat", "progress", "start", "init",
            "done", "complete", "finished", "summary"
        )

        fun processPayload(payload: JSONObject) {
            val evType = (payload.optString("type", "")
                .ifEmpty { payload.optString("event", "") }
                .ifEmpty { payload.optString("action", "") })
                .trim().lowercase(Locale.ROOT)
            if (evType in skipEventTypes) return

            val rawLink = TikTokTextUtils.deepFindFirst(
                payload,
                listOf("input_url", "original_url", "short_url", "url", "link", "target_url", "share_url")
            )?.toString()?.trim().orEmpty()
            val resolvedFromApi = TikTokTextUtils.deepFindFirst(
                payload,
                listOf("resolved_url", "final_url", "full_url", "pc_url", "redirect_url")
            )?.toString()?.trim().orEmpty()
            var apiVidId = TikTokTextUtils.deepFindFirst(
                payload, listOf("video_id", "aweme_id", "item_id", "vid")
            )?.toString()?.trim().orEmpty()
            var topCmtId = TikTokTextUtils.deepFindFirst(
                payload, listOf("comment_id", "cid", "reply_comment_id")
            )?.toString()?.trim().orEmpty()

            var payloadUrlReply = false
            for (candU in listOf(rawLink, resolvedFromApi)) {
                if (candU.isNotEmpty()) {
                    if (TikTokTextUtils.isReplyUrl(candU)) payloadUrlReply = true
                    val parts = TikTokTextUtils.parseTikTokUrlParts(candU)
                    if (apiVidId.isEmpty() && !parts.videoId.isNullOrEmpty()) apiVidId = parts.videoId
                    if (topCmtId.isEmpty() && !parts.commentId.isNullOrEmpty()) topCmtId = parts.commentId
                }
            }

            val (pos, topCidMatched) = findBatchPositionSmart(
                batchItems, metaMap, finalizedPositions, unresolvedVidBinding,
                rawLink, resolvedFromApi, apiVidId, topCmtId, payload
            )
            if (pos == null) return

            val item = batchItems[pos]
            var metaSnap = metaMap[item.idx] ?: LinkMeta(origUrl = item.url)
            var metaChanged = false
            if (payloadUrlReply && !metaSnap.urlIsReply) {
                metaSnap = metaSnap.copy(urlIsReply = true)
                metaChanged = true
            }
            if (apiVidId.isNotEmpty() && metaSnap.videoId.isEmpty()) {
                val newCanon = when {
                    resolvedFromApi.isNotEmpty() && !TikTokTextUtils.SHORT_TIKTOK_RE.containsMatchIn(resolvedFromApi) -> resolvedFromApi
                    rawLink.isNotEmpty() && !TikTokTextUtils.SHORT_TIKTOK_RE.containsMatchIn(rawLink) -> rawLink
                    else -> metaSnap.canonicalUrl
                }
                metaSnap = metaSnap.copy(
                    videoId = apiVidId,
                    videoTs = metaSnap.videoTs ?: TikTokTextUtils.timestampFromSnowflake(apiVidId),
                    canonicalUrl = newCanon
                )
                metaChanged = true
            }
            if (metaChanged) {
                metaMap[item.idx] = metaSnap
                if (metaSnap.videoId.isNotEmpty()) metaCache[item.url] = metaSnap
            }

            val expectedCid = metaSnap.commentId
            val (candObjs, wasList) = extractCommentCandidatesFromPayload(payload)
            if (candObjs.isEmpty()) return

            var videoTsTop: Double? = null
            for (vk in listOf("video_time", "video_create_time", "aweme_time", "post_time", "video_date")) {
                videoTsTop = TikTokTextUtils.normalizeTimestamp(TikTokTextUtils.deepFindFirst(payload, listOf(vk)))
                if (videoTsTop != null) break
            }

            val targetLocked = lockedProfile != null && lockedProfile.confident &&
                (onlyTargetUser || manualTargetKw.isNotEmpty())

            for (cObj in candObjs) {
                val objCid = TikTokTextUtils.extractObjCommentId(cObj)
                    .ifEmpty { if (wasList) "" else topCmtId }
                val cmtTextRaw = TikTokTextUtils.deepFindFirst(
                    cObj,
                    listOf("comment", "text", "content", "cmt", "comment_text", "comment_content", "body")
                )
                val cmtText = if (cmtTextRaw != null && cmtTextRaw !is JSONObject && cmtTextRaw !is JSONArray) {
                    cmtTextRaw.toString().trim()
                } else ""
                val (nick, handle, uid) = TikTokTextUtils.extractCommenterIdentity(cObj)

                val hasLive = cmtText.isNotEmpty() || nick.isNotEmpty() ||
                    handle.isNotEmpty() || uid.isNotEmpty() || objCid.isNotEmpty()
                if (!hasLive) continue

                if (kwCmt.isNotEmpty() && !TikTokTextUtils.matchesCommentKeyword(cmtText, kwCmt)) continue

                val cidExact = (expectedCid.isNotEmpty() && objCid.isNotEmpty() && expectedCid == objCid) ||
                    (topCidMatched && !wasList)
                val userMatchesTarget = if (targetLocked) {
                    TikTokTextUtils.matchesTargetProfile(nick, handle, uid, lockedProfile)
                } else false

                val priority = when {
                    cidExact && (!targetLocked || userMatchesTarget) -> 5
                    cidExact && targetLocked && !userMatchesTarget -> 4
                    userMatchesTarget -> 3
                    !targetLocked -> {
                        if (expectedCid.isNotEmpty() && objCid.isNotEmpty() && expectedCid != objCid) continue
                        2
                    }
                    else -> continue
                }

                val prev = bestByPos[pos]
                if (prev != null && prev.first >= priority) continue

                val vidId = apiVidId.ifEmpty { metaSnap.videoId }
                val cmtId = objCid.ifEmpty { expectedCid }
                val canonUrl = metaSnap.canonicalUrl.ifEmpty { resolvedFromApi }.ifEmpty { item.url }

                var isReply = TikTokTextUtils.detectIsReply(
                    cObj,
                    sourceTag = if (cObj.optBoolean("_nested_reply", false)) "NESTED-REP" else "",
                    urlIsReply = metaSnap.urlIsReply || payloadUrlReply
                )
                if (!isReply && !wasList) {
                    isReply = TikTokTextUtils.detectIsReply(
                        payload,
                        urlIsReply = metaSnap.urlIsReply || payloadUrlReply
                    )
                }

                val videoTs = videoTsTop ?: metaSnap.videoTs ?: TikTokTextUtils.timestampFromSnowflake(vidId)
                var cmtTs: Double? = null
                val cTarget = if (wasList) cObj else payload
                for (ck in listOf(
                    "create_time", "comment_time", "cmt_time", "ctime",
                    "time", "timestamp", "created_at", "date", "comment_date"
                )) {
                    cmtTs = TikTokTextUtils.normalizeTimestamp(TikTokTextUtils.deepFindFirst(cTarget, listOf(ck)))
                    if (cmtTs != null) break
                }
                if (cmtTs == null) {
                    cmtTs = metaSnap.cmtTs ?: TikTokTextUtils.timestampFromSnowflake(cmtId)
                }

                val tr = TikTokTextUtils.evaluateTimeRule(videoTs, cmtTs, maxHours)
                val dateFields = TikTokTextUtils.formatCmtDateFields(cmtTs)
                val rec = CommentRecord(
                    idx = item.idx,
                    url = item.url,
                    canonicalUrl = canonUrl,
                    userName = nick.ifEmpty { handle },
                    userUniqueId = handle,
                    userUid = uid,
                    cidMatched = cidExact,
                    isReply = isReply,
                    content = cmtText,
                    rawStatus = tr.status,
                    status = if (priority == 4) CommentStatus.SKIPPED_USER else tr.status,
                    reason = tr.reason,
                    timeSummary = tr.timeSummary,
                    diffHours = tr.diffHours,
                    cmtTs = dateFields.cmtTs,
                    cmtDate = dateFields.cmtDate,
                    cmtDateVn = dateFields.cmtDateVn,
                    cmtDay = dateFields.cmtDay,
                    source = "API-$fetchMode"
                )
                bestByPos[pos] = priority to rec

                if (priority >= 3) {
                    finalizedPositions.add(pos)
                    onFinalized?.invoke(rec)
                }
            }
        }

        fun handleJsonLine(rawStr: String) {
            var line = rawStr.trim()
            if (line.isEmpty() || line.startsWith(":")) return
            if (line.startsWith("data:")) line = line.substring(5).trim()
            if (line.isEmpty() || line == "[DONE]") return
            for (obj in unpackJsonRecords(line)) {
                processPayload(obj)
            }
        }

        for (attempt in 0 until 2) {
            if (stopped.get()) break
            val req = Request.Builder()
                .url(CHECKCMT_ENDPOINT)
                .header("accept", "*/*")
                .header("accept-language", "vi,en-GB;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("cache-control", "no-cache")
                .header("origin", "https://checkcmt.cc")
                .header("pragma", "no-cache")
                .header("referer", "https://checkcmt.cc/")
                .header("user-agent", DESKTOP_UA)
                .post(body)
                .build()

            var shouldRetry = false
            try {
                val call = streamClient.newCall(req)
                activeCalls.add(call)
                try {
                    call.execute().use { resp ->
                        if (resp.code in listOf(429, 500, 502, 503, 504)) {
                            emitRaw("[HTTP ${resp.code} retry ${attempt + 1}] ($fetchMode)")
                            shouldRetry = attempt == 0 && !stopped.get()
                            return@use
                        }
                        if (resp.code != 200) {
                            val errTxt = runCatching { resp.body?.string()?.take(260) ?: "" }.getOrDefault("")
                            emitRaw("[HTTP ${resp.code}] ($fetchMode) $errTxt")
                            return@use
                        }
                        val stream = resp.body?.byteStream() ?: return@use
                        BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                            while (!stopped.get()) {
                                val line = reader.readLine() ?: break
                                val trimmed = line.trim()
                                if (trimmed.isNotEmpty()) {
                                    emitRaw(trimmed)
                                    handleJsonLine(trimmed)
                                }
                            }
                        }
                    }
                } finally {
                    activeCalls.remove(call)
                }
            } catch (exc: Exception) {
                if (!stopped.get()) {
                    emitRaw("[EXCEPTION $fetchMode #${attempt + 1}] ${exc::class.java.simpleName}: ${exc.message}")
                    shouldRetry = attempt == 0
                }
            }
            if (shouldRetry && !stopped.get()) {
                delay(1000)
                continue
            }
            break
        }

        val out = mutableMapOf<Int, CommentRecord>()
        for ((pos, pair) in bestByPos) {
            val rec = pair.second
            out[rec.idx] = rec
            if (pos !in finalizedPositions) {
                onFinalized?.invoke(rec)
            }
        }
        return out
    }

    // --- Pipeline Orchestration ---

    private fun makeSmartBatches(
        items: List<IndexedLink>,
        metaMap: Map<Int, LinkMeta>,
        defaultBatchSize: Int
    ): List<List<IndexedLink>> {
        val resolved = mutableListOf<IndexedLink>()
        val unresolved = mutableListOf<IndexedLink>()
        for (item in items) {
            if (!metaMap[item.idx]?.videoId.isNullOrEmpty()) resolved.add(item)
            else unresolved.add(item)
        }
        val batches = mutableListOf<List<IndexedLink>>()
        var i = 0
        while (i < resolved.size) {
            batches.add(resolved.subList(i, minOf(i + defaultBatchSize, resolved.size)))
            i += defaultBatchSize
        }
        for (u in unresolved) {
            batches.add(listOf(u))
        }
        return batches
    }

    suspend fun run(indexedLinks: List<IndexedLink>) = withContext(Dispatchers.IO) {
        val workers = params.workers.coerceIn(1, 4)
        val batchSize = params.batchSize.coerceIn(1, 25)
        val scanDepth = params.scanDepth.coerceIn(10, 300)
        val rawCookie = TikTokTextUtils.normalizeCookieInput(params.rawCookie)
        val sessionIdVal = TikTokTextUtils.extractSessionId(rawCookie)
        val proxyVal = params.proxy.trim()
        val autoRetry = params.autoRetry
        val maxHours = params.maxHours
        val totalAll = indexedLinks.size

        val resolvedResults = ConcurrentHashMap<Int, CommentRecord>()

        fun setStage(msg: String) {
            onEvent(CheckerEvent.Stage(msg, resolvedResults.size, totalAll))
        }

        fun emitRecord(rec: CommentRecord) {
            resolvedResults[rec.idx] = rec
            onEvent(CheckerEvent.Record(rec, resolvedResults.size, totalAll))
        }

        fun refreshTargetProfile(isFinal: Boolean = false): TargetUserProfile? {
            val snap = resolvedResults.values.toList()
            val prof = TikTokTextUtils.computeTargetUserProfile(
                records = snap,
                manualTargetKw = manualTargetKw,
                onlyTargetUser = onlyTargetUser,
                isFinal = isFinal
            )
            synchronized(targetUserLock) {
                if (prof != null && (prof.confident || isFinal)) {
                    val oldSig = targetUserProfile?.signature
                    targetUserProfile = prof
                    if (prof.signature != oldSig) {
                        onEvent(CheckerEvent.UserProfile(prof))
                    }
                }
                return targetUserProfile
            }
        }

        if (manualTargetKw.isNotEmpty()) {
            val kwNorm = TikTokTextUtils.normIdentity(manualTargetKw)
            val initProf = TargetUserProfile(
                mode = "manual",
                display = manualTargetKw,
                confident = true,
                kwNorm = kwNorm,
                apiKw = manualTargetKw,
                apiToken = TikTokTextUtils.extractSafeSearchToken(manualTargetKw),
                signature = "manual:$kwNorm"
            )
            targetUserProfile = initProf
            onEvent(CheckerEvent.UserProfile(initProf))
        }

        try {
            val validItems = mutableListOf<IndexedLink>()
            for (item in indexedLinks) {
                var u = item.url.trim()
                if (!u.lowercase(Locale.ROOT).startsWith("http://") &&
                    !u.lowercase(Locale.ROOT).startsWith("https://")
                ) {
                    u = "https://$u"
                }
                if (!TikTokTextUtils.TIKTOK_URL_RE.containsMatchIn(u)) {
                    emitRecord(
                        CommentRecord(
                            idx = item.idx,
                            url = item.url,
                            canonicalUrl = item.url,
                            rawStatus = CommentStatus.DEAD,
                            status = CommentStatus.DEAD,
                            reason = "Sai định dạng link TikTok"
                        )
                    )
                } else {
                    validItems.add(item)
                }
            }

            if (validItems.isEmpty() || stopped.get()) return@withContext

            // Tier 1-2: Resolve & direct TikTok API
            setStage("Tầng 1-2/4: Giải mã ${validItems.size} link & tra thẳng TikTok API...")
            val metaMap = ConcurrentHashMap<Int, LinkMeta>()
            val initialLocked = refreshTargetProfile()

            val resolveWorkers = minOf(12, maxOf(4, validItems.size))
            val resolveSem = Semaphore(resolveWorkers)
            val doneResolve = AtomicInteger(0)

            coroutineScope {
                validItems.map { item ->
                    async {
                        resolveSem.withPermit {
                            if (stopped.get()) return@withPermit
                            val meta = resolveSingleLinkMetadata(item.url)
                            metaMap[item.idx] = meta
                            if (!stopped.get()) {
                                val directRec = fetchCommentDirectTikTok(
                                    origIdx = item.idx,
                                    origUrl = item.url,
                                    meta = meta,
                                    rawCookie = rawCookie,
                                    maxHours = maxHours,
                                    lockedProfile = initialLocked
                                )
                                if (directRec != null) emitRecord(directRec)
                            }
                            val done = doneResolve.incrementAndGet()
                            if (done % 3 == 0 || done == validItems.size) {
                                setStage(
                                    "Tầng 1-2/4: Giải mã $done/${validItems.size} (Khớp trực tiếp: ${resolvedResults.size})"
                                )
                            }
                        }
                    }
                }.awaitAll()
            }

            if (stopped.get()) return@withContext

            var lockedProfile = refreshTargetProfile()
            var remaining = validItems.filter { !resolvedResults.containsKey(it.idx) }

            // Probe first links to auto-detect target user
            if (remaining.isNotEmpty() && onlyTargetUser && manualTargetKw.isEmpty() &&
                !(lockedProfile != null && lockedProfile.confident)
            ) {
                val probeCount = minOf(6, remaining.size)
                val probeBatch = remaining.take(probeCount)
                setStage("Đang thăm dò $probeCount link đầu để nhận diện User mục tiêu...")
                for (pb in makeSmartBatches(probeBatch, metaMap, 3)) {
                    if (stopped.get()) break
                    val probeOut = queryCheckCmtBatch(
                        batchItems = pb,
                        metaMap = metaMap,
                        sessionIdVal = sessionIdVal,
                        proxyVal = proxyVal,
                        kwNick = "",
                        fetchMode = "DATE",
                        commentsPerLink = maxOf(50, scanDepth),
                        useOrigUrl = false,
                        maxHours = maxHours,
                        lockedProfile = null,
                        onFinalized = null
                    )
                    for (rec in probeOut.values) emitRecord(rec)
                    lockedProfile = refreshTargetProfile()
                    if (lockedProfile != null && lockedProfile.confident) break
                }

                // Tier 2B: Fast direct check for links without comment_id now that user is known
                remaining = validItems.filter { !resolvedResults.containsKey(it.idx) }
                if (remaining.isNotEmpty() && lockedProfile != null && lockedProfile.confident &&
                    !directApiDisabled.get()
                ) {
                    val noCidItems = remaining.filter {
                        val m = metaMap[it.idx]
                        m != null && m.videoId.isNotEmpty() && m.commentId.isEmpty()
                    }
                    if (noCidItems.isNotEmpty()) {
                        setStage("Tầng 2B: Tra nhanh TikTok Direct cho ${noCidItems.size} link theo User...")
                        val sem2b = Semaphore(minOf(6, noCidItems.size))
                        coroutineScope {
                            noCidItems.map { item ->
                                async {
                                    sem2b.withPermit {
                                        if (stopped.get()) return@withPermit
                                        val m = metaMap[item.idx] ?: return@withPermit
                                        val rec = fetchCommentDirectTikTok(
                                            origIdx = item.idx,
                                            origUrl = item.url,
                                            meta = m,
                                            rawCookie = rawCookie,
                                            maxHours = maxHours,
                                            lockedProfile = lockedProfile
                                        )
                                        if (rec != null) emitRecord(rec)
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                }
            }

            if (stopped.get()) return@withContext

            lockedProfile = refreshTargetProfile()
            remaining = validItems.filter { !resolvedResults.containsKey(it.idx) }

            var fullKw = manualTargetKw.ifEmpty {
                if (onlyTargetUser && lockedProfile != null && lockedProfile.confident) lockedProfile.apiKw else ""
            }
            var safeTokenKw = if (lockedProfile != null && lockedProfile.confident) {
                lockedProfile.apiToken
            } else {
                TikTokTextUtils.extractSafeSearchToken(fullKw)
            }

            // Tier 3: Phase A (DATE)
            if (remaining.isNotEmpty()) {
                val passAKw = manualTargetKw.ifEmpty { safeTokenKw.ifEmpty { fullKw } }
                val kwLabel = if (passAKw.isNotEmpty()) " | Lọc: $passAKw" else ""
                setStage("Tầng 3/4 (Pha A): Quét ${remaining.size} link trên checkcmt.cc (DATE, sâu $scanDepth$kwLabel)...")
                val batches = makeSmartBatches(remaining, metaMap, batchSize)
                val semA = Semaphore(workers)
                coroutineScope {
                    batches.map { b ->
                        async {
                            semA.withPermit {
                                if (stopped.get()) return@withPermit
                                queryCheckCmtBatch(
                                    batchItems = b,
                                    metaMap = metaMap,
                                    sessionIdVal = sessionIdVal,
                                    proxyVal = proxyVal,
                                    kwNick = passAKw,
                                    fetchMode = "DATE",
                                    commentsPerLink = scanDepth,
                                    useOrigUrl = false,
                                    maxHours = maxHours,
                                    lockedProfile = lockedProfile,
                                    onFinalized = ::emitRecord
                                )
                            }
                        }
                    }.awaitAll()
                }
            }

            if (stopped.get()) return@withContext

            lockedProfile = refreshTargetProfile()
            if (fullKw.isEmpty() && onlyTargetUser && lockedProfile != null && lockedProfile.confident) {
                fullKw = lockedProfile.apiKw
                safeTokenKw = lockedProfile.apiToken
            }

            // Tier 4: Phase B (TOP) & Phase C (Rescue with original URL)
            val missed = validItems.filter { !resolvedResults.containsKey(it.idx) }
            if (missed.isNotEmpty() && autoRetry && !stopped.get()) {
                val retryDepth = maxOf(scanDepth * 2, 200)
                val passBKw = safeTokenKw.ifEmpty { fullKw }
                setStage("Tầng 4/4 (Pha B): Quét sâu lại ${missed.size} link trượt (TOP, sâu $retryDepth)...")
                val retryBatches = makeSmartBatches(missed, metaMap, minOf(6, batchSize))
                val semB = Semaphore(minOf(workers, 2))
                coroutineScope {
                    retryBatches.map { b ->
                        async {
                            semB.withPermit {
                                if (stopped.get()) return@withPermit
                                queryCheckCmtBatch(
                                    batchItems = b,
                                    metaMap = metaMap,
                                    sessionIdVal = sessionIdVal,
                                    proxyVal = proxyVal,
                                    kwNick = passBKw,
                                    fetchMode = "TOP",
                                    commentsPerLink = retryDepth,
                                    useOrigUrl = false,
                                    maxHours = maxHours,
                                    lockedProfile = lockedProfile,
                                    onFinalized = ::emitRecord
                                )
                            }
                        }
                    }.awaitAll()
                }

                val stillMissed = validItems.filter { !resolvedResults.containsKey(it.idx) }
                if (stillMissed.isNotEmpty() && !stopped.get()) {
                    setStage("Tầng 4/4 (Pha C cứu cuối): Quét ${stillMissed.size} link bằng link gốc & lọc cục bộ...")
                    val rescueBatches = makeSmartBatches(stillMissed, metaMap, 3)
                    val semC = Semaphore(minOf(workers, 2))
                    coroutineScope {
                        rescueBatches.map { b ->
                            async {
                                semC.withPermit {
                                    if (stopped.get()) return@withPermit
                                    queryCheckCmtBatch(
                                        batchItems = b,
                                        metaMap = metaMap,
                                        sessionIdVal = sessionIdVal,
                                        proxyVal = proxyVal,
                                        kwNick = "",
                                        fetchMode = "DATE",
                                        commentsPerLink = retryDepth,
                                        useOrigUrl = true,
                                        maxHours = maxHours,
                                        lockedProfile = lockedProfile,
                                        onFinalized = ::emitRecord
                                    )
                                }
                            }
                        }.awaitAll()
                    }
                }
            }

            if (!stopped.get()) {
                for (item in validItems) {
                    if (!resolvedResults.containsKey(item.idx)) {
                        val m = metaMap[item.idx]
                        emitRecord(
                            CommentRecord(
                                idx = item.idx,
                                url = item.url,
                                canonicalUrl = m?.canonicalUrl?.ifEmpty { item.url } ?: item.url,
                                rawStatus = CommentStatus.DEAD,
                                status = CommentStatus.DEAD,
                                reason = "Không tìm thấy cmt của user mục tiêu / Đã bị xóa"
                            )
                        )
                    }
                }
            }
            refreshTargetProfile(isFinal = true)
        } catch (exc: Exception) {
            onEvent(CheckerEvent.Error("${exc::class.java.simpleName}: ${exc.message}"))
        } finally {
            onEvent(CheckerEvent.Done(resolvedResults.size, totalAll, stopped.get()))
        }
    }
}
