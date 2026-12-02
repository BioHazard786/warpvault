@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package info.warplabs.warpvault.ui.screens

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import info.warplabs.warpvault.AppController
import info.warplabs.warpvault.BuildConfig
import info.warplabs.warpvault.R
import info.warplabs.warpvault.ThemeMode
import info.warplabs.warpvault.ui.*
import info.warplabs.warpvault.vault.DEFAULT_SERVER
import kotlinx.coroutines.launch

private enum class Page { Settings, About, Licenses }

private enum class Dialog { Server, Token, Theme }

@Composable
fun SettingsTab(controller: AppController) {
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    // About and Licenses are pages pushed on top of Settings; back pops them one at a time.
    var page by rememberSaveable { mutableStateOf(Page.Settings) }
    BackHandler(page != Page.Settings) { page = if (page == Page.Licenses) Page.About else Page.Settings }

    AnimatedContent(page, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) }, label = "page") { p ->
        when (p) {
            Page.About -> AboutPage(onBack = { page = Page.Settings }, onLicenses = { page = Page.Licenses })
            Page.Licenses -> LicensesPage(onBack = { page = Page.About })
            Page.Settings -> SettingsPage(controller, openDialog = { dialog = it }, onAbout = { page = Page.About })
        }
    }

    val settings = controller.settings
    val dismiss = { dialog = null }
    when (dialog) {
        Dialog.Server -> ServerDialog(controller, dismiss)
        Dialog.Token -> TokenDialog(settings.token, dismiss) { controller.saveSettings(settings.copy(token = it)); dismiss() }
        Dialog.Theme -> ThemeDialog(settings.theme, dismiss) { controller.saveSettings(settings.copy(theme = it)); dismiss() }
        null -> {}
    }
}

@Composable
private fun SettingsPage(controller: AppController, openDialog: (Dialog) -> Unit, onAbout: () -> Unit) {
    val settings = controller.settings
    TabScaffold("Settings") {
        Group("Connection", listOf(
            Item(R.drawable.ic_dns, "Server", settings.server.ifEmpty { "${DEFAULT_SERVER.substringAfter("://")} (default)" }) { openDialog(Dialog.Server) },
            Item(R.drawable.ic_key, "Upload token", if (settings.token.isEmpty()) "Only needed if the server asks for one" else "Saved for this server") {
                openDialog(Dialog.Token)
            },
        ))
        Group("Appearance", listOfNotNull(
            Item(R.drawable.ic_brightness_6, "Theme", settings.theme.label) { openDialog(Dialog.Theme) },
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Item(
                R.drawable.ic_palette, "Dynamic color", "Use colors from your wallpaper",
                trailing = { IconSwitch(settings.dynamicColor) },
            ) { controller.saveSettings(settings.copy(dynamicColor = !settings.dynamicColor)) } else null,
        ))
        Group("About", listOf(Item(R.drawable.ic_info, "About Warpvault", "Version ${BuildConfig.VERSION_NAME}", onClick = onAbout)))
    }
}

private class Item(
    @DrawableRes val icon: Int,
    val title: String,
    val subtitle: String,
    val trailing: (@Composable () -> Unit)? = null,
    val onClick: () -> Unit,
)

@Composable
private fun Group(title: String, rows: List<Item>) {
    SectionHeader(title)
    RowGroup {
        rows.forEachIndexed { i, r ->
            SegmentedListItem(
                onClick = r.onClick, shapes = ListItemDefaults.segmentedShapes(i, rows.size), colors = rowColors(),
                leadingContent = { Glyph(r.icon) }, supportingContent = { Text(r.subtitle) }, trailingContent = r.trailing,
            ) { Text(r.title) }
        }
    }
}

@Composable
private fun ThemeDialog(selected: ThemeMode, onDismiss: () -> Unit, onPick: (ThemeMode) -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    title = { Text("Theme") },
    text = {
        Column(Modifier.selectableGroup()) {
            ThemeMode.entries.forEach { mode ->
                Row(
                    Modifier.fillMaxWidth().height(56.dp).selectable(mode == selected, onClick = { onPick(mode) }, role = Role.RadioButton),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(mode == selected, null)
                    Spacer(Modifier.width(16.dp))
                    Text(mode.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    },
)

/** Saves only a server that answers like Warpvault. */
@Composable
private fun ServerDialog(controller: AppController, onDismiss: () -> Unit) {
    var server by remember { mutableStateOf(controller.settings.server) }
    var error by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Glyph(R.drawable.ic_dns) },
        title = { Text("Server") },
        text = {
            OutlinedTextField(
                value = server,
                onValueChange = { server = it; error = null },
                placeholder = { Text(DEFAULT_SERVER.substringAfter("://")) },
                isError = error != null,
                supportingText = { Text(error ?: "Leave empty for the hosted server. Changing it forgets the upload token.") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
            )
        },
        confirmButton = {
            if (checking) LoadingIndicator(Modifier.size(40.dp))
            else TextButton(onClick = {
                checking = true
                scope.launch {
                    error = controller.changeServer(server)
                    checking = false
                    if (error == null) onDismiss()
                }
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TokenDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var token by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Glyph(R.drawable.ic_key) },
        title = { Text("Upload token") },
        text = { SecretField(token, { token = it }, "Token", R.drawable.ic_key) },
        confirmButton = { TextButton(onClick = { onSave(token.trim()) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
