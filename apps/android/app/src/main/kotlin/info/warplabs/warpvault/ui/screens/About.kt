@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package info.warplabs.warpvault.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import info.warplabs.warpvault.BuildConfig
import info.warplabs.warpvault.R
import info.warplabs.warpvault.ui.*
import info.warplabs.warpvault.ui.theme.RoundedFontFamily

private const val GITHUB = "https://github.com/BioHazard786"

@Composable
fun AboutPage(onBack: () -> Unit, onLicenses: () -> Unit) {
    val uri = LocalUriHandler.current
    TabScaffold("About", navigationIcon = { BackButton(onBack) }) {
        AppHeader()

        SectionHeader("The Warp family")
        RowGroup {
            LinkRow(0, 2, R.drawable.ic_link, "warplabs.info", "Warpvault and the other Warp tools") { uri.openUri("https://warplabs.info") }
            LinkRow(1, 2, R.drawable.ic_code, "Source code", "Warpvault on GitHub") { uri.openUri("$GITHUB/warpvault") }
        }

        SectionHeader("The developer")
        LinkRow(0, 1, R.drawable.ic_code, "Mohd Zaid", "@BioHazard786 on GitHub", leading = {
            Image(painterResource(R.drawable.developer_avatar), null, Modifier.size(40.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        }) { uri.openUri(GITHUB) }

        SectionHeader("Legal")
        RowGroup {
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(0, 2),
                colors = rowColors(),
                leadingContent = { Glyph(R.drawable.ic_lock) },
                supportingContent = { Text("Encrypted on your device. The server only stores ciphertext.") },
            ) { Text("Privacy") }
            SegmentedListItem(
                onClick = onLicenses,
                shapes = ListItemDefaults.segmentedShapes(1, 2),
                colors = rowColors(),
                leadingContent = { Glyph(R.drawable.ic_license) },
                supportingContent = { Text("Libraries Warpvault is built on") },
            ) { Text("Open-source licenses") }
        }
    }
}

@Composable
private fun LinkRow(
    index: Int, count: Int, icon: Int, title: String, subtitle: String,
    leading: @Composable () -> Unit = { IconBadge(icon) },
    onClick: () -> Unit,
) = SegmentedListItem(
    onClick = onClick,
    shapes = ListItemDefaults.segmentedShapes(index, count),
    colors = rowColors(),
    leadingContent = leading,
    supportingContent = { Text(subtitle) },
    trailingContent = { Glyph(R.drawable.ic_open_in_new) },
) { Text(title) }

/** The launcher icon, name and version, centred like the top of Android's own "About" screens. */
@Composable
private fun AppHeader() = Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    // painterResource can't draw an adaptive icon, so rebuild it from its layers
    Image(
        painterResource(R.drawable.ic_launcher_foreground), null,
        Modifier.size(88.dp).clip(RoundedCornerShape(percent = 30)).background(Color.Black),
    )
    Text("Warpvault", style = MaterialTheme.typography.headlineSmall.copy(fontFamily = RoundedFontFamily), modifier = Modifier.padding(top = 12.dp))
    Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Every library in the APK and its license, collected at build time by the AboutLibraries Gradle plugin. */
@Composable
fun LicensesPage(onBack: () -> Unit) {
    val libraries by produceLibraries(R.raw.aboutlibraries)
    PageScaffold("Licenses", navigationIcon = { BackButton(onBack) }) { pad ->
        LibrariesContainer(libraries, Modifier.fillMaxSize(), contentPadding = pad)
    }
}
