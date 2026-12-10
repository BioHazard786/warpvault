@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package info.warplabs.warpvault.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import info.warplabs.warpvault.AppController
import info.warplabs.warpvault.OpenSession
import info.warplabs.warpvault.Platform
import info.warplabs.warpvault.R
import info.warplabs.warpvault.ui.*
import info.warplabs.warpvault.vault.Kind
import info.warplabs.warpvault.vault.Meta
import info.warplabs.warpvault.vault.Secret

/** A text secret longer than this is only previewed; Copy and Save still get all of it. */
private const val PREVIEW_CHARS = 20_000

@Composable
fun OpenTab(controller: AppController, platform: Platform) {
    val session = controller.session
    if (session == null) EntryPage(controller, platform)
    else key(session) { SessionPage(controller, session, platform) }
}

@Composable
private fun EntryPage(controller: AppController, platform: Platform) {
    var link by remember { mutableStateOf("") }
    val submit = {
        if (link.isNotBlank()) {
            controller.openLink(link)
            if (controller.linkError == null) link = ""
        }
    }
    TabScaffold("Open", floatingActionButton = {
        ExtendedFloatingActionButton(
            text = { Text("Scan QR code") }, icon = { Glyph(R.drawable.ic_qr_code_scanner, "Scan QR code") }, onClick = platform::scanCode, expanded = true,
        )
    }) {
        Hero(R.drawable.ic_lock_open, "Got a link?", "Paste it or scan its QR code. Nothing burns until you press Reveal.")
        OutlinedTextField(
            value = link,
            onValueChange = { link = it; controller.linkError = null },
            placeholder = { Text("https://vault.warplabs.info/v/…#…") },
            isError = controller.linkError != null,
            supportingText = controller.linkError?.let { { Text(it) } },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { submit() }),
            trailingIcon = {
                if (link.isBlank()) IconAction(R.drawable.ic_content_paste, "Paste") { platform.paste()?.let { link = it; controller.linkError = null } }
                else FilledIconButton(onClick = submit, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(end = 6.dp)) {
                    Glyph(R.drawable.ic_lock_open, "Open")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SessionPage(controller: AppController, s: OpenSession, platform: Platform) {
    var confirm by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(false) }
    // closing mid-download or with the only copy of a burned secret would lose it
    val close = { if (s.atRisk) confirm = true else controller.closeSession() }
    BackHandler(onBack = close)
    val secret = s.secret
    val meta = s.meta
    val text = remember(secret) { secret?.takeIf { it.kind == Kind.Text }?.text() }
    TabScaffold(
        if (secret != null) "Decrypted" else "Open",
        navigationIcon = { IconAction(R.drawable.ic_close, "Close", !s.busy, close) },
        floatingActionButtonPosition = FabPosition.Center,
        // a floating toolbar, so a long secret never pushes Copy off screen
        floatingActionButton = text?.let {
            {
                HorizontalFloatingToolbar(expanded = true, colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors()) {
                    IconAction(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility, if (shown) "Hide" else "Show") { shown = !shown }
                    IconAction(R.drawable.ic_save, "Save as a file") { platform.save("secret.txt") }
                    FilledIconButton(onClick = { platform.copy(it) }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.width(64.dp)) {
                        Glyph(R.drawable.ic_content_copy, "Copy")
                    }
                }
            }
        },
    ) {
        when {
            s.gone != null -> Gone(s.gone!!, controller::closeSession)
            secret != null -> Revealed(secret, text, shown, s.destroyed, platform)
            meta != null && !meta.ipAllowed -> Locked(meta.clientIp, controller::closeSession)
            meta != null -> Ready(controller, s, meta)
            s.error != null -> ErrorRow(s.error!!) { TextButton(onClick = { controller.loadMeta(s) }) { Text("Retry") } }
            else -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { LoadingIndicator(Modifier.size(64.dp)) }
        }
    }
    if (confirm && !s.busy) ConfirmDialog(
        "Discard this secret?",
        "It was deleted from the server, so closing it discards the only copy on this phone.",
        "Discard", R.drawable.ic_local_fire_department,
        onDismiss = { confirm = false },
    ) { confirm = false; controller.closeSession() }
}

@Composable
private fun Gone(status: Int, onClose: () -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val burned = status == 410
    Hero(
        if (burned) R.drawable.ic_local_fire_department else R.drawable.ic_error,
        if (burned) "Secret burned & shredded" else "Secret not found",
        if (burned) "It was set to burn after reading and has already been opened, or its creator destroyed it."
        else "This link is wrong, or the secret expired and was deleted.",
        MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer,
        (if (burned) MaterialShapes.SoftBurst else MaterialShapes.Cookie12Sided).toShape(),
    )
    FilledTonalButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text("Open another link") }
}

/** The sender locked it to other addresses: opening would be refused, and nothing has been used up. */
@Composable
private fun Locked(clientIp: String, onClose: () -> Unit) = Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Hero(
        R.drawable.ic_dns, "Locked to another network",
        dotted(
            if (clientIp.isNotEmpty()) "You're connecting from $clientIp" else "",
            "open it from the network the sender expects, or ask them to add your address",
        ) + ". Nothing was opened or used up.",
        MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, MaterialShapes.Cookie12Sided.toShape(),
    )
    FilledTonalButton(onClick = onClose, shapes = ButtonDefaults.shapes()) { Text("Open another link") }
}

@Composable
private fun Ready(controller: AppController, s: OpenSession, meta: Meta) {
    val canReveal = !s.busy && s.key.isNotBlank() && (!meta.passphrase || s.passphrase.isNotEmpty())
    val reveal = { if (canReveal) controller.reveal(s) }
    // the last view destroys it; before that a view-limited secret just loses one view
    val lastView = meta.burn && meta.viewsLeft <= 1
    if (lastView) Hero(
        R.drawable.ic_local_fire_department, "Burns after reading",
        dotted(formatBytes(meta.sizeBytes), "revealing it deletes it from the server"),
        MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, MaterialShapes.SoftBurst.toShape(),
    ) else if (meta.burn) Hero(
        R.drawable.ic_local_fire_department, "${meta.viewsLeft} views left",
        dotted(formatBytes(meta.sizeBytes), "this reveal uses one", "the last one deletes it"),
    ) else Hero(
        R.drawable.ic_lock, "A secret for you",
        dotted(formatBytes(meta.sizeBytes), expiresIn(meta.expiresAt), "decrypted on this phone"),
    )

    if (s.link.key.isEmpty() || s.badKey) {
        SecretField(s.key, { s.key = it }, "Key from the link (after the #)", R.drawable.ic_key, enabled = !s.busy, onDone = reveal)
        Spacer(Modifier.height(12.dp))
    }
    if (meta.passphrase) {
        SecretField(
            s.passphrase, { s.passphrase = it }, "Passphrase (the sender set one)", R.drawable.ic_lock,
            enabled = !s.busy, isError = s.error != null, onDone = reveal,
        )
        Spacer(Modifier.height(12.dp))
    }
    s.error?.let {
        ErrorRow(it)
        Spacer(Modifier.height(12.dp))
    }
    Spacer(Modifier.height(12.dp))
    Button(
        onClick = reveal,
        enabled = canReveal,
        shapes = ButtonDefaults.shapesFor(ButtonDefaults.MediumContainerHeight),
        colors = if (lastView) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
        contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
        modifier = Modifier.fillMaxWidth().heightIn(ButtonDefaults.MediumContainerHeight),
    ) {
        // the default primary color would vanish on the primary button
        if (s.busy) LoadingIndicator(Modifier.size(28.dp), color = LocalContentColor.current) else Glyph(R.drawable.ic_lock_open)
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(if (s.busy) "Decrypting…" else if (lastView && s.blob == null) "Reveal & destroy" else "Reveal")
    }
}

@Composable
private fun Revealed(secret: Secret, text: String?, shown: Boolean, burned: Boolean, platform: Platform) {
    SecureScreen()
    val note = if (burned) "Gone from the server. Save what you need before you close it." else ""
    if (text == null) {
        Hero(fileIcon("", secret.name), secret.name, dotted(formatBytes(secret.size.toLong()), note))
        Button(onClick = { platform.save(safeName(secret.name)) }, shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth()) {
            Glyph(R.drawable.ic_save, modifier = Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text("Save file")
        }
        return
    }
    val lines = remember(text) { text.count { it == '\n' } + 1 }
    if (note.isNotEmpty()) Text(
        note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    )
    SectionCard {
        Text(
            if (!shown) "•".repeat(text.length.coerceAtMost(40))
            else if (text.length > PREVIEW_CHARS) text.take(PREVIEW_CHARS) + "\n… preview cut here" else text,
            style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        )
        Text(
            dotted(plural(text.length, "character"), plural(lines, "line")),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
    }
}

/** The sender chose the name: no separators, and never empty. */
private fun safeName(name: String) = name.replace(Regex("[\\\\/\u0000]"), "_").ifBlank { "secret.bin" }
