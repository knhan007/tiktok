package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.TikTokTextUtils
import com.example.model.CommentRecord
import com.example.model.CommentStatus
import com.example.model.CommentTypeFilter
import com.example.model.MainUiState
import com.example.model.ResultFilter
import com.example.ui.theme.AppColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ResultsHeaderCard(
    state: MainUiState,
    onSelectFilter: (ResultFilter) -> Unit,
    onSelectType: (CommentTypeFilter) -> Unit,
    onShowCmtChange: (Boolean) -> Unit,
    onCopyPairChange: (Boolean) -> Unit,
    onCopyTimeChange: (Boolean) -> Unit,
    onCopyTagChange: (Boolean) -> Unit,
    onFilterDayChange: (String) -> Unit,
    onFilterDateChange: (String) -> Unit,
    onClearDate: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showDatePicker by remember { mutableStateOf(false) }

    if (showDatePicker) {
        val initialMillis = remember(state.filterDate) {
            if (state.filterDate.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$"))) {
                runCatching {
                    val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                        timeZone = TimeZone.getTimeZone("UTC")
                    }
                    sdf.parse(state.filterDate)?.time
                }.getOrNull()
            } else null
        }
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            colors = DatePickerDefaults.colors(containerColor = AppColors.Surface),
            confirmButton = {
                TextButton(onClick = {
                    val ms = datePickerState.selectedDateMillis
                    if (ms != null) {
                        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("UTC")
                        }
                        onFilterDateChange(sdf.format(Date(ms)))
                    }
                    showDatePicker = false
                }) {
                    Text("Chọn", color = AppColors.Green, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Hủy", color = AppColors.Muted)
                }
            }
        ) {
            DatePicker(
                state = datePickerState,
                colors = DatePickerDefaults.colors(
                    containerColor = AppColors.Surface,
                    titleContentColor = AppColors.Text,
                    headlineContentColor = AppColors.Text,
                    weekdayContentColor = AppColors.Muted,
                    dayContentColor = AppColors.Text,
                    selectedDayContainerColor = AppColors.Blue,
                    selectedDayContentColor = Color.White,
                    todayContentColor = AppColors.Green,
                    todayDateBorderColor = AppColors.Green
                )
            )
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Filter chips
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ResultFilter.entries.forEach { filter ->
                val active = state.activeFilter == filter
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .clickable { onSelectFilter(filter) }
                        .testTag("filter_chip_${filter.name.lowercase(Locale.ROOT)}"),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (active) AppColors.ActiveChipBg else AppColors.Surface2)
                            .border(
                                1.dp,
                                if (active) AppColors.Blue else AppColors.Border,
                                RoundedCornerShape(999.dp)
                            )
                            .padding(horizontal = 13.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = filter.label,
                            color = if (active) Color.White else AppColors.Muted,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Comment type dropdown + toggles
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            CommentTypeDropdown(
                selected = state.activeType,
                onSelect = onSelectType
            )
            InlineCheckLabel(
                label = stringResource(R.string.label_show_cmt),
                checked = state.showCmt,
                labelColor = AppColors.Text,
                onCheckedChange = onShowCmtChange,
                testTag = "chk_show_cmt"
            )
            InlineCheckLabel(
                label = stringResource(R.string.label_copy_pair),
                checked = state.copyPair,
                labelColor = AppColors.Green,
                onCheckedChange = onCopyPairChange,
                testTag = "chk_copy_pair"
            )
            InlineCheckLabel(
                label = stringResource(R.string.label_copy_time),
                checked = state.copyTime,
                labelColor = AppColors.Text,
                onCheckedChange = onCopyTimeChange,
                testTag = "chk_copy_time"
            )
            InlineCheckLabel(
                label = stringResource(R.string.label_copy_tag),
                checked = state.copyTag,
                labelColor = AppColors.Pink,
                onCheckedChange = onCopyTagChange,
                testTag = "chk_copy_tag"
            )
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Date filter row
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.Bg)
                .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.CalendarToday,
                    contentDescription = null,
                    tint = AppColors.Cyan,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(modifier = Modifier.width(5.dp))
                Text(
                    text = stringResource(R.string.label_date_filter),
                    color = AppColors.Cyan,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Numeric day box
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(AppColors.Surface)
                    .border(1.dp, AppColors.Border, RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (state.filterDay.isEmpty()) {
                    Text(
                        text = stringResource(R.string.hint_filter_day),
                        color = AppColors.Muted.copy(alpha = 0.7f),
                        fontSize = 11.5.sp,
                        maxLines = 1
                    )
                }
                BasicTextField(
                    value = state.filterDay,
                    onValueChange = onFilterDayChange,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    textStyle = TextStyle(color = AppColors.Text, fontSize = 12.5.sp),
                    cursorBrush = SolidColor(AppColors.Blue),
                    modifier = Modifier.fillMaxWidth().testTag("filter_day_input")
                )
            }

            // Date picker trigger
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable { showDatePicker = true }
                    .testTag("pick_date_button"),
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.Surface)
                        .border(1.dp, AppColors.Border, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = formatIsoToVn(state.filterDate).ifEmpty { stringResource(R.string.action_pick_date) },
                        color = if (state.filterDate.isNotEmpty()) AppColors.Text else AppColors.Muted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            // Clear date button
            CompactActionButton(
                text = stringResource(R.string.action_clear_date),
                bgColor = AppColors.Surface2,
                borderColor = AppColors.Border,
                enabled = true,
                onClick = onClearDate,
                testTag = "clear_date_button",
                icon = {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.cd_clear_date),
                        modifier = Modifier.size(13.dp),
                        tint = AppColors.Text
                    )
                }
            )
        }
    }
}

@Composable
private fun CommentTypeDropdown(
    selected: CommentTypeFilter,
    onSelect: (CommentTypeFilter) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clickable { expanded = true }
                .testTag("cmt_type_dropdown"),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.Bg)
                    .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = selected.label,
                    color = AppColors.Text,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = AppColors.Muted, modifier = Modifier.size(18.dp))
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(AppColors.Surface2)
        ) {
            CommentTypeFilter.entries.forEach { t ->
                DropdownMenuItem(
                    text = { Text(t.label, color = AppColors.Text) },
                    onClick = {
                        onSelect(t)
                        expanded = false
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultCard(
    record: CommentRecord,
    showCmt: Boolean,
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val accentColor = when (record.status) {
        CommentStatus.VALID -> AppColors.Green
        CommentStatus.INVALID -> AppColors.Amber
        else -> AppColors.Red
    }
    val timeColor = when (record.status) {
        CommentStatus.VALID -> AppColors.GreenTime
        CommentStatus.INVALID -> AppColors.AmberText
        else -> AppColors.Muted
    }
    val timeText = record.timeSummary.ifEmpty { record.reason }
    val userName = TikTokTextUtils.cleanSingleLine(record.userName)
    val content = TikTokTextUtils.cleanSingleLine(record.content)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Bg)
            .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
    ) {
        Box(
            modifier = Modifier
                .width(4.dp)
                .fillMaxHeight()
                .background(accentColor)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                when (record.status) {
                    CommentStatus.VALID -> StatusBadge("✓ HỢP LỆ", AppColors.GreenSoftBg, AppColors.Green)
                    CommentStatus.INVALID -> StatusBadge("⚠ QUÁ HẠN", AppColors.AmberSoftBg, AppColors.AmberText)
                    else -> StatusBadge("✕ DEAD", AppColors.RedSoftBg, AppColors.Red)
                }
                if (record.status != CommentStatus.DEAD) {
                    if (record.isReply) StatusBadge("REPLY", AppColors.PinkSoftBg, AppColors.Pink)
                    else StatusBadge("CMT GỐC", AppColors.BlueSoftBg, AppColors.Blue)
                }
                if (record.cmtDateVn.isNotEmpty()) {
                    StatusBadge("📅 ${record.cmtDateVn}", AppColors.Surface2, AppColors.Muted, bold = false)
                }
                if (record.source.isNotEmpty()) {
                    StatusBadge(record.source, AppColors.Surface2, AppColors.Muted, bold = false)
                }
            }

            Text(
                text = record.url,
                color = AppColors.LinkBlue,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenUrl(record.url) }
                    .padding(vertical = 2.dp)
            )

            if (timeText.isNotEmpty()) {
                Text(
                    text = timeText,
                    color = timeColor,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp
                )
            }

            if (record.status != CommentStatus.DEAD && (userName.isNotEmpty() || (showCmt && content.isNotEmpty()))) {
                val annotated = buildAnnotatedString {
                    withStyle(SpanStyle(color = AppColors.Purple, fontWeight = FontWeight.Bold)) {
                        append(if (userName.isNotEmpty()) "@$userName" else "User ẩn")
                    }
                    if (showCmt && content.isNotEmpty()) {
                        withStyle(SpanStyle(color = AppColors.Cyan)) {
                            append(": $content")
                        }
                    }
                }
                Text(text = annotated, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    bgColor: Color,
    textColor: Color,
    bold: Boolean = true
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bgColor)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = if (bold) FontWeight.ExtraBold else FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RawLogConsole(
    logs: List<String>,
    modifier: Modifier = Modifier
) {
    val text = remember(logs.size) {
        if (logs.isEmpty()) null else logs.joinToString("\n")
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Bg)
            .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
            .padding(10.dp)
    ) {
        Text(
            text = text ?: stringResource(R.string.raw_empty),
            color = AppColors.Cyan,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
fun EmptyResultsState(
    isRunning: Boolean,
    hasResults: Boolean,
    modifier: Modifier = Modifier
) {
    val msg = when {
        isRunning -> stringResource(R.string.empty_scanning)
        !hasResults -> stringResource(R.string.empty_initial)
        else -> stringResource(R.string.empty_filtered)
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = msg,
            color = AppColors.Muted,
            fontSize = 13.sp,
            textAlign = TextAlign.Center
        )
    }
}

private fun formatIsoToVn(iso: String): String {
    if (!iso.matches(Regex("^\\d{4}-\\d{2}-\\d{2}$"))) return ""
    val parts = iso.split("-")
    return "${parts[2]}/${parts[1]}/${parts[0]}"
}
