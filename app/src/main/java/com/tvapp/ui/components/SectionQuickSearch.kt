package com.tvapp.ui.components

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.LocalContentColor as TvLocalContentColor
import androidx.tv.material3.Surface
import com.tvapp.ui.theme.TvColors

/**
 * Compact header controls for per-section quick search:
 * - "Search" button (opens SectionQuickSearchOverlay using the system Gboard keyboard)
 * - "Voice" button (direct 1-click voice search when speech recognizer is available)
 * - Active query pill ("matrix" ✕) to clear with 1 press
 */
@Composable
fun SectionQuickSearchControls(
    sectionName: String,
    activeQuery: String,
    onOpenSearch: () -> Unit,
    onVoiceQuery: (String) -> Unit,
    onClearQuery: () -> Unit,
    leftFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val voiceAvailable = remember(context) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                onVoiceQuery(spoken.trim())
            }
        }
    }

    val firstItemLeftModifier = if (leftFocusRequester != null) {
        Modifier.focusProperties { left = leftFocusRequester }
    } else Modifier

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (activeQuery.isNotBlank()) {
            Surface(
                onClick = onClearQuery,
                shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
                colors = ClickableSurfaceDefaults.colors(
                    containerColor = TvColors.Accent,
                    contentColor = TvColors.Background,
                    focusedContainerColor = Color.White,
                    focusedContentColor = TvColors.Background
                ),
                border = ClickableSurfaceDefaults.border(
                    border = Border(BorderStroke(1.dp, TvColors.Accent)),
                    focusedBorder = Border(BorderStroke(2.dp, TvColors.Accent))
                ),
                modifier = firstItemLeftModifier
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "\"$activeQuery\"",
                        color = TvLocalContentColor.current,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = TvLocalContentColor.current,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        TvSecondaryButton(
            text = "Search",
            icon = Icons.Rounded.Search,
            onClick = onOpenSearch,
            modifier = if (activeQuery.isBlank()) firstItemLeftModifier else Modifier
        )

        if (voiceAvailable) {
            TvSecondaryButton(
                text = "Voice",
                icon = Icons.Rounded.Mic,
                onClick = {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Search $sectionName")
                    }
                    runCatching { voiceLauncher.launch(intent) }
                }
            )
        }
    }
}

/**
 * Sleek in-window Quick Search overlay using ONLY the system keyboard (Gboard).
 * Automatically opens Gboard when invoked from the Search button and always dismisses it
 * cleanly on Search, Clear, Close, or Back.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SectionQuickSearchOverlay(
    sectionName: String,
    exampleHint: String,
    initialQuery: String,
    onSubmitQuery: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var draftQuery by remember(initialQuery) { mutableStateOf(initialQuery) }

    val voiceAvailable = remember(context) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                keyboardController?.hide()
                onSubmitQuery(spoken.trim())
                onDismiss()
            }
        }
    }

    fun closeOverlay() {
        keyboardController?.hide()
        onDismiss()
    }

    BackHandler(enabled = true) { closeOverlay() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .focusProperties { exit = { FocusRequester.Cancel } }
            .focusGroup(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .padding(top = 64.dp)
                .width(500.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface)
                .border(1.dp, TvColors.Border, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Search $sectionName",
                    color = TvColors.TextPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                if (voiceAvailable) {
                    TvSecondaryButton(
                        text = "Voice",
                        icon = Icons.Rounded.Mic,
                        onClick = {
                            keyboardController?.hide()
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                putExtra(RecognizerIntent.EXTRA_PROMPT, "Search $sectionName")
                            }
                            runCatching { voiceLauncher.launch(intent) }
                        }
                    )
                }
            }

            TvTextField(
                value = draftQuery,
                onValueChange = { draftQuery = it },
                placeholder = "Type or speak (e.g. $exampleHint)…",
                imeAction = ImeAction.Search,
                startEditing = true,
                onSubmit = { q ->
                    keyboardController?.hide()
                    onSubmitQuery(q.trim())
                    onDismiss()
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = TvColors.Accent,
                        modifier = Modifier.size(18.dp)
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvPrimaryButton(
                    text = "Search",
                    icon = Icons.Rounded.Search,
                    onClick = {
                        keyboardController?.hide()
                        onSubmitQuery(draftQuery.trim())
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
                TvSecondaryButton(
                    text = "Clear",
                    onClick = {
                        keyboardController?.hide()
                        onSubmitQuery("")
                        onDismiss()
                    }
                )
                TvSecondaryButton(
                    text = "Close",
                    onClick = { closeOverlay() }
                )
            }
        }
    }
}
