package com.tvapp.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.tvapp.domain.GroupedMediaSearchHit
import com.tvapp.domain.MediaVariantItem
import com.tvapp.domain.SearchVariantGrouper
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.delay

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MediaVariantPickerDialog(
    group: GroupedMediaSearchHit,
    onSelect: (MediaVariantItem) -> Unit,
    onDismiss: () -> Unit
) {
    val firstFocusRequester = remember { FocusRequester() }
    BackHandler(enabled = true) { onDismiss() }
    LaunchedEffect(group.primary.id) {
        delay(35L)
        runCatching { firstFocusRequester.requestFocus() }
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
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface)
                .border(1.dp, TvColors.Border, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = group.primaryInfo.displayTitle,
                color = TvColors.TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "Select language & quality (OK plays top choice)",
                color = TvColors.TextSecondary,
                fontSize = 12.sp
            )
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.height((group.variants.size.coerceAtMost(6) * 52).dp)
            ) {
                items(group.variants.size, key = { idx -> group.variants[idx].item.id }) { idx ->
                    val variant = group.variants[idx]
                    val isTop = idx == 0
                    var hasFocus by remember { mutableStateOf(false) }
                    Surface(
                        onClick = { onSelect(variant) },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = if (isTop) TvColors.SurfaceElevated else TvColors.Background,
                            contentColor = TvColors.TextPrimary,
                            focusedContainerColor = Color.White,
                            focusedContentColor = TvColors.Background
                        ),
                        border = ClickableSurfaceDefaults.border(
                            border = Border(BorderStroke(1.dp, if (isTop) TvColors.Accent.copy(alpha = 0.7f) else TvColors.Border)),
                            focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .then(if (isTop) Modifier.focusRequester(firstFocusRequester) else Modifier)
                            .onFocusChanged { hasFocus = it.isFocused || it.hasFocus }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = SearchVariantGrouper.optionLabel(variant),
                                    color = if (hasFocus) TvColors.Background else TvColors.TextPrimary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = variant.item.name,
                                    color = if (hasFocus) Color(0xFF334155) else TvColors.TextMuted,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (isTop) {
                                Text(
                                    text = "Best Match",
                                    color = if (hasFocus) Color(0xFF0369A1) else TvColors.PinGold,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TvSecondaryButton(text = "Cancel", onClick = onDismiss)
            }
        }
    }
}
