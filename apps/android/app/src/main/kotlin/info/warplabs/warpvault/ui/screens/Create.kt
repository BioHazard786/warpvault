@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package info.warplabs.warpvault.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import info.warplabs.warpvault.*
import info.warplabs.warpvault.R
import info.warplabs.warpvault.ui.*
import info.warplabs.warpvault.vault.Info
import info.warplabs.warpvault.vault.Kind
import info.warplabs.warpvault.vault.Vault

// shortcut: a text field lays out all of its text on every keystroke; longer text is sent as pasted, not edited here
private const val EDITABLE_CHARS = 20_000

@Composable
fun CreateTab(controller: AppController, platform: Platform) {
    var history by remember { mutableStateOf(false) }
    val result = controller.result
    if (result != null) ResultPage(controller, platform, result)
    else FormPage(controller, platform) { history = true }
    if (history) HistorySheet(controller, platform) { history = false }
}

@Composable
private fun FormPage(controller: AppController, platform: Platform, onHistory: () -> Unit) {
    val draft = controller.draft
    val info = controller.info
    val idle = !controller.creating
    val file = draft.file.takeIf { draft.kind == Kind.File }
    val textBytes = remember(draft.text) { draft.text.toByteArray().size.toLong() }
    val size = if (file == null) Vault.sealedSize("", textBytes) else Vault.sealedSize(file.name, file.size.coerceAtLeast(0))
    val tooBig = info != null && size > info.maxSecretSizeMb * 1024 * 1024
    val hasContent = if (file == null) draft.text.isNotEmpty() else true

    TabScaffold("Warpvault", actions = { IconAction(R.drawable.ic_history, "Your secrets", onClick = onHistory) }) {
        when {
            info != null -> {}
            controller.infoError != null -> {
                ErrorRow(controller.infoError!!) { TextButton(onClick = controller::refreshInfo) { Text("Retry") } }
                Spacer(Modifier.height(16.dp))
            }
            else -> Row(Modifier.padding(start = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(Modifier.size(32.dp))
                Text("Connecting to ${controller.server.substringAfter("://")}…", Modifier.padding(start = 12.dp))
            }
        }

        Composer(controller, platform, file, textBytes, tooBig, idle)

        if (info != null) {
            Expiry(info, draft.expiry, draft.views, idle, { controller.draft = controller.draft.copy(expiry = it) }) {
                controller.draft = controller.draft.copy(views = it)
            }
            Protection(controller, info.clientIp, idle)
        }

        if (info?.authRequired == true) {
            Spacer(Modifier.height(24.dp))
            SecretField(
                controller.settings.token, { controller.saveSettings(controller.settings.copy(token = it)) },
                "Upload token (this server requires one)", R.drawable.ic_lock, enabled = idle,
            )
        }

        controller.createError?.let {
            Spacer(Modifier.height(16.dp))
            ErrorRow(it)
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = controller::create,
            enabled = info != null && hasContent && !tooBig,
            shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
            contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
            modifier = Modifier.fillMaxWidth().heightIn(ButtonDefaults.MediumContainerHeight),
        ) {
            if (idle) Glyph(R.drawable.ic_lock) else LoadingIndicator(Modifier.size(28.dp).semantics { contentDescription = "Encrypting" }, color = LocalContentColor.current)
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(if (idle) "Encrypt & create link" else "Encrypting…")
        }
    }
}

/** The secret itself: a text box, or the attached file, with paste, attach and clear inside the same card. */
@Composable
private fun Composer(controller: AppController, platform: Platform, file: PickedFile?, textBytes: Long, tooBig: Boolean, idle: Boolean) {
    val draft = controller.draft
    val limit = controller.info?.let { " / ${it.maxSecretSizeMb} MB" } ?: ""
    val sizeColor = if (tooBig) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    val clear = Color.Transparent
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainer)) {
        if (file != null) ListItem(
            colors = ListItemDefaults.colors(containerColor = clear),
            leadingContent = { IconBadge(fileIcon(file.mime, file.name)) },
            supportingContent = { Text((if (file.size >= 0) formatBytes(file.size) else "Size unknown") + limit, color = sizeColor) },
            trailingContent = { IconAction(R.drawable.ic_close, "Remove file", idle) { controller.draft = draft.copy(kind = Kind.Text, file = null) } },
            modifier = Modifier.padding(vertical = 8.dp),
        ) { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) } else if (draft.text.length > EDITABLE_CHARS) ListItem(
            colors = ListItemDefaults.colors(containerColor = clear),
            leadingContent = { IconBadge(R.drawable.ic_description) },
            supportingContent = { Text(dotted(plural(draft.text.length, "character"), "too long to edit here"), color = sizeColor) },
            modifier = Modifier.padding(top = 8.dp),
        ) { Text("Large text, sent exactly as pasted") } else TextField(
            value = draft.text,
            onValueChange = { controller.draft = controller.draft.copy(text = it) },
            enabled = idle,
            placeholder = { Text("Paste an API key, a .env file, a password, a note…") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            // a password keyboard, so the IME neither suggests nor learns what is typed
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = clear, unfocusedContainerColor = clear, disabledContainerColor = clear,
                focusedIndicatorColor = clear, unfocusedIndicatorColor = clear, disabledIndicatorColor = clear,
            ),
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
        )
        if (file == null) Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            ComposerButton(R.drawable.ic_content_paste, "Paste", idle) { platform.paste()?.let { controller.draft = controller.draft.copy(text = it) } }
            ComposerButton(R.drawable.ic_add, "File", idle, platform::pickFile)
            Spacer(Modifier.weight(1f))
            if (draft.text.isNotEmpty()) {
                Text(formatBytes(textBytes) + limit, style = MaterialTheme.typography.bodySmall, color = sizeColor)
                IconAction(R.drawable.ic_close, "Clear", idle) { controller.draft = controller.draft.copy(text = "") }
            }
        }
    }
}

@Composable
private fun ComposerButton(icon: Int, label: String, enabled: Boolean, onClick: () -> Unit) =
    TextButton(onClick = onClick, enabled = enabled, shapes = ButtonDefaults.shapes()) {
        Glyph(icon, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(label)
    }

@Composable
private fun Expiry(info: Info, selected: String, views: Int, enabled: Boolean, onSelect: (String) -> Unit, onViews: (Int) -> Unit) {
    SectionHeader("Self-destruct")
    ConnectedChoice(
        info.allowedExpiries, selected, { if (it == "burn") "Burn" else it }, onSelect,
        enabled = enabled, icon = { if (it == "burn") R.drawable.ic_local_fire_department else null },
    )
    val limited = selected != "burn" && views > 0
    if (selected != "burn" && info.maxViews > 0) {
        Text(
            "Max views", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 8.dp),
        )
        ConnectedChoice(listOf(0, 1, 3, 5, 10).filter { it <= info.maxViews }, views, { if (it == 0) "∞" else "$it" }, onViews, enabled = enabled)
    }
    Text(
        if (selected == "burn") "Gone the first time it is opened, or after 72 hours if nobody does."
        else if (limited) "Gone after ${plural(views, "view")} or $selected from now, whichever comes first."
        else "Gone $selected from now, however often it is opened.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

/** Optional locks as switch rows, like Settings; a switched-on row shows its field below the group. */
@Composable
private fun Protection(controller: AppController, clientIp: String, enabled: Boolean) {
    val draft = controller.draft
    val set = { d: Draft -> controller.draft = d }
    // the lock is only offered when the server reports the client IP: an older server would silently ignore it
    val lock = clientIp.isNotEmpty()
    val rows = if (lock) 2 else 1
    SectionHeader("Protection")
    RowGroup {
        if (lock) SwitchRow(0, rows, R.drawable.ic_dns, "Network lock", "Only these IPs can open it", draft.lockOn, enabled) {
            set(controller.draft.copy(lockOn = !controller.draft.lockOn))
        }
        SwitchRow(rows - 1, rows, R.drawable.ic_key, "Passphrase", "The recipient must enter it too", draft.passOn, enabled) {
            set(controller.draft.copy(passOn = !controller.draft.passOn))
        }
    }
    Reveal(lock && draft.lockOn) {
        OutlinedTextField(
            value = draft.ips,
            onValueChange = { set(controller.draft.copy(ips = it)) },
            enabled = enabled,
            singleLine = true,
            placeholder = { Text("203.0.113.7, 10.0.0.0/8") },
            leadingIcon = { Glyph(R.drawable.ic_dns) },
            trailingIcon = {
                TextButton(
                    onClick = {
                        val list = draft.ips.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        if (clientIp !in list) set(controller.draft.copy(ips = (list + clientIp).joinToString(", ")))
                    },
                    enabled = enabled, modifier = Modifier.padding(end = 4.dp),
                ) { Text("My IP") }
            },
            supportingText = { Text("The server enforces it and never shows the list. Mobile data changes your IP often.") },
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Reveal(draft.passOn) {
        SecretField(
            draft.passphrase, { set(controller.draft.copy(passphrase = it)) }, "Passphrase", R.drawable.ic_key,
            enabled = enabled, supportingText = "Send it over a different channel than the link.",
        )
    }
}

/** Slides a switched-on row's field open below the group. */
@Composable
private fun Reveal(visible: Boolean, content: @Composable () -> Unit) = AnimatedVisibility(
    visible,
    enter = expandVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
    exit = shrinkVertically(MaterialTheme.motionScheme.fastSpatialSpec()),
) {
    Column { Spacer(Modifier.height(16.dp)); content() }
}

/** A Settings-style row whose whole surface flips the switch. */
@Composable
private fun SwitchRow(index: Int, count: Int, icon: Int, title: String, subtitle: String, checked: Boolean, enabled: Boolean, onToggle: () -> Unit) =
    SegmentedListItem(
        onClick = onToggle, enabled = enabled, shapes = ListItemDefaults.segmentedShapes(index, count), colors = rowColors(),
        leadingContent = { Glyph(icon) }, supportingContent = { Text(subtitle) }, trailingContent = { IconSwitch(checked) },
    ) { Text(title) }

@Composable
private fun ResultPage(controller: AppController, platform: Platform, result: ShareResult) {
    var qr by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val record = result.record
    val busy = controller.deleting[record.id] == true
    BackHandler(onBack = controller::newSecret)
    SecureScreen()
    TabScaffold(
        if (result.destroyed) "Destroyed" else "Link ready",
        navigationIcon = { IconAction(R.drawable.ic_close, "New secret", onClick = controller::newSecret) },
        floatingActionButtonPosition = FabPosition.Center,
        floatingActionButton = {
            if (result.destroyed) ExtendedFloatingActionButton(
                text = { Text("New secret") }, icon = { Glyph(R.drawable.ic_add, "New secret") }, onClick = controller::newSecret, expanded = true,
            ) else HorizontalFloatingToolbar(expanded = true, colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors()) {
                IconAction(R.drawable.ic_qr_code_2, "Show QR code") { qr = true }
                IconAction(R.drawable.ic_share, "Share link") { platform.share(result.link) }
                FilledIconButton(onClick = { platform.copy(result.link) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.width(64.dp)) {
                    Glyph(R.drawable.ic_content_copy, "Copy link")
                }
                if (busy) LoadingIndicator(Modifier.size(48.dp))
                else IconAction(R.drawable.ic_delete, "Delete now") { confirm = true }
            }
        },
    ) {
        if (result.destroyed) Hero(
            R.drawable.ic_delete, "Deleted from the server", "The link no longer works.",
            MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
        ) else {
            Hero(
                if (record.burn) R.drawable.ic_local_fire_department else R.drawable.ic_check,
                if (record.burn) "Burns after ${if (record.maxViews > 1) "${record.maxViews} views" else "one view"}"
                else expiresIn(record.expiresAt).replaceFirstChar { it.uppercase() },
                dotted(
                    "Encrypted on this phone", if (record.ipLocked) "only opens from the addresses you listed" else "",
                    if (result.passphrase) "send the passphrase apart from the link" else "",
                ) + ".",
            )
            SectionCard { Text(result.link, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)) }
            Text(
                "Everything after the # stays on your devices: without it the link is useless, even to the server.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
        controller.deleteErrors[record.id]?.let { ErrorRow(it) }
    }
    if (qr) QrSheet(result.link) { qr = false }
    if (confirm) ConfirmDialog(
        "Delete this secret?", "The link stops working immediately.", "Delete", R.drawable.ic_delete,
        onDismiss = { confirm = false },
    ) { confirm = false; controller.destroy(record) }
}
