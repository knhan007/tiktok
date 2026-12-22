package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.engine.TikTokTextUtils
import com.example.model.CommentStatus
import com.example.model.ResultFilter
import com.example.ui.CheckerViewModel
import com.example.ui.components.BottomActionBar
import com.example.ui.components.EmptyResultsState
import com.example.ui.components.InputCard
import com.example.ui.components.ProgressCard
import com.example.ui.components.RawLogConsole
import com.example.ui.components.ResultCard
import com.example.ui.components.ResultsHeaderCard
import com.example.ui.components.SettingsAccordionCard
import com.example.ui.components.StatsGrid
import com.example.ui.components.TopBar
import com.example.ui.theme.AppColors
import com.example.ui.theme.TTCheckerTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            TTCheckerTheme {
                TTCheckerApp()
            }
        }
    }
}

@Composable
private fun TTCheckerApp(vm: CheckerViewModel = viewModel()) {
    val state by vm.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pendingExportText by remember { mutableStateOf("") }
    val saveTxtLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri: Uri? ->
        if (uri != null && pendingExportText.isNotEmpty()) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(pendingExportText.toByteArray(Charsets.UTF_8))
                }
                true
            }.getOrDefault(false)
            if (ok) vm.showToast("Đã lưu tiktok_cmt_hop_le.txt")
            else vm.showToast("Không thể lưu file", true)
        }
        pendingExportText = ""
    }

    val filteredResults = remember(
        state.results,
        state.activeFilter,
        state.activeType,
        state.filterDate,
        state.filterDay
    ) {
        state.results.filter { r ->
            if (r.status == CommentStatus.SKIPPED_USER) return@filter false
            if (!vm.matchesTypeFilter(r, state.activeType)) return@filter false
            if (!TikTokTextUtils.matchesDateFilter(r, state.filterDate, state.filterDay)) return@filter false
            when (state.activeFilter) {
                ResultFilter.ALL -> true
                ResultFilter.VALID -> r.status == CommentStatus.VALID
                ResultFilter.INVALID -> r.status == CommentStatus.INVALID
                ResultFilter.DEAD -> r.status == CommentStatus.DEAD
                ResultFilter.RAW -> false
            }
        }
    }

    LaunchedEffect(state.toast?.id) {
        val toast = state.toast ?: return@LaunchedEffect
        delay(2000)
        vm.clearToast(toast.id)
    }

    fun copyToClipboard(lines: List<String>, okMessage: String) {
        if (lines.isEmpty()) {
            vm.showToast("Không có dữ liệu để copy", true)
            return
        }
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("TT Checker", lines.joinToString("\n")))
        vm.showToast(okMessage)
    }

    fun pasteFromClipboard() {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
        vm.appendPastedLinks(txt)
    }

    fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            vm.showToast("Không mở được liên kết", true)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(AppColors.Bg)) {
        Scaffold(
            modifier = Modifier.fillMaxSize().imePadding(),
            containerColor = AppColors.Bg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopBar(
                    isRunning = state.isRunning,
                    onlyTargetUser = state.onlyTargetUser,
                    targetProfile = state.targetProfile
                )
            },
            bottomBar = {
                BottomActionBar(
                    stats = state.stats,
                    onCopyValid = {
                        val lines = vm.getExportLines(CommentStatus.VALID)
                        copyToClipboard(lines, "Đã copy ${lines.size} link hợp lệ")
                    },
                    onCopyPairs = {
                        val lines = vm.getPairExportLines()
                        copyToClipboard(lines, "Đã copy ${lines.size} @Tên: ND")
                    },
                    onCopyInvalid = {
                        val lines = vm.getExportLines(CommentStatus.INVALID)
                        copyToClipboard(lines, "Đã copy ${lines.size} link quá hạn")
                    },
                    onCopyDead = {
                        val lines = vm.getExportLines(CommentStatus.DEAD)
                        copyToClipboard(lines, "Đã copy ${lines.size} link chết")
                    },
                    onExportTxt = {
                        val lines = vm.getExportLines(CommentStatus.VALID)
                        if (lines.isEmpty()) {
                            vm.showToast("Chưa có link hợp lệ để lưu", true)
                        } else {
                            pendingExportText = lines.joinToString("\n")
                            saveTxtLauncher.launch("tiktok_cmt_hop_le.txt")
                        }
                    }
                )
            }
        ) { innerPadding ->
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                val isWide = maxWidth >= 820.dp

                if (isWide) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatsGrid(
                            stats = state.stats,
                            completed = state.completed,
                            totalLinks = state.totalLinks
                        )
                        ProgressCard(
                            stageText = state.stageText,
                            completed = state.completed,
                            totalLinks = state.totalLinks
                        )
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            LazyColumn(
                                modifier = Modifier.weight(0.4f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(bottom = 16.dp)
                            ) {
                                item(key = "input") {
                                    InputCard(
                                        linksText = state.linksText,
                                        isRunning = state.isRunning,
                                        deadCount = state.stats.dead,
                                        onLinksChange = vm::updateLinksText,
                                        onPaste = ::pasteFromClipboard,
                                        onClear = vm::clearAll,
                                        onStart = vm::startCheck,
                                        onRetryDead = vm::retryDead,
                                        onStop = vm::stopCheck
                                    )
                                }
                                item(key = "settings") {
                                    SettingsAccordionCard(
                                        state = state,
                                        onToggle = vm::toggleSettings,
                                        onHoursChange = vm::updateHoursText,
                                        onDepthChange = vm::updateScanDepth,
                                        onBatchChange = vm::updateBatchSize,
                                        onWorkersChange = vm::updateWorkers,
                                        onOnlyUserChange = vm::updateOnlyTargetUser,
                                        onAutoRetryChange = vm::updateAutoRetry,
                                        onKwNickChange = vm::updateKwNick,
                                        onKwCmtChange = vm::updateKwCmt,
                                        onProxyChange = vm::updateProxy,
                                        onCookieChange = vm::updateCookieInput,
                                        onSelectProfile = vm::selectCookieProfile,
                                        onSaveProfile = vm::saveCookieProfile,
                                        onDeleteProfile = vm::deleteSelectedCookieProfile,
                                        onShowError = { vm.showToast(it, true) }
                                    )
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .weight(0.6f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AppColors.Surface)
                                    .border(1.dp, AppColors.Border, RoundedCornerShape(12.dp))
                                    .padding(12.dp)
                            ) {
                                LazyColumn(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    contentPadding = PaddingValues(bottom = 16.dp)
                                ) {
                                    item(key = "res_header") {
                                        ResultsHeaderCard(
                                            state = state,
                                            onSelectFilter = vm::setFilter,
                                            onSelectType = vm::setCommentType,
                                            onShowCmtChange = vm::updateShowCmt,
                                            onCopyPairChange = vm::updateCopyPair,
                                            onCopyTimeChange = vm::updateCopyTime,
                                            onCopyTagChange = vm::updateCopyTag,
                                            onFilterDayChange = vm::updateFilterDay,
                                            onFilterDateChange = vm::updateFilterDate,
                                            onClearDate = vm::clearDateFilter
                                        )
                                    }
                                    if (state.activeFilter == ResultFilter.RAW) {
                                        item(key = "raw_console") {
                                            RawLogConsole(logs = state.rawLogs)
                                        }
                                    } else if (filteredResults.isEmpty()) {
                                        item(key = "empty") {
                                            EmptyResultsState(
                                                isRunning = state.isRunning,
                                                hasResults = state.results.isNotEmpty()
                                            )
                                        }
                                    } else {
                                        items(
                                            items = filteredResults,
                                            key = { it.idx }
                                        ) { rec ->
                                            ResultCard(
                                                record = rec,
                                                showCmt = state.showCmt,
                                                onOpenUrl = ::openExternalUrl
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        item(key = "stats") {
                            StatsGrid(
                                stats = state.stats,
                                completed = state.completed,
                                totalLinks = state.totalLinks
                            )
                        }
                        item(key = "progress") {
                            ProgressCard(
                                stageText = state.stageText,
                                completed = state.completed,
                                totalLinks = state.totalLinks
                            )
                        }
                        item(key = "input") {
                            InputCard(
                                linksText = state.linksText,
                                isRunning = state.isRunning,
                                deadCount = state.stats.dead,
                                onLinksChange = vm::updateLinksText,
                                onPaste = ::pasteFromClipboard,
                                onClear = vm::clearAll,
                                onStart = vm::startCheck,
                                onRetryDead = vm::retryDead,
                                onStop = vm::stopCheck
                            )
                        }
                        item(key = "settings") {
                            SettingsAccordionCard(
                                state = state,
                                onToggle = vm::toggleSettings,
                                onHoursChange = vm::updateHoursText,
                                onDepthChange = vm::updateScanDepth,
                                onBatchChange = vm::updateBatchSize,
                                onWorkersChange = vm::updateWorkers,
                                onOnlyUserChange = vm::updateOnlyTargetUser,
                                onAutoRetryChange = vm::updateAutoRetry,
                                onKwNickChange = vm::updateKwNick,
                                onKwCmtChange = vm::updateKwCmt,
                                onProxyChange = vm::updateProxy,
                                onCookieChange = vm::updateCookieInput,
                                onSelectProfile = vm::selectCookieProfile,
                                onSaveProfile = vm::saveCookieProfile,
                                onDeleteProfile = vm::deleteSelectedCookieProfile,
                                onShowError = { vm.showToast(it, true) }
                            )
                        }
                        item(key = "results_header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(AppColors.Surface)
                                    .border(1.dp, AppColors.Border, RoundedCornerShape(12.dp))
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                ResultsHeaderCard(
                                    state = state,
                                    onSelectFilter = vm::setFilter,
                                    onSelectType = vm::setCommentType,
                                    onShowCmtChange = vm::updateShowCmt,
                                    onCopyPairChange = vm::updateCopyPair,
                                    onCopyTimeChange = vm::updateCopyTime,
                                    onCopyTagChange = vm::updateCopyTag,
                                    onFilterDayChange = vm::updateFilterDay,
                                    onFilterDateChange = vm::updateFilterDate,
                                    onClearDate = vm::clearDateFilter
                                )
                                if (state.activeFilter == ResultFilter.RAW) {
                                    RawLogConsole(logs = state.rawLogs)
                                } else if (filteredResults.isEmpty()) {
                                    EmptyResultsState(
                                        isRunning = state.isRunning,
                                        hasResults = state.results.isNotEmpty()
                                    )
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        filteredResults.forEach { rec ->
                                            ResultCard(
                                                record = rec,
                                                showCmt = state.showCmt,
                                                onOpenUrl = ::openExternalUrl
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        item(key = "bottom_spacer") {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }
            }
        }

        // Floating toast matching the original pill style
        AnimatedVisibility(
            visible = state.toast != null,
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 84.dp, start = 24.dp, end = 24.dp)
        ) {
            state.toast?.let { toast ->
                Box(
                    modifier = Modifier
                        .shadow(8.dp, RoundedCornerShape(999.dp))
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (toast.isError) AppColors.RedBtn else AppColors.ToastGreen)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = toast.text,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
