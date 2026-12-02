@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package info.warplabs.warpvault.ui

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import info.warplabs.warpvault.R
import info.warplabs.warpvault.ui.theme.RoundedFontFamily
import io.github.alexzhirkevich.qrose.rememberQrCodePainter

/** One tab: a large flexible app bar over a scrolling column on the plain surface. */
@Composable
fun TabScaffold(
    title: String,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: (@Composable () -> Unit)? = null,
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    content: @Composable ColumnScope.() -> Unit,
) = PageScaffold(title, navigationIcon, actions, floatingActionButton, floatingActionButtonPosition) { pad ->
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(pad)
            // with a FAB, the last row can scroll clear of it (56dp FAB + 16dp margin + 16dp gap)
            .padding(start = 16.dp, end = 16.dp, bottom = if (floatingActionButton != null) 96.dp else 16.dp),
        content = content,
    )
}

/** [TabScaffold] for a body that scrolls itself (a lazy list); [body] gets the app bar's padding. */
@Composable
fun PageScaffold(
    title: String,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    floatingActionButton: (@Composable () -> Unit)? = null,
    floatingActionButtonPosition: FabPosition = FabPosition.End,
    body: @Composable (PaddingValues) -> Unit,
) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val colors = TopAppBarDefaults.topAppBarColors()
    Scaffold(
        Modifier.nestedScroll(scroll.nestedScrollConnection),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            val bar = lerp(colors.containerColor, colors.scrolledContainerColor, scroll.state.collapsedFraction)
            Box(Modifier.background(bar)) {
                LargeFlexibleTopAppBar(
                    title = { Text(title, style = LocalTextStyle.current.copy(fontFamily = RoundedFontFamily), maxLines = 1) },
                    navigationIcon = navigationIcon,
                    actions = actions,
                    scrollBehavior = scroll,
                    colors = colors,
                )
            }
        },
        floatingActionButton = floatingActionButton ?: {},
        floatingActionButtonPosition = floatingActionButtonPosition,
        content = body,
    )
}

@Composable
fun IconAction(@DrawableRes icon: Int, label: String, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick = onClick, enabled = enabled, shapes = IconButtonDefaults.shapes()) { Glyph(icon, label) }

/** Back arrow for a page pushed on top of a tab. */
@Composable
fun BackButton(onBack: () -> Unit) = IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)

/** Group label above a block of rows, as in Google's own settings screens. */
@Composable
fun SectionHeader(title: String) = Text(
    title, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
    style = MaterialTheme.typography.titleMedium.copy(fontFamily = RoundedFontFamily, fontWeight = FontWeight.Medium),
    color = MaterialTheme.colorScheme.onSurface,
)

/** M3 defaults to surface rows on a tinted page; these pages are surface, so the rows take the tint. */
@Composable
fun rowColors() = ListItemDefaults.segmentedColors(
    containerColor = MaterialTheme.colorScheme.surfaceContainer,
    selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
)

/** Rows of one group, 2dp apart, the first and last with the large outer corners. */
@Composable
fun RowGroup(content: @Composable ColumnScope.() -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap), content = content)

/** A free-form block shaped like a one-row group. */
@Composable
fun SectionCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(20.dp),
    content = content,
)

@Suppress("ModifierParameter") // same order as Icon's own parameters
@Composable
fun Glyph(@DrawableRes icon: Int, contentDescription: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(icon), contentDescription, modifier, tint)

/** An icon on a tinted expressive shape, for leading slots. */
@Composable
fun IconBadge(
    @DrawableRes icon: Int,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    size: Dp = 40.dp,
    shape: Shape = MaterialShapes.Cookie4Sided.toShape(),
) {
    Box(Modifier.size(size).background(container, shape), contentAlignment = Alignment.Center) {
        Glyph(icon, tint = content, modifier = Modifier.size(size * 0.5f))
    }
}

/** A big expressive shape over a centred title and line: the top of every status screen. */
@Composable
fun Hero(
    @DrawableRes icon: Int,
    title: String,
    text: String,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
    content: Color = MaterialTheme.colorScheme.onPrimaryContainer,
    shape: Shape = MaterialShapes.Cookie9Sided.toShape(),
) = Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    IconBadge(icon, container, content, 112.dp, shape)
    Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 24.dp))
    if (text.isNotEmpty()) Text(
        text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

/** Display-only expressive switch (the row handles the click) with a check or cross on the thumb. */
@Composable
fun IconSwitch(checked: Boolean) = Switch(
    checked, null,
    thumbContent = { Glyph(if (checked) R.drawable.ic_check else R.drawable.ic_close, modifier = Modifier.size(SwitchDefaults.IconSize)) },
)

/** Material Symbol for a MIME type, so a file reads at a glance. */
@DrawableRes
fun fileIcon(mime: String, name: String): Int {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime.startsWith("image/") -> R.drawable.ic_image
        mime.startsWith("video/") -> R.drawable.ic_movie
        mime.startsWith("audio/") -> R.drawable.ic_music_note
        mime == "application/vnd.android.package-archive" || ext == "apk" -> R.drawable.ic_android
        ext in setOf("zip", "rar", "7z", "tar", "gz", "tgz", "xz") -> R.drawable.ic_folder_zip
        mime.startsWith("text/") || mime == "application/pdf" || ext in setOf("pdf", "doc", "docx", "odt", "md", "txt", "env") -> R.drawable.ic_description
        else -> R.drawable.ic_draft
    }
}

@Composable
fun ErrorRow(message: String, trailing: (@Composable () -> Unit)? = null) = SegmentedListItem(
    shapes = ListItemDefaults.segmentedShapes(0, 1),
    colors = ListItemDefaults.segmentedColors(
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        leadingContentColor = MaterialTheme.colorScheme.onErrorContainer,
        trailingContentColor = MaterialTheme.colorScheme.onErrorContainer,
    ),
    leadingContent = { Glyph(R.drawable.ic_error) },
    trailingContent = trailing,
) { Text(message, maxLines = 6, overflow = TextOverflow.Ellipsis) }

/** A connected button group (M3 Expressive) that picks one of [options]. */
@Composable
fun <T> ConnectedChoice(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (T) -> Int? = { null }, // a drawable resource
) = FlowRow(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
    options.forEachIndexed { i, option ->
        ToggleButton(
            checked = option == selected,
            onCheckedChange = { onSelect(option) },
            enabled = enabled,
            shapes = when (i) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            },
            contentPadding = PaddingValues(horizontal = 12.dp),
            // an option with an icon needs more room, or its label is cut off
            modifier = Modifier.weight(if (icon(option) != null) 1.6f else 1f).semantics { role = Role.RadioButton },
        ) {
            icon(option)?.let {
                Glyph(it, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
                Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
            }
            Text(label(option), maxLines = 1)
        }
    }
}

/** A secret entry: hidden by default, and typed with a password keyboard so the IME doesn't learn it. */
@Composable
fun SecretField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    onDone: (() -> Unit)? = null,
) {
    // The field owns its text; typing is reported out, and only an outside change (a reset) is pushed back in.
    val state = rememberTextFieldState(value)
    var sent by remember { mutableStateOf(value) }
    val report by rememberUpdatedState(onValueChange)
    LaunchedEffect(value) { if (value != sent) { sent = value; state.setTextAndPlaceCursorAtEnd(value) } }
    LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { if (it != sent) { sent = it; report(it) } } }
    var shown by remember { mutableStateOf(false) }
    OutlinedSecureTextField(
        state = state,
        enabled = enabled,
        isError = isError,
        placeholder = { Text(placeholder) },
        supportingText = supportingText?.let { { Text(it) } },
        shape = MaterialTheme.shapes.large,
        textObfuscationMode = if (shown) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        onKeyboardAction = onDone?.let { done -> KeyboardActionHandler { done() } },
        leadingIcon = { Glyph(icon) },
        trailingIcon = {
            IconAction(if (shown) R.drawable.ic_visibility_off else R.drawable.ic_visibility, if (shown) "Hide" else "Show") { shown = !shown }
        },
        modifier = modifier.fillMaxWidth(),
    )
}

private var secureHolders = 0

/** While composed, the window is kept out of screenshots, screen recordings and the recents thumbnail. */
@Composable
fun SecureScreen() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        secureHolders++
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (--secureHolders == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

@Composable
fun QrSheet(link: String, onDismiss: () -> Unit) = ModalBottomSheet(
    onDismissRequest = onDismiss,
    // a sheet is its own window: the activity's secure flag alone doesn't cover it
    properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn),
) {
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        // white backing keeps the QR scannable in dark and AMOLED themes
        Box(Modifier.background(Color.White, RoundedCornerShape(24.dp)).padding(16.dp)) {
            Image(rememberQrCodePainter(link), contentDescription = "QR code for the share link", modifier = Modifier.size(240.dp))
        }
        Text(
            "Anyone who scans this gets the whole link, including its key.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
fun ConfirmDialog(title: String, text: String, confirm: String, @DrawableRes icon: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    icon = { Glyph(icon) },
    title = { Text(title) },
    text = { Text(text) },
    confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)
