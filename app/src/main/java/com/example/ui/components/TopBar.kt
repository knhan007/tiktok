package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.TargetUserProfile
import com.example.ui.theme.AppColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TopBar(
    isRunning: Boolean,
    onlyTargetUser: Boolean,
    targetProfile: TargetUserProfile?,
    modifier: Modifier = Modifier
) {
    val dotColor by animateColorAsState(
        targetValue = if (isRunning) AppColors.Amber else AppColors.Green,
        label = "statusDotColor"
    )
    val isLocked = targetProfile != null && targetProfile.confident
    val badgeText = when {
        isLocked -> {
            val modeTag = if (targetProfile!!.mode == "manual") "Khóa tay" else "Đã nhận diện"
            "User mục tiêu ($modeTag): ${targetProfile.display}"
        }
        onlyTargetUser -> {
            if (isRunning) stringResource(R.string.user_badge_detecting)
            else stringResource(R.string.user_badge_auto)
        }
        else -> stringResource(R.string.user_badge_comment_id_mode)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.Bg.copy(alpha = 0.94f))
            .windowInsetsPadding(WindowInsets.statusBars)
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .shadow(elevation = 6.dp, shape = CircleShape, ambientColor = dotColor, spotColor = dotColor)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.brand_title),
                    color = AppColors.Text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.3.sp
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.brand_version),
                    color = AppColors.Cyan,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(AppColors.Surface)
                    .border(
                        width = 1.dp,
                        color = if (isLocked) AppColors.GreenBorder else AppColors.Border,
                        shape = RoundedCornerShape(999.dp)
                    )
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = badgeText,
                    color = if (isLocked) AppColors.Green else AppColors.Purple,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        HorizontalDivider(
            color = AppColors.Border,
            thickness = 1.dp,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
