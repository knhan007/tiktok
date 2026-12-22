package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.CheckerStats
import com.example.ui.theme.AppColors

private data class StatPillData(
    val label: String,
    val value: String,
    val valueColor: Color
)

@Composable
fun StatsGrid(
    stats: CheckerStats,
    completed: Int,
    totalLinks: Int,
    modifier: Modifier = Modifier
) {
    val pills = listOf(
        StatPillData(stringResource(R.string.stat_total), stats.inputCount.toString(), AppColors.BlueStat),
        StatPillData(stringResource(R.string.stat_valid), stats.valid.toString(), AppColors.Green),
        StatPillData(stringResource(R.string.stat_root), stats.validRoot.toString(), AppColors.Blue),
        StatPillData(stringResource(R.string.stat_reply), stats.validReply.toString(), AppColors.Pink),
        StatPillData(stringResource(R.string.stat_invalid), stats.invalid.toString(), AppColors.Amber),
        StatPillData(stringResource(R.string.stat_skip), stats.skippedUser.toString(), AppColors.SkipGray),
        StatPillData(stringResource(R.string.stat_dead), stats.dead.toString(), AppColors.Red),
        StatPillData(stringResource(R.string.stat_progress), "$completed/$totalLinks", AppColors.ProgGray)
    )

    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 700.dp) 8 else 4
        val rows = pills.chunked(columns)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            rows.forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowItems.forEach { pill ->
                        StatPill(
                            data = pill,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPill(
    data: StatPillData,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
            .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = data.label,
            color = AppColors.Muted,
            fontSize = 10.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = data.value,
            color = data.valueColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            lineHeight = 18.sp,
            maxLines = 1
        )
    }
}

@Composable
fun ProgressCard(
    stageText: String,
    completed: Int,
    totalLinks: Int,
    modifier: Modifier = Modifier
) {
    val targetFraction = if (totalLinks > 0) (completed.toFloat() / totalLinks.toFloat()).coerceIn(0f, 1f) else 0f
    val progress by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 200),
        label = "scanProgress"
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.Surface)
            .border(1.dp, AppColors.Border, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(
            text = stageText,
            color = AppColors.Muted,
            fontSize = 12.sp,
            lineHeight = 16.sp
        )
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(AppColors.Bg)
        ) {
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(AppColors.GreenBtn, AppColors.Blue)
                            )
                        )
                )
            }
        }
    }
}
