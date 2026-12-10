@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package info.warplabs.warpvault.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import info.warplabs.warpvault.AppController
import info.warplabs.warpvault.HistoryRecord
import info.warplabs.warpvault.Platform
import info.warplabs.warpvault.R
import info.warplabs.warpvault.vault.Stats

/** Secrets created on this phone, to copy again or destroy. */
@Composable
fun HistorySheet(controller: AppController, platform: Platform, onDismiss: () -> Unit) {
    var qr by remember { mutableStateOf<String?>(null) }
    var destroy by remember { mutableStateOf<HistoryRecord?>(null) }
    var clear by remember { mutableStateOf(false) }
    val history = controller.history
    val stats = controller.stats
    LaunchedEffect(Unit) { controller.refreshStats() }
    ModalBottomSheet(onDismissRequest = onDismiss, properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)) {
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            item {
                Text("Your secrets", style = MaterialTheme.typography.headlineSmallEmphasized)
                Text(
                    if (history.isEmpty()) "Links you create on this phone appear here."
                    else "Created on this phone. Tap one to share it, show its QR code or delete it.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
                )
            }
            itemsIndexed(history, key = { _, r -> r.id }) { i, r ->
                val error = controller.deleteErrors[r.id]
                var menu by remember { mutableStateOf(false) }
                SegmentedListItem(
                    onClick = { menu = true },
                    shapes = ListItemDefaults.segmentedShapes(i, history.size),
                    colors = rowColors(),
                    leadingContent = { Glyph(if (r.burn) R.drawable.ic_local_fire_department else R.drawable.ic_lock) },
                    supportingContent = {
                        if (error != null) Text("Delete failed · $error", color = MaterialTheme.colorScheme.error)
                        else Text(dotted(r.id, receipt(r, stats), if (r.ipLocked) "IP locked" else ""), fontFamily = FontFamily.Monospace)
                    },
                    trailingContent = {
                        if (controller.deleting[r.id] == true) LoadingIndicator(Modifier.size(48.dp))
                        else IconAction(R.drawable.ic_content_copy, "Copy link") { platform.copy(r.shareUrl) }
                    },
                ) {
                    Text(
                        if (r.burn) dotted(if (r.maxViews > 1) "${r.maxViews} views" else "Burn after reading", expiresIn(r.expiresAt))
                        else expiresIn(r.expiresAt).replaceFirstChar { it.uppercase() },
                    )
                    DropdownMenu(menu, { menu = false }) {
                        MenuItem(R.drawable.ic_share, "Share link") { menu = false; platform.share(r.shareUrl) }
                        MenuItem(R.drawable.ic_qr_code_2, "Show QR code") { menu = false; qr = r.shareUrl }
                        MenuItem(R.drawable.ic_delete, "Delete from the server", MaterialTheme.colorScheme.error) { menu = false; destroy = r }
                    }
                }
            }
            if (history.isNotEmpty()) item {
                TextButton(onClick = { clear = true }, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(top = 12.dp)) {
                    Text("Clear history", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    qr?.let { QrSheet(it) { qr = null } }
    destroy?.let { r ->
        ConfirmDialog(
            "Delete this secret?", "It is removed from the server and the link stops working.", "Delete", R.drawable.ic_delete,
            onDismiss = { destroy = null },
        ) { destroy = null; controller.destroy(r) }
    }
    if (clear) ConfirmDialog(
        "Clear history?", "The links and their delete tokens are forgotten. The secrets stay on the server until they expire.",
        "Clear", R.drawable.ic_history, onDismiss = { clear = false },
    ) { clear = false; controller.clearHistory() }
}

@Composable
private fun MenuItem(icon: Int, label: String, color: Color = MenuDefaults.itemColors().textColor, onClick: () -> Unit) = DropdownMenuItem(
    text = { Text(label, color = color) }, leadingIcon = { Glyph(icon, tint = color) }, onClick = onClick,
)

/** "not opened", "opened 2/3", "burned"; empty until receipts load. */
internal fun receipt(r: HistoryRecord, stats: Map<String, Stats>?): String {
    if (stats == null || r.deleteToken.isEmpty()) return ""
    val s = stats[r.id] ?: return "gone"
    return when {
        s.gone -> if (s.maxViews > 0 && s.views >= s.maxViews) "burned" else "gone"
        s.views == 0 -> "not opened"
        s.maxViews > 0 -> "opened ${s.views}/${s.maxViews}"
        else -> "opened ${s.views}×"
    }
}
