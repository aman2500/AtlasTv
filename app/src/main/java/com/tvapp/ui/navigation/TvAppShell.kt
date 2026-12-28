package com.tvapp.ui.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.tvapp.ui.theme.TvColors

enum class TvDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    SPORTS("Sports", Icons.Rounded.SportsSoccer),
    LIVE("Live TV", Icons.Rounded.LiveTv),
    MOVIES("Movies", Icons.Rounded.Movie),
    SERIES("Series", Icons.Rounded.Tv),
    SETTINGS("Settings", Icons.Rounded.Settings)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvAppShell(
    selected: TvDestination,
    onSelect: (TvDestination) -> Unit,
    sidebarSelectedFocusRequester: FocusRequester = remember { FocusRequester() },
    contentFocusRequester: FocusRequester = remember { FocusRequester() },
    content: @Composable () -> Unit
) {
    val destinations = TvDestination.entries
    val itemRequesters = remember { destinations.associateWith { FocusRequester() } }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Background)
    ) {
        // Slim high-density left navigation rail — D-pad UP/DOWN wraps around top <-> bottom
        Column(
            modifier = Modifier
                .width(152.dp)
                .fillMaxHeight()
                .background(TvColors.Surface)
                .border(BorderStroke(1.dp, TvColors.Border))
                .padding(horizontal = 10.dp, vertical = 14.dp)
                .focusGroup(),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(TvColors.Accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LiveTv,
                        contentDescription = null,
                        tint = TvColors.Background,
                        modifier = Modifier.size(15.dp)
                    )
                }
                Text(
                    text = "AtlasTV",
                    color = TvColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(Modifier.height(6.dp))

            destinations.forEachIndexed { idx, dest ->
                val isSelected = dest == selected
                var itemFocused by remember { mutableStateOf(false) }
                val ownRequester = itemRequesters.getValue(dest)
                val upTarget = itemRequesters.getValue(destinations[(idx - 1 + destinations.size) % destinations.size])
                val downTarget = itemRequesters.getValue(destinations[(idx + 1) % destinations.size])
                Surface(
                    onClick = { onSelect(dest) },
                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = if (isSelected) TvColors.SurfaceElevated else TvColors.Surface,
                        contentColor = if (isSelected) TvColors.TextPrimary else TvColors.TextSecondary,
                        focusedContainerColor = Color.White,
                        focusedContentColor = TvColors.Background
                    ),
                    border = ClickableSurfaceDefaults.border(
                        border = Border(BorderStroke(1.dp, if (isSelected) TvColors.Accent.copy(alpha = 0.7f) else Color.Transparent)),
                        focusedBorder = Border(BorderStroke(2.5.dp, TvColors.Accent))
                    ),
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(ownRequester)
                        .then(if (isSelected) Modifier.focusRequester(sidebarSelectedFocusRequester) else Modifier)
                        .focusProperties {
                            up = upTarget
                            down = downTarget
                            left = FocusRequester.Cancel
                        }
                        .onFocusChanged { itemFocused = it.isFocused || it.hasFocus }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isSelected && !itemFocused) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(18.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(TvColors.Accent)
                            )
                        }
                        Icon(
                            imageVector = dest.icon,
                            contentDescription = dest.label,
                            tint = when {
                                itemFocused -> TvColors.Background
                                isSelected -> TvColors.Accent
                                else -> TvColors.TextSecondary
                            },
                            modifier = Modifier.size(17.dp)
                        )
                        Text(
                            text = dest.label,
                            color = when {
                                itemFocused -> TvColors.Background
                                isSelected -> TvColors.TextPrimary
                                else -> TvColors.TextSecondary
                            },
                            fontSize = 13.5.sp,
                            fontWeight = if (isSelected || itemFocused) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .focusRequester(contentFocusRequester)
                .focusGroup()
        ) {
            content()
        }
    }
}
