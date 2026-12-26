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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tvapp.ui.components.TvPrimaryButton
import com.tvapp.ui.components.TvSecondaryButton
import com.tvapp.data.local.PinCollectionEntity
import com.tvapp.data.local.PinEntityType
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.delay

data class PinTarget(
    val entityType: String,
    val entityId: String,
    val title: String,
    val subtitle: String = "",
    val imageUrl: String = "",
    val extraCategoryType: String = "",
    val cmd: String = "",
    val isCurrentlyPinned: Boolean = false,
    val collectionId: String? = null
)

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PinActionDialog(
    target: PinTarget,
    collections: List<PinCollectionEntity>,
    onDismiss: () -> Unit,
    onTogglePinHome: (PinTarget) -> Unit,
    onPinToCollection: (PinTarget, String) -> Unit,
    onCreateCollectionAndPin: (PinTarget, String) -> Unit,
    onMoveOrder: ((PinTarget, Int) -> Unit)? = null,
    onHideCategory: ((PinTarget) -> Unit)? = null
) {
    var newShelfName by remember { mutableStateOf("") }
    var showCreateInput by remember { mutableStateOf(false) }
    val primaryFocusRequester = remember { FocusRequester() }

    BackHandler(enabled = true) { onDismiss() }

    LaunchedEffect(Unit) {
        delay(30L)
        runCatching { primaryFocusRequester.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.75f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 380.dp, max = 480.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface)
                .border(1.dp, TvColors.Border, RoundedCornerShape(16.dp))
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = target.title,
                color = TvColors.TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = target.subtitle.ifBlank { target.entityType },
                color = TvColors.TextSecondary,
                fontSize = 13.sp
            )

            Spacer(modifier = Modifier.height(4.dp))

            TvPrimaryButton(
                text = if (target.isCurrentlyPinned) "Unpin from Home" else "Pin to Home",
                onClick = {
                    onTogglePinHome(target)
                    onDismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(primaryFocusRequester)
            )

            if (onMoveOrder != null && target.isCurrentlyPinned && target.collectionId != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TvSecondaryButton(
                        text = "Move Left",
                        onClick = {
                            onMoveOrder(target, -1)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    TvSecondaryButton(
                        text = "Move Right",
                        onClick = {
                            onMoveOrder(target, 1)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            if (collections.isNotEmpty()) {
                Text(
                    text = "Add to Custom Shelf",
                    color = TvColors.TextSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 6.dp)
                )
                collections.forEach { col ->
                    TvSecondaryButton(
                        text = "Shelf: ${col.name}",
                        onClick = {
                            onPinToCollection(target, col.id)
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (!showCreateInput) {
                TvSecondaryButton(
                    text = "+ New Custom Shelf",
                    onClick = { showCreateInput = true },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                TvTextField(
                    value = newShelfName,
                    onValueChange = { newShelfName = it },
                    label = "Shelf name (e.g. Sports, Kids)",
                    containerColor = TvColors.Background,
                    modifier = Modifier.fillMaxWidth()
                )
                TvPrimaryButton(
                    text = "Create Shelf & Pin",
                    onClick = {
                        if (newShelfName.isNotBlank()) {
                            onCreateCollectionAndPin(target, newShelfName.trim())
                            onDismiss()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (target.entityType == PinEntityType.CATEGORY && onHideCategory != null) {
                TvSecondaryButton(
                    text = "Hide This Category",
                    textColor = TvColors.LiveRed,
                    onClick = {
                        onHideCategory(target)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            TvSecondaryButton(
                text = "Close",
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
