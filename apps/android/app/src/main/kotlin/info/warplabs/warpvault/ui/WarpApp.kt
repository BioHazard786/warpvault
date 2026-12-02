@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package info.warplabs.warpvault.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import info.warplabs.warpvault.AppController
import info.warplabs.warpvault.Platform
import info.warplabs.warpvault.R
import info.warplabs.warpvault.Tab
import info.warplabs.warpvault.ui.screens.CreateTab
import info.warplabs.warpvault.ui.screens.OpenTab
import info.warplabs.warpvault.ui.screens.SettingsTab

@DrawableRes
private fun Tab.icon(selected: Boolean) = when (this) {
    Tab.Create -> if (selected) R.drawable.ic_lock_filled else R.drawable.ic_lock
    Tab.Open -> if (selected) R.drawable.ic_lock_open_filled else R.drawable.ic_lock_open
    Tab.Settings -> if (selected) R.drawable.ic_settings_filled else R.drawable.ic_settings
}

/** Root of the UI: three tabs. Their state lives in [AppController], so switching tabs never loses anything. */
@Composable
fun WarpApp(controller: AppController, platform: Platform) {
    var tab by rememberSaveable { mutableStateOf(if (controller.session != null) Tab.Open else Tab.Create) }

    // A tapped or scanned link jumps to Open; something handed over by the share sheet jumps to Create.
    LaunchedEffect(controller.requestedTab) {
        controller.requestedTab?.let {
            tab = it
            controller.requestedTab = null
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0), // each tab's app bar takes the status bar inset itself
        bottomBar = {
            ShortNavigationBar {
                Tab.entries.forEach { t ->
                    ShortNavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = {
                            BadgedBox(badge = { if (t == Tab.Open && tab != t && controller.session != null) Badge() }) {
                                Glyph(t.icon(tab == t))
                            }
                        },
                        label = { Text(t.name) },
                    )
                }
            }
        },
    ) { pad ->
        AnimatedContent(
            targetState = tab,
            modifier = Modifier.padding(bottom = pad.calculateBottomPadding()).consumeWindowInsets(pad),
            transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(120)) },
            label = "tab",
        ) { t ->
            when (t) {
                Tab.Create -> CreateTab(controller, platform)
                Tab.Open -> OpenTab(controller, platform)
                Tab.Settings -> SettingsTab(controller)
            }
        }
    }

    if (controller.pendingLink != null && controller.session?.busy != true) ConfirmDialog(
        title = "Open the new link?",
        text = "The secret you have open was deleted from the server. Leaving it discards the only copy on this phone.",
        confirm = "Discard and open",
        icon = R.drawable.ic_local_fire_department,
        onDismiss = { controller.answerPending(false) },
        onConfirm = { controller.answerPending(true) },
    )
}
