package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.CheckerStats
import com.example.ui.theme.AppColors

@Composable
fun BottomActionBar(
    stats: CheckerStats,
    onCopyValid: () -> Unit,
    onCopyPairs: () -> Unit,
    onCopyInvalid: () -> Unit,
    onCopyDead: () -> Unit,
    onExportTxt: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.Surface.copy(alpha = 0.96f))
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        HorizontalDivider(
            color = AppColors.Border,
            thickness = 1.dp,
            modifier = Modifier.align(Alignment.TopCenter)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BottomBarBtn(
                text = stringResource(R.string.bottom_copy_valid, stats.filteredValid),
                bgColor = AppColors.GreenBtn,
                borderColor = AppColors.GreenBtn,
                onClick = onCopyValid,
                testTag = "copy_valid_button"
            )
            BottomBarBtn(
                text = stringResource(R.string.bottom_copy_pairs, stats.filteredPairs),
                bgColor = AppColors.BlueBtn,
                borderColor = AppColors.BlueBtn,
                onClick = onCopyPairs,
                testTag = "copy_pairs_button"
            )
            BottomBarBtn(
                text = stringResource(R.string.bottom_copy_invalid, stats.filteredInvalid),
                bgColor = AppColors.AmberBtn,
                borderColor = AppColors.AmberBtn,
                onClick = onCopyInvalid,
                testTag = "copy_invalid_button"
            )
            BottomBarBtn(
                text = stringResource(R.string.bottom_copy_dead, stats.dead),
                bgColor = AppColors.RedBtn,
                borderColor = AppColors.RedBtn,
                onClick = onCopyDead,
                testTag = "copy_dead_button"
            )
            BottomBarBtn(
                text = stringResource(R.string.bottom_export_txt),
                bgColor = AppColors.Surface2,
                borderColor = AppColors.Border,
                onClick = onExportTxt,
                testTag = "export_txt_button"
            )
        }
    }
}

@Composable
private fun BottomBarBtn(
    text: String,
    bgColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
