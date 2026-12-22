package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.engine.TikTokTextUtils
import com.example.model.CookieProfile
import com.example.model.MainUiState
import com.example.ui.theme.AppColors

@Composable
fun InputCard(
    linksText: String,
    isRunning: Boolean,
    deadCount: Int,
    onLinksChange: (String) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    onStart: () -> Unit,
    onRetryDead: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = stringResource(R.string.input_card_title),
                color = AppColors.Text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactActionButton(
                    text = stringResource(R.string.action_paste),
                    bgColor = AppColors.BlueBtn,
                    borderColor = AppColors.BlueBtn,
                    enabled = !isRunning,
                    onClick = onPaste,
                    testTag = "paste_button",
                    icon = { Icon(Icons.Filled.ContentPaste, contentDescription = null, modifier = Modifier.size(14.dp)) }
                )
                CompactActionButton(
                    text = stringResource(R.string.action_clear),
                    bgColor = AppColors.Surface2,
                    borderColor = AppColors.Border,
                    enabled = !isRunning,
                    onClick = onClear,
                    testTag = "clear_button"
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 128.dp, max = 220.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.Bg)
                .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            if (linksText.isEmpty()) {
                Text(
                    text = stringResource(R.string.input_placeholder),
                    color = AppColors.Muted.copy(alpha = 0.75f),
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 19.sp
                )
            }
            BasicTextField(
                value = linksText,
                onValueChange = onLinksChange,
                textStyle = TextStyle(
                    color = AppColors.Text,
                    fontSize = 12.5.sp,
                    fontFamily = FontFamily.Monospace,
                    lineHeight = 19.sp
                ),
                cursorBrush = SolidColor(AppColors.Blue),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 108.dp)
                    .testTag("links_input")
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val narrow = maxWidth < 360.dp
            if (narrow) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PrimaryActionBtn(
                            text = stringResource(R.string.action_check),
                            bgColor = AppColors.GreenBtn,
                            enabled = !isRunning,
                            onClick = onStart,
                            testTag = "start_check_button",
                            modifier = Modifier.weight(1.3f),
                            icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp)) }
                        )
                        PrimaryActionBtn(
                            text = stringResource(R.string.action_retry_dead),
                            bgColor = AppColors.OrangeBtn,
                            enabled = !isRunning && deadCount > 0,
                            onClick = onRetryDead,
                            testTag = "retry_dead_button",
                            modifier = Modifier.weight(1f),
                            icon = { Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    PrimaryActionBtn(
                        text = stringResource(R.string.action_stop),
                        bgColor = AppColors.RedBtn,
                        enabled = isRunning,
                        onClick = onStop,
                        testTag = "stop_check_button",
                        modifier = Modifier.fillMaxWidth(),
                        icon = { Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PrimaryActionBtn(
                        text = stringResource(R.string.action_check),
                        bgColor = AppColors.GreenBtn,
                        enabled = !isRunning,
                        onClick = onStart,
                        testTag = "start_check_button",
                        modifier = Modifier.weight(1.4f),
                        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    )
                    PrimaryActionBtn(
                        text = stringResource(R.string.action_retry_dead),
                        bgColor = AppColors.OrangeBtn,
                        enabled = !isRunning && deadCount > 0,
                        onClick = onRetryDead,
                        testTag = "retry_dead_button",
                        modifier = Modifier.weight(1.05f),
                        icon = { Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp)) }
                    )
                    PrimaryActionBtn(
                        text = stringResource(R.string.action_stop),
                        bgColor = AppColors.RedBtn,
                        enabled = isRunning,
                        onClick = onStop,
                        testTag = "stop_check_button",
                        modifier = Modifier.weight(0.95f),
                        icon = { Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(15.dp)) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsAccordionCard(
    state: MainUiState,
    onToggle: () -> Unit,
    onHoursChange: (String) -> Unit,
    onDepthChange: (Int) -> Unit,
    onBatchChange: (Int) -> Unit,
    onWorkersChange: (Int) -> Unit,
    onOnlyUserChange: (Boolean) -> Unit,
    onAutoRetryChange: (Boolean) -> Unit,
    onKwNickChange: (String) -> Unit,
    onKwCmtChange: (String) -> Unit,
    onProxyChange: (String) -> Unit,
    onCookieChange: (String) -> Unit,
    onSelectProfile: (Int) -> Unit,
    onSaveProfile: (String, String) -> Unit,
    onDeleteProfile: () -> Unit,
    onShowError: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    var showSaveDialog by remember { mutableStateOf(false) }
    var saveDialogName by remember { mutableStateOf("") }
    var showDeleteDialog by remember { mutableStateOf(false) }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            containerColor = AppColors.Surface,
            titleContentColor = AppColors.Text,
            textContentColor = AppColors.Muted,
            title = { Text("Lưu SessionID / Cookie", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = saveDialogName,
                    onValueChange = { saveDialogName = it },
                    label = { Text("Tên gợi nhớ") },
                    singleLine = true,
                    colors = darkFieldColors(),
                    modifier = Modifier.fillMaxWidth().testTag("cookie_profile_name_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveProfile(saveDialogName, state.cookieInput)
                        showSaveDialog = false
                    },
                    modifier = Modifier.testTag("confirm_save_cookie_button")
                ) {
                    Text(stringResource(R.string.action_save), color = AppColors.Green, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text("Hủy", color = AppColors.Muted)
                }
            }
        )
    }

    if (showDeleteDialog && state.selectedCookieProfileIndex in state.cookieProfiles.indices) {
        val targetName = state.cookieProfiles[state.selectedCookieProfileIndex].name
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            containerColor = AppColors.Surface,
            titleContentColor = AppColors.Text,
            textContentColor = AppColors.Muted,
            title = { Text("Xóa profile?", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = { Text("Xóa \"$targetName\" khỏi thiết bị?") },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteProfile()
                    showDeleteDialog = false
                }) {
                    Text(stringResource(R.string.action_delete), color = AppColors.Red, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text("Hủy", color = AppColors.Muted)
                }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 12.dp)
                .testTag("settings_toggle"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.Settings,
                    contentDescription = null,
                    tint = AppColors.Muted,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.settings_title),
                    color = AppColors.Text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Icon(
                imageVector = if (state.settingsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = stringResource(R.string.cd_toggle_settings),
                tint = AppColors.Muted,
                modifier = Modifier.size(20.dp)
            )
        }

        AnimatedVisibility(visible = state.settingsExpanded) {
            Column(modifier = Modifier.padding(bottom = 10.dp)) {
                HorizontalDivider(color = AppColors.Border, thickness = 1.dp)
                Spacer(modifier = Modifier.height(10.dp))

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val isWide = maxWidth >= 460.dp
                    if (isWide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            LabeledTextField(
                                label = stringResource(R.string.label_hours),
                                value = state.hoursText,
                                onValueChange = onHoursChange,
                                keyboardType = KeyboardType.Decimal,
                                modifier = Modifier.weight(1f),
                                testTag = "hours_input"
                            )
                            LabeledIntDropdown(
                                label = stringResource(R.string.label_depth),
                                selected = state.scanDepth,
                                options = listOf(50, 100, 150, 250),
                                onSelect = onDepthChange,
                                modifier = Modifier.weight(1f)
                            )
                            LabeledIntDropdown(
                                label = stringResource(R.string.label_batch),
                                selected = state.batchSize,
                                options = listOf(5, 10, 15, 25),
                                onSelect = onBatchChange,
                                modifier = Modifier.weight(1f)
                            )
                            LabeledIntDropdown(
                                label = stringResource(R.string.label_workers),
                                selected = state.workers,
                                options = listOf(1, 2, 3, 4),
                                onSelect = onWorkersChange,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LabeledTextField(
                                    label = stringResource(R.string.label_hours),
                                    value = state.hoursText,
                                    onValueChange = onHoursChange,
                                    keyboardType = KeyboardType.Decimal,
                                    modifier = Modifier.weight(1f),
                                    testTag = "hours_input"
                                )
                                LabeledIntDropdown(
                                    label = stringResource(R.string.label_depth),
                                    selected = state.scanDepth,
                                    options = listOf(50, 100, 150, 250),
                                    onSelect = onDepthChange,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                LabeledIntDropdown(
                                    label = stringResource(R.string.label_batch),
                                    selected = state.batchSize,
                                    options = listOf(5, 10, 15, 25),
                                    onSelect = onBatchChange,
                                    modifier = Modifier.weight(1f)
                                )
                                LabeledIntDropdown(
                                    label = stringResource(R.string.label_workers),
                                    selected = state.workers,
                                    options = listOf(1, 2, 3, 4),
                                    onSelect = onWorkersChange,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    InlineCheckLabel(
                        label = stringResource(R.string.label_only_user),
                        checked = state.onlyTargetUser,
                        labelColor = AppColors.Green,
                        onCheckedChange = onOnlyUserChange,
                        testTag = "chk_only_user"
                    )
                    InlineCheckLabel(
                        label = stringResource(R.string.label_auto_retry),
                        checked = state.autoRetry,
                        labelColor = AppColors.Cyan,
                        onCheckedChange = onAutoRetryChange,
                        testTag = "chk_auto_retry"
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabeledTextField(
                        label = stringResource(R.string.label_kw_nick),
                        value = state.kwNick,
                        onValueChange = onKwNickChange,
                        placeholder = stringResource(R.string.hint_kw_nick),
                        modifier = Modifier.weight(1f),
                        testTag = "kw_nick_input"
                    )
                    LabeledTextField(
                        label = stringResource(R.string.label_kw_cmt),
                        value = state.kwCmt,
                        onValueChange = onKwCmtChange,
                        placeholder = stringResource(R.string.hint_kw_cmt),
                        modifier = Modifier.weight(1f),
                        testTag = "kw_cmt_input"
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                LabeledTextField(
                    label = stringResource(R.string.label_proxy),
                    value = state.proxy,
                    onValueChange = onProxyChange,
                    placeholder = stringResource(R.string.hint_proxy),
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "proxy_input"
                )

                Spacer(modifier = Modifier.height(8.dp))

                LabeledTextField(
                    label = stringResource(R.string.label_cookie),
                    value = state.cookieInput,
                    onValueChange = onCookieChange,
                    placeholder = stringResource(R.string.hint_cookie),
                    modifier = Modifier.fillMaxWidth(),
                    testTag = "cookie_input"
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CookieProfileDropdown(
                        profiles = state.cookieProfiles,
                        selectedIndex = state.selectedCookieProfileIndex,
                        onSelect = onSelectProfile,
                        modifier = Modifier.weight(1f)
                    )
                    CompactActionButton(
                        text = stringResource(R.string.action_save),
                        bgColor = AppColors.GreenBtn,
                        borderColor = AppColors.GreenBtn,
                        enabled = true,
                        onClick = {
                            val cleaned = TikTokTextUtils.normalizeCookieInput(state.cookieInput)
                            if (cleaned.isEmpty()) {
                                onShowError("Ô SessionID đang trống")
                            } else {
                                onCookieChange(cleaned)
                                val uid = TikTokTextUtils.extractUidFromCookie(cleaned)
                                saveDialogName = if (uid.isNotEmpty()) "Acc $uid" else "Session #${state.cookieProfiles.size + 1}"
                                showSaveDialog = true
                            }
                        },
                        testTag = "save_cookie_button",
                        icon = { Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    CompactActionButton(
                        text = stringResource(R.string.action_delete),
                        bgColor = AppColors.RedBtn,
                        borderColor = AppColors.RedBtn,
                        enabled = state.selectedCookieProfileIndex in state.cookieProfiles.indices,
                        onClick = { showDeleteDialog = true },
                        testTag = "delete_cookie_button",
                        icon = { Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PrimaryActionBtn(
    text: String,
    bgColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = bgColor,
            contentColor = Color.White,
            disabledContainerColor = bgColor.copy(alpha = 0.4f),
            disabledContentColor = Color.White.copy(alpha = 0.55f)
        ),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
        modifier = modifier
            .heightIn(min = 48.dp)
            .testTag(testTag)
    ) {
        if (icon != null) {
            icon()
            Spacer(modifier = Modifier.width(4.dp))
        }
        Text(text = text, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun CompactActionButton(
    text: String,
    bgColor: Color,
    borderColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
    icon: (@Composable () -> Unit)? = null
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(if (enabled) bgColor else bgColor.copy(alpha = 0.4f))
                .border(1.dp, if (enabled) borderColor else borderColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                icon()
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = text,
                color = if (enabled) Color.White else Color.White.copy(alpha = 0.5f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun LabeledTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    testTag: String = ""
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            color = AppColors.Muted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.Bg)
                .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 10.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (value.isEmpty() && placeholder.isNotEmpty()) {
                Text(
                    text = placeholder,
                    color = AppColors.Muted.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                textStyle = TextStyle(color = AppColors.Text, fontSize = 13.sp),
                cursorBrush = SolidColor(AppColors.Blue),
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (testTag.isNotEmpty()) it.testTag(testTag) else it }
            )
        }
    }
}

@Composable
private fun LabeledIntDropdown(
    label: String,
    selected: Int,
    options: List<Int>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier = modifier) {
        Text(
            text = label,
            color = AppColors.Muted,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppColors.Bg)
                    .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                    .clickable { expanded = true }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(text = selected.toString(), color = AppColors.Text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = AppColors.Muted, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.background(AppColors.Surface2)
            ) {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = { Text(opt.toString(), color = AppColors.Text) },
                        onClick = {
                            onSelect(opt)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun CookieProfileDropdown(
    profiles: List<CookieProfile>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    val display = if (selectedIndex in profiles.indices) profiles[selectedIndex].name
    else stringResource(R.string.cookie_no_profile)

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(AppColors.Bg)
                .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
                .clickable { expanded = true }
                .padding(horizontal = 10.dp, vertical = 10.dp)
                .testTag("cookie_profile_dropdown"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = display,
                color = AppColors.Text,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = AppColors.Muted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(AppColors.Surface2)
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.cookie_no_profile), color = AppColors.Muted) },
                onClick = {
                    onSelect(-1)
                    expanded = false
                }
            )
            profiles.forEachIndexed { idx, p ->
                DropdownMenuItem(
                    text = { Text(p.name, color = AppColors.Text) },
                    onClick = {
                        onSelect(idx)
                        expanded = false
                    }
                )
            }
        }
    }
}

@Composable
fun InlineCheckLabel(
    label: String,
    checked: Boolean,
    labelColor: Color,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String = "",
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(end = 6.dp)
            .let { if (testTag.isNotEmpty()) it.testTag(testTag) else it },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(
                checkedColor = AppColors.Green,
                uncheckedColor = AppColors.Border,
                checkmarkColor = Color.Black
            ),
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            color = labelColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun darkFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = AppColors.Text,
    unfocusedTextColor = AppColors.Text,
    focusedBorderColor = AppColors.Blue,
    unfocusedBorderColor = AppColors.Border,
    focusedContainerColor = AppColors.Bg,
    unfocusedContainerColor = AppColors.Bg,
    focusedLabelColor = AppColors.Blue,
    unfocusedLabelColor = AppColors.Muted
)
