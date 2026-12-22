package com.example.model

enum class CommentStatus {
    VALID,
    INVALID,
    DEAD,
    SKIPPED_USER
}

enum class ResultFilter(val label: String) {
    ALL("Tất cả"),
    VALID("Hợp lệ"),
    INVALID("Quá hạn"),
    DEAD("Chết"),
    RAW("Raw API")
}

enum class CommentTypeFilter(val label: String) {
    ALL("Loại: Tất cả"),
    ROOT("Chỉ Cmt gốc"),
    REPLY("Chỉ Reply")
}

data class IndexedLink(
    val idx: Int,
    val url: String
)

data class CookieProfile(
    val name: String,
    val cookie: String
)

data class CheckParams(
    val maxHours: Double = 24.0,
    val scanDepth: Int = 100,
    val batchSize: Int = 10,
    val workers: Int = 2,
    val onlyTargetUser: Boolean = true,
    val autoRetry: Boolean = true,
    val kwNick: String = "",
    val kwCmt: String = "",
    val rawCookie: String = "",
    val proxy: String = ""
)

data class TargetUserProfile(
    val mode: String, // "manual" or "auto"
    val display: String,
    val confident: Boolean,
    val uids: Set<String> = emptySet(),
    val uniqueIds: Set<String> = emptySet(),
    val names: Set<String> = emptySet(),
    val kwNorm: String = "",
    val apiKw: String = "",
    val apiHandle: String = "",
    val apiToken: String = "",
    val signature: String = ""
)

data class LinkMeta(
    val origUrl: String,
    val shortCode: String = "",
    val resolvedUrl: String = origUrl,
    val canonicalUrl: String = origUrl,
    val videoId: String = "",
    val commentId: String = "",
    val urlIsReply: Boolean = false,
    val videoOwner: String = "",
    val videoTs: Double? = null,
    val cmtTs: Double? = null,
    val ssrNick: String = "",
    val ssrUniqueId: String = "",
    val ssrUid: String = "",
    val ssrText: String = "",
    val ssrIsReply: Boolean = false
)

data class CommentRecord(
    val idx: Int,
    val url: String,
    val canonicalUrl: String = url,
    val userName: String = "",
    val userUniqueId: String = "",
    val userUid: String = "",
    val cidMatched: Boolean = false,
    val isReply: Boolean = false,
    val content: String = "",
    val rawStatus: CommentStatus = CommentStatus.DEAD,
    val status: CommentStatus = CommentStatus.DEAD,
    val reason: String = "",
    val timeSummary: String = "",
    val diffHours: Double? = null,
    val cmtTs: Double? = null,
    val cmtDate: String = "",
    val cmtDateVn: String = "",
    val cmtDay: Int? = null,
    val source: String = ""
)

sealed class CheckerEvent {
    data class Stage(val message: String, val completed: Int, val total: Int) : CheckerEvent()
    data class Raw(val line: String) : CheckerEvent()
    data class Record(val record: CommentRecord, val completed: Int, val total: Int) : CheckerEvent()
    data class UserProfile(val profile: TargetUserProfile) : CheckerEvent()
    data class Error(val message: String) : CheckerEvent()
    data class Done(val completed: Int, val total: Int, val stopped: Boolean) : CheckerEvent()
}

data class CheckerStats(
    val inputCount: Int = 0,
    val valid: Int = 0,
    val validRoot: Int = 0,
    val validReply: Int = 0,
    val invalid: Int = 0,
    val skippedUser: Int = 0,
    val dead: Int = 0,
    val filteredValid: Int = 0,
    val filteredPairs: Int = 0,
    val filteredInvalid: Int = 0
)

data class ToastMessage(
    val id: Long,
    val text: String,
    val isError: Boolean = false
)

data class MainUiState(
    val linksText: String = "",
    val isRunning: Boolean = false,
    val stageText: String = "Sẵn sàng",
    val totalLinks: Int = 0,
    val completed: Int = 0,
    val results: List<CommentRecord> = emptyList(),
    val rawLogs: List<String> = emptyList(),
    val activeFilter: ResultFilter = ResultFilter.ALL,
    val activeType: CommentTypeFilter = CommentTypeFilter.ALL,
    val filterDate: String = "",
    val filterDay: String = "",
    val targetProfile: TargetUserProfile? = null,
    val manualTargetKw: String = "",
    val stats: CheckerStats = CheckerStats(),
    // Settings
    val settingsExpanded: Boolean = false,
    val hoursText: String = "24",
    val scanDepth: Int = 100,
    val batchSize: Int = 10,
    val workers: Int = 2,
    val onlyTargetUser: Boolean = true,
    val autoRetry: Boolean = true,
    val kwNick: String = "",
    val kwCmt: String = "",
    val proxy: String = "",
    val cookieInput: String = "",
    val cookieProfiles: List<CookieProfile> = emptyList(),
    val selectedCookieProfileIndex: Int = -1,
    // Display & Copy toggles
    val showCmt: Boolean = true,
    val copyPair: Boolean = true,
    val copyTime: Boolean = false,
    val copyTag: Boolean = false,
    // Transient feedback
    val toast: ToastMessage? = null
)
