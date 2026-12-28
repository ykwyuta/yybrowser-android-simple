package dev.yybrowser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun BackButton(onClick: () -> Unit) =
    IconButton(onClick) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "戻る") }

/** 1 行の入力欄。自動大文字化・自動修正はしない。 */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text,
    hint: String? = null,
    error: String? = null,
) = OutlinedTextField(
    value, onChange,
    modifier = modifier.fillMaxWidth(),
    label = { Text(label) },
    placeholder = hint?.let { { Text(it) } },
    supportingText = error?.let { { Text(it) } },
    isError = error != null,
    singleLine = true,
    keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = keyboard,
    ),
)

@Composable
fun SecretField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    error: String? = null,
) {
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange,
        modifier = modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = hint?.let { { Text(it) } },
        supportingText = error?.let { { Text(it) } },
        isError = error != null,
        singleLine = true,
        visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = { TextButton({ shown = !shown }) { Text(if (shown) "隠す" else "表示") } },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
    )
}

@Composable
fun SwitchRow(label: String, value: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable { onChange(!value) }.padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(label)
        detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    Switch(value, onChange, Modifier.padding(start = 12.dp))
}

@Composable
fun CheckRow(label: String, value: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable { onChange(!value) },
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(value, onChange)
    Text(label)
}

@Composable
fun Dialog(
    title: String,
    onDismiss: () -> Unit,
    confirm: String?,
    onConfirm: () -> Unit = {},
    enabled: Boolean = true,
    dismiss: String = "キャンセル",
    content: @Composable () -> Unit,
) {
    // ロック中に出てきたものは、開いてから見せる。先に出ていたものは、ロックの画面の下に残す
    var ready by remember { mutableStateOf(false) }
    if (!LocalLocked.current) ready = true
    if (ready) AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
        confirmButton = { confirm?.let { TextButton(onConfirm, enabled = enabled) { Text(it) } } },
        dismissButton = { TextButton(onDismiss) { Text(dismiss) } },
    )
}

@Composable
fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) =
    Dialog(title, onDismiss, action, { onConfirm(); onDismiss() }) { Text(text) }

/** 決まった桁数の数字。 */
@Composable
fun PinField(value: String, digits: Int, label: String, onChange: (String) -> Unit) = OutlinedTextField(
    value, { v -> onChange(v.filter { it in '0'..'9' }.take(digits)) },
    modifier = Modifier.fillMaxWidth(),
    label = { Text(label) },
    singleLine = true,
    visualTransformation = PasswordVisualTransformation(),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
)
