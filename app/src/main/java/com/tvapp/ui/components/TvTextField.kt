package com.tvapp.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import com.tvapp.ui.theme.TvColors
import kotlinx.coroutines.delay

private enum class FieldEditMode {
    IDLE,
    EDITING,
    RESTORING_SURFACE
}

/**
 * TV-native text field powered solely by the system keyboard (Gboard on Google TV / Fire TV IME).
 * Uses an explicit [FieldEditMode] state machine:
 * - Default (`startEditing = false`): focuses as a clickable row without opening the keyboard.
 * - Explicit cancel (Back/Escape/Button B) or Done with no `onSubmit` restores focus to the surface once.
 * - Directional focus exit (`!fs.isFocused`) hides the keyboard and leaves focus where the user navigated
 *   (never yanks focus back into the field).
 */
@Composable
fun TvTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String = "",
    containerColor: Color = TvColors.Surface,
    imeAction: ImeAction = ImeAction.Done,
    startEditing: Boolean = false,
    onSubmit: ((String) -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    var mode by remember {
        mutableStateOf(if (startEditing) FieldEditMode.EDITING else FieldEditMode.IDLE)
    }
    var isSurfaceFocused by remember { mutableStateOf(false) }
    var hadFieldFocus by remember { mutableStateOf(false) }
    val fieldFocusRequester = remember { FocusRequester() }
    val surfaceFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    fun finishEditing(submitted: Boolean, restoreSurface: Boolean) {
        keyboardController?.hide()
        hadFieldFocus = false
        mode = if (restoreSurface) FieldEditMode.RESTORING_SURFACE else FieldEditMode.IDLE
        if (submitted) {
            onSubmit?.invoke(value)
        }
    }

    if (mode != FieldEditMode.EDITING) {
        LaunchedEffect(mode) {
            if (mode == FieldEditMode.RESTORING_SURFACE) {
                delay(40L)
                runCatching { surfaceFocusRequester.requestFocus() }
                mode = FieldEditMode.IDLE
            }
        }
        Surface(
            onClick = { mode = FieldEditMode.EDITING },
            shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(10.dp)),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = containerColor,
                contentColor = TvColors.TextPrimary,
                focusedContainerColor = TvColors.SurfaceFocused,
                focusedContentColor = Color.White
            ),
            border = ClickableSurfaceDefaults.border(
                border = Border(BorderStroke(1.dp, TvColors.Border)),
                focusedBorder = Border(BorderStroke(2.5.dp, Color.White))
            ),
            modifier = modifier
                .fillMaxWidth()
                .focusRequester(surfaceFocusRequester)
                .onFocusChanged { isSurfaceFocused = it.isFocused || it.hasFocus }
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = if (label != null) 7.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                leadingIcon?.invoke()
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    if (!label.isNullOrBlank()) {
                        Text(
                            text = label,
                            color = if (isSurfaceFocused) TvColors.Accent else TvColors.TextMuted,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = value.ifBlank { placeholder.ifBlank { " " } },
                        color = if (value.isNotBlank()) TvColors.TextPrimary else TvColors.TextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isSurfaceFocused) {
                    Text(
                        text = "OK to type",
                        color = TvColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    } else {
        LaunchedEffect(Unit) {
            delay(30L)
            runCatching { fieldFocusRequester.requestFocus() }
            keyboardController?.show()
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = if (!label.isNullOrBlank()) ({ Text(label, fontSize = 11.sp) }) else null,
            placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder, fontSize = 12.5.sp) }) else null,
            leadingIcon = leadingIcon,
            singleLine = true,
            shape = RoundedCornerShape(10.dp),
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            keyboardActions = KeyboardActions(
                onDone = { finishEditing(submitted = true, restoreSurface = onSubmit == null) },
                onSearch = { finishEditing(submitted = true, restoreSurface = onSubmit == null) }
            ),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = TvColors.Accent,
                unfocusedBorderColor = TvColors.Border,
                focusedContainerColor = containerColor,
                unfocusedContainerColor = containerColor,
                focusedTextColor = TvColors.TextPrimary,
                unfocusedTextColor = TvColors.TextPrimary
            ),
            modifier = modifier
                .fillMaxWidth()
                .focusRequester(fieldFocusRequester)
                .onFocusChanged { fs ->
                    if (fs.isFocused) {
                        hadFieldFocus = true
                    } else if (hadFieldFocus) {
                        // Directional focus exit: do NOT yank focus back into this field
                        finishEditing(submitted = false, restoreSurface = false)
                    }
                }
                .onPreviewKeyEvent { keyEvent ->
                    val code = keyEvent.nativeKeyEvent.keyCode
                    if (keyEvent.nativeKeyEvent.action == KeyEvent.ACTION_DOWN &&
                        (code == KeyEvent.KEYCODE_BACK ||
                            code == KeyEvent.KEYCODE_ESCAPE ||
                            code == KeyEvent.KEYCODE_BUTTON_B)
                    ) {
                        finishEditing(submitted = false, restoreSurface = true)
                        true
                    } else {
                        false
                    }
                }
        )
    }
}
