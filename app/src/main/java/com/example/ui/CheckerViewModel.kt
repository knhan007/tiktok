package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.PersistedSettings
import com.example.data.SettingsRepository
import com.example.engine.TikTokCommentCheckerEngine
import com.example.engine.TikTokTextUtils
import com.example.model.CheckParams
import com.example.model.CheckerEvent
import com.example.model.CheckerStats
import com.example.model.CommentRecord
import com.example.model.CommentStatus
import com.example.model.CommentTypeFilter
import com.example.model.CookieProfile
import com.example.model.IndexedLink
import com.example.model.MainUiState
import com.example.model.ResultFilter
import com.example.model.ToastMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CheckerViewModel(application: Application) : AndroidViewModel(application) {

    private val settingsRepo = SettingsRepository(application.applicationContext)

    private val _uiState = MutableStateFlow(
        MainUiState(filterDate = TikTokTextUtils.getTodayVnIso())
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val resultsByIdx = LinkedHashMap<Int, CommentRecord>()
    private var activeEngine: TikTokCommentCheckerEngine? = null
    private var activeJob: Job? = null
    private var saveJob: Job? = null
    private var toastCounter = 0L

    init {
        viewModelScope.launch {
            val loaded = settingsRepo.load()
            _uiState.update { state ->
                val safeProfileIdx = if (loaded.selectedCookieProfileIndex in loaded.cookieProfiles.indices) {
                    loaded.selectedCookieProfileIndex
                } else -1
                val updated = state.copy(
                    hoursText = loaded.hoursText,
                    scanDepth = loaded.scanDepth,
                    batchSize = loaded.batchSize,
                    workers = loaded.workers,
                    onlyTargetUser = loaded.onlyTargetUser,
                    autoRetry = loaded.autoRetry,
                    kwNick = loaded.kwNick,
                    kwCmt = loaded.kwCmt,
                    proxy = loaded.proxy,
                    activeType = loaded.activeType,
                    showCmt = loaded.showCmt,
                    copyPair = loaded.copyPair,
                    copyTime = loaded.copyTime,
                    copyTag = loaded.copyTag,
                    selectedCookieProfileIndex = safeProfileIdx,
                    cookieInput = loaded.cookieInput,
                    cookieProfiles = loaded.cookieProfiles,
                    manualTargetKw = loaded.kwNick.trim()
                )
                recomputeState(updated, isFinal = true)
            }
        }
    }

    private fun scheduleSaveSettings() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(200)
            val s = _uiState.value
            settingsRepo.save(
                PersistedSettings(
                    hoursText = s.hoursText,
                    scanDepth = s.scanDepth,
                    batchSize = s.batchSize,
                    workers = s.workers,
                    onlyTargetUser = s.onlyTargetUser,
                    autoRetry = s.autoRetry,
                    kwNick = s.kwNick,
                    kwCmt = s.kwCmt,
                    proxy = s.proxy,
                    activeType = s.activeType,
                    showCmt = s.showCmt,
                    copyPair = s.copyPair,
                    copyTime = s.copyTime,
                    copyTag = s.copyTag,
                    selectedCookieProfileIndex = s.selectedCookieProfileIndex,
                    cookieInput = s.cookieInput,
                    cookieProfiles = s.cookieProfiles
                )
            )
        }
    }

    fun showToast(text: String, isError: Boolean = false) {
        val msg = ToastMessage(id = ++toastCounter, text = text, isError = isError)
        _uiState.update { it.copy(toast = msg) }
    }

    fun clearToast(id: Long) {
        _uiState.update { if (it.toast?.id == id) it.copy(toast = null) else it }
    }

    fun updateLinksText(text: String) {
        _uiState.update { state ->
            val updated = state.copy(linksText = text)
            if (state.isRunning) updated else recomputeState(updated, isFinal = true)
        }
    }

    fun appendPastedLinks(raw: String) {
        if (raw.isBlank()) {
            showToast("Clipboard đang trống", true)
            return
        }
        _uiState.update { state ->
            val cur = state.linksText.trim()
            val combined = if (cur.isNotEmpty()) "$cur\n${raw.trim()}" else raw.trim()
            recomputeState(state.copy(linksText = combined), isFinal = true)
        }
        showToast("Đã dán link")
    }

    fun clearAll() {
        if (_uiState.value.isRunning) return
        resultsByIdx.clear()
        _uiState.update { state ->
            val cleared = state.copy(
                linksText = "",
                results = emptyList(),
                rawLogs = emptyList(),
                totalLinks = 0,
                completed = 0,
                stageText = "Sẵn sàng",
                targetProfile = null,
                manualTargetKw = ""
            )
            recomputeState(cleared, isFinal = true)
        }
    }

    fun toggleSettings() {
        _uiState.update { it.copy(settingsExpanded = !it.settingsExpanded) }
    }

    fun updateHoursText(v: String) {
        _uiState.update { it.copy(hoursText = v) }
        scheduleSaveSettings()
    }

    fun updateScanDepth(v: Int) {
        _uiState.update { it.copy(scanDepth = v) }
        scheduleSaveSettings()
    }

    fun updateBatchSize(v: Int) {
        _uiState.update { it.copy(batchSize = v) }
        scheduleSaveSettings()
    }

    fun updateWorkers(v: Int) {
        _uiState.update { it.copy(workers = v) }
        scheduleSaveSettings()
    }

    fun updateOnlyTargetUser(v: Boolean) {
        _uiState.update { state ->
            recomputeState(state.copy(onlyTargetUser = v), isFinal = !state.isRunning)
        }
        scheduleSaveSettings()
    }

    fun updateAutoRetry(v: Boolean) {
        _uiState.update { it.copy(autoRetry = v) }
        scheduleSaveSettings()
    }

    fun updateKwNick(v: String) {
        _uiState.update { it.copy(kwNick = v) }
        scheduleSaveSettings()
    }

    fun updateKwCmt(v: String) {
        _uiState.update { it.copy(kwCmt = v) }
        scheduleSaveSettings()
    }

    fun updateProxy(v: String) {
        _uiState.update { it.copy(proxy = v) }
        scheduleSaveSettings()
    }

    fun updateCookieInput(v: String) {
        _uiState.update { it.copy(cookieInput = v) }
        scheduleSaveSettings()
    }

    fun selectCookieProfile(index: Int) {
        _uiState.update { state ->
            val cookie = if (index in state.cookieProfiles.indices) {
                state.cookieProfiles[index].cookie
            } else state.cookieInput
            state.copy(selectedCookieProfileIndex = index, cookieInput = cookie)
        }
        scheduleSaveSettings()
    }

    fun saveCookieProfile(name: String, rawCookie: String) {
        val cleaned = TikTokTextUtils.normalizeCookieInput(rawCookie)
        if (cleaned.isEmpty()) {
            showToast("Ô SessionID đang trống", true)
            return
        }
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return
        _uiState.update { state ->
            val list = state.cookieProfiles + CookieProfile(trimmedName, cleaned)
            state.copy(
                cookieInput = cleaned,
                cookieProfiles = list,
                selectedCookieProfileIndex = list.lastIndex
            )
        }
        scheduleSaveSettings()
        showToast("Đã lưu \"$trimmedName\"")
    }

    fun deleteSelectedCookieProfile() {
        val s = _uiState.value
        val idx = s.selectedCookieProfileIndex
        if (idx !in s.cookieProfiles.indices) return
        val removedName = s.cookieProfiles[idx].name
        _uiState.update { state ->
            val list = state.cookieProfiles.toMutableList().apply { removeAt(idx) }
            state.copy(
                cookieProfiles = list,
                selectedCookieProfileIndex = -1,
                cookieInput = ""
            )
        }
        scheduleSaveSettings()
        showToast("Đã xóa \"$removedName\"")
    }

    fun setFilter(filter: ResultFilter) {
        _uiState.update { it.copy(activeFilter = filter) }
    }

    fun setCommentType(type: CommentTypeFilter) {
        _uiState.update { state -> recomputeState(state.copy(activeType = type), isFinal = !state.isRunning) }
        scheduleSaveSettings()
    }

    fun updateShowCmt(v: Boolean) {
        _uiState.update { it.copy(showCmt = v) }
        scheduleSaveSettings()
    }

    fun updateCopyPair(v: Boolean) {
        _uiState.update { it.copy(copyPair = v) }
        scheduleSaveSettings()
    }

    fun updateCopyTime(v: Boolean) {
        _uiState.update { it.copy(copyTime = v) }
        scheduleSaveSettings()
    }

    fun updateCopyTag(v: Boolean) {
        _uiState.update { it.copy(copyTag = v) }
        scheduleSaveSettings()
    }

    fun updateFilterDay(day: String) {
        val digitsOnly = day.filter { it.isDigit() }.take(2)
        _uiState.update { state ->
            val updated = state.copy(
                filterDay = digitsOnly,
                filterDate = if (digitsOnly.isNotEmpty()) "" else state.filterDate
            )
            recomputeState(updated, isFinal = !state.isRunning)
        }
    }

    fun updateFilterDate(isoDate: String) {
        _uiState.update { state ->
            val updated = state.copy(
                filterDate = isoDate,
                filterDay = if (isoDate.isNotEmpty()) "" else state.filterDay
            )
            recomputeState(updated, isFinal = !state.isRunning)
        }
    }

    fun clearDateFilter() {
        _uiState.update { state ->
            recomputeState(state.copy(filterDate = "", filterDay = ""), isFinal = !state.isRunning)
        }
    }

    // --- Check execution ---

    private fun readCheckParams(): CheckParams? {
        val s = _uiState.value
        val maxHours = s.hoursText.trim().replace(',', '.').toDoubleOrNull()
        if (maxHours == null || maxHours <= 0.0 || maxHours > 8760.0) {
            showToast("Số giờ phải lớn hơn 0", true)
            return null
        }
        val cleanedCookie = TikTokTextUtils.normalizeCookieInput(s.cookieInput)
        if (cleanedCookie != s.cookieInput) {
            _uiState.update { it.copy(cookieInput = cleanedCookie) }
            scheduleSaveSettings()
        }
        return CheckParams(
            maxHours = maxHours,
            scanDepth = s.scanDepth,
            batchSize = s.batchSize,
            workers = s.workers,
            onlyTargetUser = s.onlyTargetUser,
            autoRetry = s.autoRetry,
            kwNick = s.kwNick.trim(),
            kwCmt = s.kwCmt.trim(),
            rawCookie = cleanedCookie,
            proxy = s.proxy.trim()
        )
    }

    fun startCheck() {
        if (_uiState.value.isRunning) return
        val links = TikTokTextUtils.extractLinksFromText(_uiState.value.linksText)
        if (links.isEmpty()) {
            showToast("Vui lòng nhập ít nhất 1 link TikTok", true)
            return
        }
        val params = readCheckParams() ?: return
        val items = links.mapIndexed { idx, url -> IndexedLink(idx, url) }
        runEngine(items, params, preserveNonDead = false)
    }

    fun retryDead() {
        if (_uiState.value.isRunning) return
        val deadItems = _uiState.value.results
            .filter { it.status == CommentStatus.DEAD }
            .map { IndexedLink(it.idx, it.url) }
        if (deadItems.isEmpty()) {
            showToast("Không có link Chết nào", true)
            return
        }
        val baseParams = readCheckParams() ?: return
        val retryParams = baseParams.copy(
            scanDepth = maxOf(baseParams.scanDepth, 200),
            batchSize = minOf(baseParams.batchSize, 5),
            autoRetry = true
        )
        runEngine(deadItems, retryParams, preserveNonDead = true)
    }

    fun stopCheck() {
        if (!_uiState.value.isRunning) return
        _uiState.update { it.copy(stageText = "Đang dừng...") }
        activeEngine?.stop()
    }

    private fun runEngine(
        items: List<IndexedLink>,
        params: CheckParams,
        preserveNonDead: Boolean
    ) {
        if (!preserveNonDead) {
            resultsByIdx.clear()
            _uiState.update { state ->
                val reset = state.copy(
                    isRunning = true,
                    stageText = "Đang chuẩn bị kết nối...",
                    totalLinks = items.size,
                    completed = 0,
                    results = emptyList(),
                    rawLogs = emptyList(),
                    targetProfile = null,
                    manualTargetKw = params.kwNick
                )
                recomputeState(reset, isFinal = false)
            }
        } else {
            val kept = _uiState.value.results.filter { it.status != CommentStatus.DEAD }
            resultsByIdx.clear()
            for (r in kept) resultsByIdx[r.idx] = r
            _uiState.update { state ->
                val reset = state.copy(
                    isRunning = true,
                    stageText = "Đang quét lại ${items.size} link Chết...",
                    results = kept,
                    completed = kept.size
                )
                recomputeState(reset, isFinal = false)
            }
        }

        val engine = TikTokCommentCheckerEngine(params) { event ->
            viewModelScope.launch {
                handleEngineEvent(event, preserveNonDead)
            }
        }
        activeEngine = engine
        activeJob = viewModelScope.launch {
            engine.run(items)
        }
    }

    private fun handleEngineEvent(event: CheckerEvent, preserveNonDead: Boolean) {
        when (event) {
            is CheckerEvent.Stage -> {
                _uiState.update { state ->
                    val newCompleted = if (preserveNonDead) state.completed
                    else maxOf(state.completed, event.completed)
                    state.copy(stageText = event.message, completed = newCompleted)
                }
            }
            is CheckerEvent.Raw -> {
                _uiState.update { state ->
                    if (state.rawLogs.size >= 2000) state
                    else state.copy(rawLogs = state.rawLogs + event.line)
                }
            }
            is CheckerEvent.Record -> {
                resultsByIdx[event.record.idx] = event.record
                val snap = resultsByIdx.values.toList()
                _uiState.update { state ->
                    val newCompleted = if (preserveNonDead) snap.size
                    else maxOf(state.completed, event.completed)
                    recomputeState(
                        state.copy(results = snap, completed = newCompleted),
                        isFinal = false
                    )
                }
            }
            is CheckerEvent.UserProfile -> {
                _uiState.update { state ->
                    recomputeState(state.copy(targetProfile = event.profile), isFinal = false)
                }
            }
            is CheckerEvent.Error -> {
                _uiState.update { it.copy(stageText = "Lỗi: ${event.message}") }
                showToast(event.message, true)
            }
            is CheckerEvent.Done -> {
                activeEngine = null
                val sorted = resultsByIdx.values.sortedBy { it.idx }
                _uiState.update { state ->
                    val after = recomputeState(
                        state.copy(isRunning = false, results = sorted),
                        isFinal = true
                    )
                    val stText = when {
                        event.stopped -> "Đã dừng theo yêu cầu."
                        after.stageText.startsWith("Lỗi:") -> after.stageText
                        else -> {
                            val c = after.stats
                            "Hoàn tất — Hợp lệ: ${c.valid} (Gốc: ${c.validRoot} | Reply: ${c.validReply}) | " +
                                "Quá hạn: ${c.invalid} | User khác: ${c.skippedUser} | Chết: ${c.dead}"
                        }
                    }
                    after.copy(stageText = stText)
                }
            }
        }
    }

    private fun recomputeState(state: MainUiState, isFinal: Boolean): MainUiState {
        val computedProf = TikTokTextUtils.computeTargetUserProfile(
            records = state.results,
            manualTargetKw = state.manualTargetKw,
            onlyTargetUser = state.onlyTargetUser,
            isFinal = isFinal
        )
        val activeProf = if (computedProf != null || state.manualTargetKw.isNotEmpty() || !state.onlyTargetUser) {
            computedProf
        } else {
            state.targetProfile
        }

        val adjustedResults = state.results.map { r ->
            if (r.rawStatus == CommentStatus.DEAD) {
                if (r.status == CommentStatus.DEAD) r else r.copy(status = CommentStatus.DEAD)
            } else if ((!state.onlyTargetUser && state.manualTargetKw.isEmpty()) ||
                activeProf == null || !activeProf.confident
            ) {
                if (r.status == r.rawStatus) r else r.copy(status = r.rawStatus)
            } else {
                val targetStatus = if (TikTokTextUtils.matchesTargetProfile(r, activeProf)) {
                    r.rawStatus
                } else {
                    CommentStatus.SKIPPED_USER
                }
                if (r.status == targetStatus) r else r.copy(status = targetStatus)
            }
        }

        var valid = 0
        var validRoot = 0
        var validReply = 0
        var invalid = 0
        var skip = 0
        var dead = 0
        var fValid = 0
        var fPairs = 0
        var fInvalid = 0

        for (r in adjustedResults) {
            when (r.status) {
                CommentStatus.VALID -> {
                    valid++
                    if (r.isReply) validReply++ else validRoot++
                    if (matchesTypeFilter(r, state.activeType) &&
                        TikTokTextUtils.matchesDateFilter(r, state.filterDate, state.filterDay)
                    ) {
                        fValid++
                        if (TikTokTextUtils.formatPair(r).isNotEmpty()) fPairs++
                    }
                }
                CommentStatus.INVALID -> {
                    invalid++
                    if (matchesTypeFilter(r, state.activeType) &&
                        TikTokTextUtils.matchesDateFilter(r, state.filterDate, state.filterDay)
                    ) {
                        fInvalid++
                    }
                }
                CommentStatus.SKIPPED_USER -> skip++
                CommentStatus.DEAD -> dead++
            }
        }

        val inputCount = if (state.totalLinks > 0) state.totalLinks
        else TikTokTextUtils.extractLinksFromText(state.linksText).size

        return state.copy(
            results = adjustedResults,
            targetProfile = activeProf,
            stats = CheckerStats(
                inputCount = inputCount,
                valid = valid,
                validRoot = validRoot,
                validReply = validReply,
                invalid = invalid,
                skippedUser = skip,
                dead = dead,
                filteredValid = fValid,
                filteredPairs = fPairs,
                filteredInvalid = fInvalid
            )
        )
    }

    fun matchesTypeFilter(r: CommentRecord, activeType: CommentTypeFilter): Boolean {
        if (r.status == CommentStatus.DEAD) return true
        return when (activeType) {
            CommentTypeFilter.ALL -> true
            CommentTypeFilter.ROOT -> !r.isReply
            CommentTypeFilter.REPLY -> r.isReply
        }
    }

    fun getExportLines(status: CommentStatus): List<String> {
        val s = _uiState.value
        val ordered = s.results
            .filter {
                it.status == status && (status == CommentStatus.DEAD ||
                    (matchesTypeFilter(it, s.activeType) &&
                        TikTokTextUtils.matchesDateFilter(it, s.filterDate, s.filterDay)))
            }
            .sortedBy { it.idx }

        return ordered.map { r ->
            val cols = mutableListOf(r.url)
            if (status != CommentStatus.DEAD && s.copyTag) {
                cols.add(if (r.isReply) "Reply" else "Cmt gốc")
            }
            if (status != CommentStatus.DEAD && s.copyPair) {
                val p = TikTokTextUtils.formatPair(r)
                if (p.isNotEmpty()) cols.add(p)
            }
            if (status != CommentStatus.DEAD && s.copyTime && r.timeSummary.isNotEmpty()) {
                cols.add(r.timeSummary)
            }
            cols.joinToString("\t")
        }
    }

    fun getPairExportLines(): List<String> {
        val s = _uiState.value
        return s.results
            .filter {
                it.status == CommentStatus.VALID &&
                    matchesTypeFilter(it, s.activeType) &&
                    TikTokTextUtils.matchesDateFilter(it, s.filterDate, s.filterDay)
            }
            .sortedBy { it.idx }
            .map { TikTokTextUtils.formatPair(it) }
            .filter { it.isNotEmpty() }
    }

    override fun onCleared() {
        activeEngine?.stop()
        activeJob?.cancel()
        super.onCleared()
    }
}
