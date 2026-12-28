package com.tvapp.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.delay

/**
 * In-window confirmation overlay shown on the final Back press from Home.
 * Defaults focus to "Stay in AtlasTV" so accidental double-clicks keep the user in the app.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ExitConfirmDialog(
    onStay: () -> Unit,
    onConfirmExit: () -> Unit
) {
    val stayFocusRequester = remember { FocusRequester() }
    val exitFocusRequester = remember { FocusRequester() }

    BackHandler(enabled = true) { onStay() }

    LaunchedEffect(Unit) {
        delay(30L)
        runCatching { stayFocusRequester.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.78f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface)
                .border(1.dp, TvColors.Border, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Exit AtlasTV?",
                color = TvColors.TextPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Are you sure you want to return to Google TV Home?",
                color = TvColors.TextSecondary,
                fontSize = 13.5.sp
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                TvPrimaryButton(
                    text = "Stay in AtlasTV",
                    onClick = onStay,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(stayFocusRequester)
                        .focusProperties { right = exitFocusRequester }
                )
                TvSecondaryButton(
                    text = "Exit to Home",
                    textColor = TvColors.LiveRed,
                    onClick = onConfirmExit,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(exitFocusRequester)
                        .focusProperties { left = stayFocusRequester }
                )
            }
        }
    }
}
