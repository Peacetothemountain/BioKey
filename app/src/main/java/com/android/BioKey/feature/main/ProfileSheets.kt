package com.android.BioKey.feature.main

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PhonelinkLock
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ShoppingBag
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.android.BioKey.R
import com.android.BioKey.core.data.LockTimeoutMode
import com.android.BioKey.core.data.ProfileAccent
import com.android.BioKey.core.data.ProfileAuthPolicy
import com.android.BioKey.core.data.ProfileSchedule
import com.android.BioKey.core.data.SecurityProfile
import com.android.BioKey.core.security.LockStateTracker
import com.android.BioKey.core.security.OwnerPassphrase
import com.android.BioKey.core.security.ProtectionEngine
import com.android.BioKey.core.security.SecurityEngine
import com.android.BioKey.core.security.SecurityVault
import com.android.BioKey.core.security.UnlockMethods
import com.android.BioKey.ui.security.ProtectDialogWindow
import com.android.BioKey.ui.security.rejectObscuredTouches
import com.android.BioKey.ui.theme.BioKeyMessageHost
import com.android.BioKey.ui.theme.BioKeySwitch
import com.android.BioKey.ui.theme.Group
import com.android.BioKey.ui.theme.GroupGap
import com.android.BioKey.ui.theme.GroupInset
import com.android.BioKey.ui.theme.GroupRow
import com.android.BioKey.ui.theme.SectionHeader
import com.android.BioKey.ui.theme.scaledWithText
import com.android.BioKey.ui.theme.BioKeySheet
import com.android.BioKey.ui.theme.DialogGap
import com.android.BioKey.ui.theme.DialogSpacing
import com.android.BioKey.ui.theme.KeyboardSafeDialog
import com.android.BioKey.ui.theme.keepInViewWhileFocused
import com.android.BioKey.ui.theme.rememberExpandedSheetState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.android.BioKey.core.bestEffort

/** A profile's icon: [key] is what's saved, [label] what TalkBack reads in the icon picker. */
internal class ProfileIcon(val key: String, val vector: ImageVector, @param:StringRes val label: Int)

internal val PROFILE_ICONS: List<ProfileIcon> by lazy {
    listOf(
        // Saved as "shield" (it once was one): a person now, so no profile wears the shield that says
        // protection is on. Personal's icon.
        ProfileIcon("shield", Icons.Rounded.Person, R.string.profile_icon_shield),
        ProfileIcon("finance", Icons.Rounded.AccountBalance, R.string.profile_icon_bank),
        ProfileIcon("social", Icons.AutoMirrored.Rounded.Chat, R.string.profile_icon_chat),
        ProfileIcon("work", Icons.Rounded.Work, R.string.profile_icon_briefcase),
        ProfileIcon("privacy", Icons.Rounded.VisibilityOff, R.string.profile_icon_hidden),
        ProfileIcon("photos", Icons.Rounded.Photo, R.string.profile_icon_photo),
        ProfileIcon("health", Icons.Rounded.Favorite, R.string.profile_icon_heart),
        ProfileIcon("lock", Icons.Rounded.Lock, R.string.profile_icon_lock),
        // A new profile's: a plain folder of apps, saying nothing about them.
        ProfileIcon("folder", Icons.Rounded.Folder, R.string.profile_icon_folder),
        ProfileIcon("notes", Icons.Rounded.Description, R.string.profile_icon_notes),
        ProfileIcon("shopping", Icons.Rounded.ShoppingBag, R.string.profile_icon_shopping),
        ProfileIcon("travel", Icons.Rounded.Flight, R.string.profile_icon_travel),
        ProfileIcon("cloud", Icons.Rounded.Cloud, R.string.profile_icon_cloud),
        ProfileIcon("games", Icons.Rounded.SportsEsports, R.string.profile_icon_games),
        ProfileIcon("mail", Icons.Rounded.Email, R.string.profile_icon_mail)
    )
}

/**
 * What a new profile starts with: one no built-in profile wears (Personal, Finance, Social and
 * Work have theirs), and neutral: a folder, not the crossed-out eye, which reads as hidden.
 */
internal const val NEW_PROFILE_ICON = "folder"

/** "No profile"'s icon among the profiles: no folder, never the lock (that's "Lock app"'s). Not in the picker. */
internal const val NO_PROFILE_ICON = "none"

internal fun profileIcon(key: String): ImageVector =
    if (key == NO_PROFILE_ICON) Icons.Rounded.FolderOff
    else PROFILE_ICONS.firstOrNull { it.key == key }?.vector ?: Icons.Rounded.Person

/** A delay's short name ("After 5 minutes"), from the app's strings. */
@get:StringRes
internal val LockTimeoutMode.shortLabelRes: Int
    get() = when (this) {
        LockTimeoutMode.IMMEDIATE -> R.string.profile_relock_immediately
        LockTimeoutMode.ON_SCREEN_OFF -> R.string.profile_relock_screen_off
        LockTimeoutMode.GRACE_30_SECONDS -> R.string.profile_relock_30_seconds
        LockTimeoutMode.GRACE_1_MINUTE -> R.string.profile_relock_1_minute
        LockTimeoutMode.GRACE_5_MINUTES -> R.string.profile_relock_5_minutes
        LockTimeoutMode.GRACE_15_MINUTES -> R.string.profile_relock_15_minutes
    }

/** "Re-locks immediately", "Re-locks after 5 minutes"… */
@get:StringRes
internal val LockTimeoutMode.relockPhraseRes: Int
    get() = when (this) {
        LockTimeoutMode.IMMEDIATE -> R.string.profile_relocks_immediately
        LockTimeoutMode.ON_SCREEN_OFF -> R.string.profile_relocks_screen_off
        LockTimeoutMode.GRACE_30_SECONDS -> R.string.profile_relocks_30_seconds
        LockTimeoutMode.GRACE_1_MINUTE -> R.string.profile_relocks_1_minute
        LockTimeoutMode.GRACE_5_MINUTES -> R.string.profile_relocks_5_minutes
        LockTimeoutMode.GRACE_15_MINUTES -> R.string.profile_relocks_15_minutes
    }

@get:StringRes
private val LockTimeoutMode.explanation: Int?
    get() = when (this) {
        LockTimeoutMode.IMMEDIATE -> R.string.profile_relock_immediately_explanation
        // What the title ("When the phone locks") doesn't already say.
        LockTimeoutMode.ON_SCREEN_OFF -> R.string.profile_relock_screen_off_detail
        else -> null
    }

@Composable
internal fun ProfileBadge(
    iconKey: String,
    size: Dp = 48.dp,
    active: Boolean = true,
    onContainer: Boolean = false,
    accent: ProfileAccent = ProfileAccent.DEFAULT
) {
    val colors = MaterialTheme.colorScheme
    val container = when {
        !active -> colors.surfaceContainerHighest
        onContainer -> when (accent) {
            ProfileAccent.DEFAULT, ProfileAccent.PRIMARY -> colors.primary
            ProfileAccent.SECONDARY -> colors.secondary
            ProfileAccent.TERTIARY -> colors.tertiary
        }
        else -> when (accent) {
            ProfileAccent.DEFAULT, ProfileAccent.PRIMARY -> colors.primaryContainer
            ProfileAccent.SECONDARY -> colors.secondaryContainer
            ProfileAccent.TERTIARY -> colors.tertiaryContainer
        }
    }
    val tint = when {
        !active -> colors.onSurfaceVariant
        onContainer -> when (accent) {
            ProfileAccent.DEFAULT, ProfileAccent.PRIMARY -> colors.onPrimary
            ProfileAccent.SECONDARY -> colors.onSecondary
            ProfileAccent.TERTIARY -> colors.onTertiary
        }
        else -> when (accent) {
            ProfileAccent.DEFAULT, ProfileAccent.PRIMARY -> colors.onPrimaryContainer
            ProfileAccent.SECONDARY -> colors.onSecondaryContainer
            ProfileAccent.TERTIARY -> colors.onTertiaryContainer
        }
    }
    Surface(
        shape = if (active && onContainer) RoundedCornerShape(18.dp) else CircleShape,
        color = container,
        modifier = Modifier.size(size)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = profileIcon(iconKey),
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(size * 0.5f)
            )
        }
    }
}

/** The app's icon, drawn off the main thread the first time; its initial until then, or if it has none. */
@Composable
internal fun AppIcon(app: AppItem, size: Dp = 40.dp) {
    val context = LocalContext.current
    val sizePx = with(LocalDensity.current) { size.roundToPx() }
    val key = AppIconCache.key(app, sizePx)
    var icon by remember(key) { mutableStateOf(AppIconCache.peek(key)) }
    LaunchedEffect(key) {
        if (icon == null) icon = withContext(AppIconCache.loading) { AppIconCache.load(context, app, sizePx) }
    }
    val bitmap = icon
    if (bitmap != null) {
        Image(bitmap = bitmap, contentDescription = null, modifier = Modifier.size(size))
    } else {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Text(app.label.take(1).uppercase(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
    }
}

/** Title block at the top of every sheet. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SheetTitle(title: String, subtitle: String? = null, action: @Composable (() -> Unit)? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.semantics { heading() })
            if (subtitle != null) {
                Spacer(Modifier.height(4.dp))
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (action != null) {
            Spacer(Modifier.width(12.dp))
            action()
        }
    }
}

/** The most characters a profile's name may have: it has to fit a chip and the profile's card. */
internal const val PROFILE_NAME_MAX = 24

/** The counter under the name field shows from this many characters on: quiet until it matters. */
internal const val PROFILE_NAME_COUNT_FROM = PROFILE_NAME_MAX - 6

/**
 * What the name field holds after an edit from [old] to [new]. Within [PROFILE_NAME_MAX] it is
 * taken as it is. Longer, typed into a name already full, the keystroke is refused (so typing in
 * the middle never pushes letters off the end); anything else (a paste, mostly) is cut to fit,
 * never through the middle of a character made of two.
 */
internal fun fitProfileName(old: String, new: String): String {
    if (new.length <= PROFILE_NAME_MAX) return new
    if (old.length >= PROFILE_NAME_MAX) return old
    var end = PROFILE_NAME_MAX
    if (new[end - 1].isHighSurrogate()) end--
    return new.substring(0, end)
}

/** The red-letter button of a dialog that deletes or removes: dims like any other when it can't be used. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DestructiveTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding
) {
    TextButton(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        contentPadding = contentPadding,
        modifier = modifier
    ) { Text(text) }
}

/**
 * Whether the profile dialog's Save (Create) can be pressed: a name that isn't blank and, for an
 * [existing] profile, something changed (its name, once trimmed, its icon, or its accent).
 */
internal fun profileDetailsCanSave(
    existing: SecurityProfile?,
    name: String,
    iconKey: String,
    accent: ProfileAccent = existing?.accent ?: ProfileAccent.DEFAULT
): Boolean {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return false
    return existing == null || trimmed != existing.name || iconKey != existing.iconKey || accent != existing.accent
}

/** Create a profile, or rename / re-icon / re-accent / delete an existing one. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileDetailsDialog(
    existing: SecurityProfile?,
    onDismiss: () -> Unit,
    onSave: (name: String, iconKey: String) -> Unit,
    onDelete: (() -> Unit)?,
    onAccentSave: ((ProfileAccent) -> Unit)? = null
) {
    var name by rememberSaveable { mutableStateOf(existing?.name.orEmpty()) }
    var iconKey by rememberSaveable { mutableStateOf(existing?.iconKey ?: NEW_PROFILE_ICON) }
    var accentName by rememberSaveable { mutableStateOf((existing?.accent ?: ProfileAccent.DEFAULT).name) }
    val accent = remember(accentName) { ProfileAccent.fromName(accentName) }
    var confirmDelete by remember { mutableStateOf(false) }
    val nameFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val canSave = profileDetailsCanSave(existing, name, iconKey, accent)

    fun saveNow() {
        if (!canSave) return
        onAccentSave?.invoke(accent)
        onSave(name.trim(), iconKey)
    }

    // A new profile starts with the cursor in its name, the keyboard up; an existing one opens as
    // it is, its icon as likely to be what's changed as its name.
    LaunchedEffect(Unit) {
        if (existing == null) {
            bestEffort { nameFocus.requestFocus() }
            keyboard?.show()
        }
    }

    if (confirmDelete && existing != null && onDelete != null) {
        KeyboardSafeDialog(
            onDismissRequest = { confirmDelete = false },
            icon = { Icon(profileIcon(existing.iconKey), contentDescription = null) },
            title = { PassphraseDialogTitle(stringResource(R.string.profile_delete_title, existing.name)) },
            confirmButton = { DestructiveTextButton(stringResource(R.string.common_delete), onClick = { confirmDelete = false; onDelete() }) },
            dismissButton = { TextButton(onClick = { confirmDelete = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.prompt_cancel)) } }
        ) {
            // An empty profile unlocks nothing: said so, not "its apps".
            Text(stringResource(if (existing.packages.isEmpty()) R.string.profile_delete_text_empty else R.string.profile_delete_text))
        }
        return
    }

    KeyboardSafeDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(profileIcon(iconKey), contentDescription = null) },
        title = { PassphraseDialogTitle(stringResource(if (existing == null) R.string.profile_new else R.string.profile_edit)) },
        confirmButton = {
            TextButton(onClick = ::saveNow, enabled = canSave, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (existing == null) R.string.profile_create else R.string.profile_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.prompt_cancel)) } },
        // With the dialog's buttons, at their start: as "Remove passphrase" is in its dialog.
        startButton = if (existing != null && onDelete != null) {
            { DestructiveTextButton(stringResource(R.string.profile_delete_profile), onClick = { confirmDelete = true }) }
        } else null
    ) {
        OutlinedTextField(
            value = name,
            onValueChange = {
                // Typing on the soft keyboard never passes through BioKey's own touch
                // handling, so it's counted here: a long edit doesn't hit the idle lock.
                LockStateTracker.onOwnAppInteraction()
                name = fitProfileName(name, it)
            },
            label = { Text(stringResource(R.string.profile_name)) },
            // Always one line high, empty or not, so the counter coming never moves what's below.
            supportingText = {
                val count = name.length
                if (count >= PROFILE_NAME_COUNT_FROM) {
                    val spoken = pluralStringResource(R.plurals.profile_name_count_description, PROFILE_NAME_MAX, count, PROFILE_NAME_MAX)
                    Text(
                        stringResource(R.string.profile_name_count, count, PROFILE_NAME_MAX),
                        textAlign = TextAlign.End,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = spoken }
                    )
                } else {
                    Text("")
                }
            },
            singleLine = true,
            // Rounded rectangle (16dp) so the floating label notch sits cleanly on a flat top edge.
            shape = MaterialTheme.shapes.large,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
            // Done saves where Save would; otherwise it only puts the keyboard away.
            keyboardActions = KeyboardActions(onDone = { if (canSave) saveNow() else keyboard?.hide() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(nameFocus)
                .keepInViewWhileFocused()
        )
        DialogGap(DialogSpacing.Part)
        Text(stringResource(R.string.profile_icon), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DialogGap(DialogSpacing.Label)
        // Even rows of three, centred: the same space on either side however wide the dialog.
        val iconRows = remember { PROFILE_ICONS.chunked(3) }
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            iconRows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { choice ->
                        val selected = choice.key == iconKey
                        val choiceShape = if (selected) RoundedCornerShape(16.dp) else CircleShape
                        // A radio button to TalkBack: it hears the icon's name and which one is chosen.
                        Surface(
                            shape = choiceShape,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(choiceShape)
                                .selectable(selected = selected, role = Role.RadioButton) { iconKey = choice.key }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = choice.vector,
                                    contentDescription = stringResource(choice.label),
                                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        DialogGap(DialogSpacing.Part)
        Text(stringResource(R.string.profile_accent_title), style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DialogGap(DialogSpacing.Label)
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ProfileAccent.entries.forEach { option ->
                val chosen = option == accent
                val labelRes = when (option) {
                    ProfileAccent.DEFAULT -> R.string.profile_accent_default
                    ProfileAccent.PRIMARY -> R.string.profile_accent_primary
                    ProfileAccent.SECONDARY -> R.string.profile_accent_secondary
                    ProfileAccent.TERTIARY -> R.string.profile_accent_tertiary
                }
                FilterChip(
                    selected = chosen,
                    onClick = { accentName = option.name },
                    label = { Text(stringResource(labelRes)) },
                    leadingIcon = if (chosen) {
                        { Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp)) }
                    } else null,
                    shapes = FilterChipDefaults.shapes(
                        shape = RoundedCornerShape(12.dp),
                        selectedShape = CircleShape,
                        pressedShape = RoundedCornerShape(16.dp)
                    )
                )
            }
        }
    }
}

/**
 * Pick how soon apps lock again after leaving them. With [settingsDefault] (a profile's sheet),
 * the first choice is to follow the default in Settings, picked as null; [current] null is that.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RelockSheet(
    title: String,
    current: LockTimeoutMode?,
    onSelect: (LockTimeoutMode?) -> Unit,
    onDismiss: () -> Unit,
    settingsDefault: LockTimeoutMode? = null
) {
    // Open all the way at once: every choice in sight, none under the navigation bar.
    BioKeySheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        ProtectDialogWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .rejectObscuredTouches()
                .padding(bottom = 24.dp)
        ) {
            SheetTitle(title, stringResource(R.string.profile_relock_sheet_text))
            Spacer(Modifier.height(12.dp))
            val modes: List<LockTimeoutMode?> = (if (settingsDefault != null) listOf(null) else emptyList<LockTimeoutMode?>()) + LockTimeoutMode.entries
            // One set of choices for screen readers, not radio buttons each on their own.
            Group(count = modes.size, modifier = Modifier.selectableGroup()) { i ->
                val mode = modes[i]
                val chosen = mode == current
                GroupRow(
                    index = i,
                    count = modes.size,
                    // The default is called what BioKey's settings call it: "Default re-lock delay".
                    title = stringResource(mode?.shortLabelRes ?: R.string.profile_same_as_settings),
                    // Each choice with an icon, as the pause sheet's are.
                    icon = relockIcon(mode),
                    iconTint = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                    iconContainer = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                    subtitle = if (mode != null) mode.explanation?.let { stringResource(it) } else stringResource(
                        R.string.profile_follows_default,
                        // settingsDefault is set whenever this row (mode null) is offered.
                        settingsDefault?.let { stringResource(it.shortLabelRes) }.toString()
                    ),
                    selected = chosen,
                    onClick = { onSelect(mode) }
                ) {
                    RadioButton(selected = chosen, onClick = null)
                }
            }
        }
    }
}

/** Per-profile authentication strength picker (Follow Settings / Any / Biometric-only / 2FA). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileAuthSheet(
    profileName: String,
    current: ProfileAuthPolicy?,
    passphraseSet: Boolean,
    onSelect: (ProfileAuthPolicy?) -> Unit,
    onDismiss: () -> Unit
) {
    BioKeySheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        ProtectDialogWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .rejectObscuredTouches()
                .padding(bottom = 28.dp)
        ) {
            SheetTitle(
                title = stringResource(R.string.profile_auth_title),
                subtitle = profileName
            )
            Spacer(Modifier.height(12.dp))
            val options: List<ProfileAuthPolicy?> = listOf(
                null,
                ProfileAuthPolicy.BIOMETRIC_OR_CREDENTIAL,
                ProfileAuthPolicy.BIOMETRIC_ONLY,
                ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE
            )
            Group(count = options.size, modifier = Modifier.selectableGroup()) { i ->
                val option = options[i]
                val chosen = option == current
                val (titleRes, subtitleRes, icon) = when (option) {
                    null -> Triple(R.string.profile_auth_follow_settings, null, Icons.Rounded.Settings)
                    ProfileAuthPolicy.BIOMETRIC_OR_CREDENTIAL -> Triple(R.string.profile_auth_any, R.string.profile_auth_any_summary, Icons.Rounded.LockOpen)
                    ProfileAuthPolicy.BIOMETRIC_ONLY -> Triple(R.string.profile_auth_biometric_only, R.string.profile_auth_biometric_only_summary, Icons.Rounded.Fingerprint)
                    ProfileAuthPolicy.BIOMETRIC_AND_PASSPHRASE -> Triple(
                        R.string.profile_auth_two_factor,
                        if (passphraseSet) R.string.profile_auth_two_factor_summary else R.string.profile_auth_two_factor_needs_passphrase,
                        Icons.Rounded.Key
                    )
                }
                GroupRow(
                    index = i,
                    count = options.size,
                    title = stringResource(titleRes),
                    subtitle = subtitleRes?.let { stringResource(it) },
                    icon = icon,
                    iconTint = if (chosen) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                    iconContainer = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                    selected = chosen,
                    onClick = { onSelect(option) }
                ) {
                    RadioButton(selected = chosen, onClick = null)
                }
            }
        }
    }
}

/** Offline profile schedule picker (active days and start/end clock window). */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun ProfileScheduleSheet(
    profileName: String,
    current: ProfileSchedule?,
    onSave: (ProfileSchedule?) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var enabled by rememberSaveable { mutableStateOf(current?.enabled == true) }
    var startMinute by rememberSaveable { mutableIntStateOf(current?.startMinute ?: (9 * 60)) }
    var endMinute by rememberSaveable { mutableIntStateOf(current?.endMinute ?: (17 * 60)) }
    var daysMask by rememberSaveable { mutableIntStateOf(current?.daysMask ?: ProfileSchedule.WEEKDAYS) }

    fun adjustMinute(minute: Int, delta: Int): Int {
        val total = 24 * 60
        return ((minute + delta) % total + total) % total
    }

    BioKeySheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        ProtectDialogWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .rejectObscuredTouches()
                .padding(bottom = 28.dp)
        ) {
            SheetTitle(
                title = stringResource(R.string.profile_schedule_title),
                subtitle = "$profileName · ${stringResource(R.string.profile_schedule_summary)}"
            )
            Spacer(Modifier.height(12.dp))
            Group(count = 1) {
                GroupRow(
                    index = 0,
                    count = 1,
                    title = stringResource(R.string.profile_schedule_enable),
                    subtitle = if (enabled) formatScheduleSummary(context, ProfileSchedule(true, startMinute, endMinute, daysMask))
                    else stringResource(R.string.profile_schedule_always),
                    icon = Icons.Rounded.Schedule,
                    interaction = Modifier.toggleable(value = enabled, role = Role.Switch) { enabled = it }
                ) {
                    BioKeySwitch(checked = enabled, onCheckedChange = null)
                }
            }
            if (enabled) {
                Spacer(Modifier.height(16.dp))
                SectionHeader(stringResource(R.string.profile_schedule_days))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GroupInset),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilterChip(
                        selected = daysMask == ProfileSchedule.WEEKDAYS,
                        onClick = { daysMask = ProfileSchedule.WEEKDAYS },
                        label = { Text(stringResource(R.string.profile_schedule_weekdays)) },
                        shapes = FilterChipDefaults.shapes(shape = RoundedCornerShape(12.dp), selectedShape = CircleShape)
                    )
                    FilterChip(
                        selected = daysMask == ProfileSchedule.WEEKENDS,
                        onClick = { daysMask = ProfileSchedule.WEEKENDS },
                        label = { Text(stringResource(R.string.profile_schedule_weekends)) },
                        shapes = FilterChipDefaults.shapes(shape = RoundedCornerShape(12.dp), selectedShape = CircleShape)
                    )
                    FilterChip(
                        selected = daysMask == ProfileSchedule.ALL_DAYS,
                        onClick = { daysMask = ProfileSchedule.ALL_DAYS },
                        label = { Text(stringResource(R.string.profile_schedule_every_day)) },
                        shapes = FilterChipDefaults.shapes(shape = RoundedCornerShape(12.dp), selectedShape = CircleShape)
                    )
                }
                Spacer(Modifier.height(8.dp))
                val dayShorts = listOf(
                    R.string.day_mon_short to R.string.day_mon,
                    R.string.day_tue_short to R.string.day_tue,
                    R.string.day_wed_short to R.string.day_wed,
                    R.string.day_thu_short to R.string.day_thu,
                    R.string.day_fri_short to R.string.day_fri,
                    R.string.day_sat_short to R.string.day_sat,
                    R.string.day_sun_short to R.string.day_sun
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GroupInset),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    dayShorts.forEachIndexed { dayIndex, (shortRes, fullRes) ->
                        val bit = 1 shl dayIndex
                        val selected = (daysMask and bit) != 0
                        val fullName = stringResource(fullRes)
                        Surface(
                            shape = CircleShape,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .toggleable(value = selected, role = Role.Checkbox) { checked ->
                                    val next = if (checked) daysMask or bit else daysMask and bit.inv()
                                    if (next != 0) daysMask = next
                                }
                                .semantics { contentDescription = fullName }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    stringResource(shortRes),
                                    style = MaterialTheme.typography.labelLargeEmphasized,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Group(count = 2) { idx ->
                    val isStart = idx == 0
                    val value = if (isStart) startMinute else endMinute
                    GroupRow(
                        index = idx,
                        count = 2,
                        title = stringResource(if (isStart) R.string.profile_schedule_start else R.string.profile_schedule_end),
                        subtitle = formatClockMinute(context, value),
                        icon = Icons.Rounded.Timer
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            IconButton(
                                onClick = {
                                    if (isStart) startMinute = adjustMinute(startMinute, -30)
                                    else endMinute = adjustMinute(endMinute, -30)
                                },
                                shapes = IconButtonDefaults.shapes()
                            ) {
                                Icon(Icons.Rounded.Remove, contentDescription = null)
                            }
                            IconButton(
                                onClick = {
                                    if (isStart) startMinute = adjustMinute(startMinute, 30)
                                    else endMinute = adjustMinute(endMinute, 30)
                                },
                                shapes = IconButtonDefaults.shapes()
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = GroupInset),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (current != null && current.enabled) {
                    OutlinedButton(
                        onClick = { onSave(null) },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.profile_schedule_clear))
                    }
                }
                Button(
                    onClick = {
                        onSave(if (enabled) ProfileSchedule(true, startMinute, endMinute, daysMask) else null)
                    },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(stringResource(R.string.profile_save))
                }
            }
        }
    }
}

/** Formats a minute-of-day (0..1439) in the device's 12/24-hour clock format. */
internal fun formatClockMinute(context: android.content.Context, minuteOfDay: Int): String {
    val cal = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, (minuteOfDay / 60).coerceIn(0, 23))
        set(java.util.Calendar.MINUTE, (minuteOfDay % 60).coerceIn(0, 59))
        set(java.util.Calendar.SECOND, 0)
        set(java.util.Calendar.MILLISECOND, 0)
    }
    return android.text.format.DateFormat.getTimeFormat(context).format(cal.time)
}

internal fun formatScheduleSummary(context: android.content.Context, schedule: ProfileSchedule): String =
    context.getString(R.string.profile_schedule_range, formatClockMinute(context, schedule.startMinute), formatClockMinute(context, schedule.endMinute))

/** Sheet listing apps locked by both BioKey and Android's built-in App lock, with one-tap resolution. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DoubleLockedAppsSheet(
    apps: List<AppItem>,
    onKeepAndroidOnly: (AppItem) -> Unit,
    onOpenAndroidAppLock: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    BioKeySheet(onDismissRequest = onDismiss, sheetState = rememberExpandedSheetState()) {
        ProtectDialogWindow()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .rejectObscuredTouches()
                .padding(bottom = 28.dp)
        ) {
            SheetTitle(
                title = stringResource(R.string.double_locked_sheet_title),
                subtitle = stringResource(R.string.double_locked_sheet_subtitle)
            )
            Spacer(Modifier.height(12.dp))
            Group(count = apps.size) { i ->
                val app = apps[i]
                GroupRow(
                    index = i,
                    count = apps.size,
                    title = app.label,
                    subtitle = stringResource(R.string.home_row_also_locked_by_android),
                    leading = { AppIcon(app) }
                ) {
                    FilledTonalButton(
                        onClick = { onKeepAndroidOnly(app) },
                        shapes = ButtonDefaults.shapes(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(stringResource(R.string.double_locked_keep_android))
                    }
                }
            }
            if (onOpenAndroidAppLock != null) {
                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenAndroidAppLock()
                    },
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = GroupInset)
                ) {
                    Icon(Icons.Rounded.PhonelinkLock, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.settings_android_app_lock_title))
                }
            }
        }
    }
}

/** A re-lock choice's icon: at once, after a while, with the screen, or as Settings has it (null). */
internal fun relockIcon(mode: LockTimeoutMode?): ImageVector = when (mode) {
    null -> Icons.Rounded.Settings
    LockTimeoutMode.IMMEDIATE -> Icons.Rounded.Lock
    LockTimeoutMode.ON_SCREEN_OFF -> Icons.Rounded.ScreenLockPortrait
    LockTimeoutMode.GRACE_30_SECONDS, LockTimeoutMode.GRACE_1_MINUTE -> Icons.Rounded.Timer
    LockTimeoutMode.GRACE_5_MINUTES, LockTimeoutMode.GRACE_15_MINUTES -> Icons.Rounded.Schedule
}

/**
 * Per-app settings, opened by tapping an app anywhere: lock it, and choose its profile.
 *
 * [isHomeScreen]: a home screen BioKey never covers. Its lock can only be turned off, and it
 * isn't offered a profile (choosing one switches the lock on); one it's already in can be left.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppOptionsSheet(
    app: AppItem,
    isLocked: Boolean,
    isHomeScreen: Boolean,
    currentProfile: SecurityProfile?,
    profiles: List<SecurityProfile>,
    defaultTimeout: LockTimeoutMode,
    onLockedChange: (Boolean) -> Unit,
    onMoveToProfile: (String?) -> Unit,
    onRemoveFromProfile: () -> Unit,
    onNewProfile: () -> Unit,
    onDismiss: () -> Unit,
    /** Opens what locking this app does ([LockExplainSheet]), locked or not (not for a home screen). */
    onExplain: (() -> Unit)? = null,
    /** Android's built-in App lock also locks this app. */
    alsoLockedByAndroid: Boolean = false,
    /** Opens Android's App lock settings when available (Android 17 QPR3 / Android 18+). */
    onOpenAndroidAppLock: (() -> Unit)? = null
) {
    // Open all the way at once: dragged open from half-way, a sheet about as tall as the screen
    // (an app in no profile) can stay mid-settle, its rows' taps taken to stop it.
    val sheetState = rememberExpandedSheetState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val res = LocalResources.current
    // How a locked app opens, seeded from cached state (zero IPC on sheet open) and refreshed off-thread.
    val initialOpensWith = remember(context, res, currentProfile?.authPolicy) {
        val only = runCatching { SecurityVault.getInstance(context).isBiometricOnly() }.getOrDefault(false)
        val passphrase = OwnerPassphrase.isSetFlow.value
        val strong = SecurityEngine.lastKnownStrongBiometric() ?: false
        res.getString(R.string.explain_opens, res.getString(UnlockMethods.asksForRes(only, passphrase, strong, currentProfile?.authPolicy)))
    }
    var opensWith by remember(context, res, currentProfile?.authPolicy) { mutableStateOf(initialOpensWith) }
    var compatMode by remember { mutableStateOf(false) }
    LaunchedEffect(context, currentProfile?.authPolicy) {
        opensWith = withContext(Dispatchers.IO) {
            val only = runCatching { SecurityVault.getInstance(context).isBiometricOnly() }.getOrDefault(false)
            val passphrase = OwnerPassphrase.isSet(context)
            val strong = SecurityEngine.hasStrongBiometric(context)
            compatMode = ProtectionEngine.mode(context) == ProtectionEngine.Mode.COMPATIBILITY
            res.getString(R.string.explain_opens, res.getString(UnlockMethods.asksForRes(only, passphrase, strong, currentProfile?.authPolicy)))
        }
    }
    BioKeySheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        ProtectDialogWindow()
        // The lock switch's "unlocked · Undo" comes up while the sheet stays open: shown here,
        // not behind the sheet's scrim.
        Box {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .rejectObscuredTouches(),
                contentPadding = PaddingValues(bottom = 28.dp)
            ) {
                item {
                    // At the start, as every sheet's title is.
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 28.dp)) {
                        AppIcon(app, 64.dp)
                        Spacer(Modifier.height(12.dp))
                        // The app the sheet is about: its whole name, wrapped where it's long or the text large.
                        Text(
                            app.label,
                            style = MaterialTheme.typography.headlineSmallEmphasized,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() }
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = when {
                                isHomeScreen -> stringResource(R.string.home_screen_note)
                                currentProfile?.enabled == false -> stringResource(R.string.profile_not_locked_while_off, currentProfile.name)
                                !isLocked -> stringResource(R.string.common_not_locked)
                                else -> stringResource((currentProfile?.timeoutMode ?: defaultTimeout).relockPhraseRes)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    // While its profile is off the switch shows what happens (off) and waits:
                    // the app's own choice comes back with the profile.
                    val offProfile = currentProfile?.takeIf { !it.enabled }
                    val locked = isLocked && offProfile == null
                    // What a lock does and doesn't cover: before locking it as much as after.
                    val explain = onExplain?.takeIf { !isHomeScreen }
                    val androidLockAction = onOpenAndroidAppLock?.takeIf { alsoLockedByAndroid }
                    val rowKinds = buildList {
                        add(0) // Lock switch
                        if (explain != null) add(1)
                        if (androidLockAction != null) add(2)
                    }
                    Group(count = rowKinds.size) { row ->
                        when (rowKinds[row]) {
                            1 -> {
                                GroupRow(
                                    index = row,
                                    count = rowKinds.size,
                                    title = stringResource(R.string.explain_row_title),
                                    subtitle = stringResource(R.string.explain_row_text),
                                    icon = Icons.Rounded.Info,
                                    // In place of this sheet, not over it: one sheet, one scrim. This
                                    // one slides away first, then the explanation comes up.
                                    onClick = {
                                        scope.launch { sheetState.hide() }.invokeOnCompletion { cause ->
                                            if (cause == null) {
                                                explain?.invoke()
                                                onDismiss()
                                            }
                                        }
                                    },
                                    // It opens a sheet, as the rows with a chevron in BioKey's settings open theirs.
                                    trailing = {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                )
                            }
                            2 -> {
                                GroupRow(
                                    index = row,
                                    count = rowKinds.size,
                                    title = stringResource(R.string.home_row_also_locked_by_android),
                                    subtitle = stringResource(R.string.profile_also_locked_by_android_summary),
                                    icon = Icons.Rounded.PhonelinkLock,
                                    onClick = {
                                        onDismiss()
                                        androidLockAction?.invoke()
                                    },
                                    trailing = {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                )
                            }
                            else -> {
                                val canChange = offProfile == null && (!isHomeScreen || isLocked)
                                GroupRow(
                                    index = row,
                                    count = rowKinds.size,
                                    title = stringResource(R.string.profile_lock_app),
                                    subtitle = when {
                                        isHomeScreen -> stringResource(R.string.profile_lock_app_home_screen)
                                        offProfile != null -> stringResource(R.string.profile_lock_app_profile_off, offProfile.name)
                                        // What it asks for as BioKey is set: never a way in that's refused.
                                        locked -> opensWith
                                        else -> stringResource(R.string.profile_lock_app_unlocked)
                                    },
                                    icon = if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                    interaction = Modifier.toggleable(value = locked, enabled = canChange, role = Role.Switch, onValueChange = onLockedChange)
                                ) {
                                    BioKeySwitch(checked = locked, onCheckedChange = null, enabled = canChange, checkedIcon = Icons.Rounded.Lock)
                                }
                            }
                        }
                    }
                    if (app.inOtherProfile) {
                        Spacer(Modifier.height(10.dp))
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = GroupInset)
                        ) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Text(
                                    stringResource(R.string.app_options_other_profile_title),
                                    style = MaterialTheme.typography.titleSmallEmphasized
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    stringResource(if (compatMode) R.string.app_options_other_profile_compat else R.string.app_options_other_profile_a11y),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (!isHomeScreen || currentProfile != null) SectionHeader(stringResource(R.string.profile_section))
                }
                // One control for the app's profile: "No profile" is how it leaves one.
                if (!isHomeScreen) {
                    profileChoices(profiles, currentProfile, isLocked, defaultTimeout, onMoveToProfile, onRemoveFromProfile, onNewProfile)
                } else if (currentProfile != null) {
                    // A home screen can't join a profile, only leave the one it's in.
                    item(key = "leave") {
                        Column(Modifier.selectableGroup()) {
                            ProfileChoiceRow(
                                index = 0,
                                count = 2,
                                title = stringResource(R.string.profile_no_profile),
                                subtitle = noProfileSubtitle(currentProfile, isLocked, defaultTimeout),
                                iconKey = NO_PROFILE_ICON,
                                selected = false,
                                onClick = onRemoveFromProfile
                            )
                            ProfileChoiceRow(
                                index = 1,
                                count = 2,
                                title = currentProfile.name,
                                subtitle = profileSubtitle(currentProfile, defaultTimeout),
                                iconKey = currentProfile.iconKey,
                                selected = true,
                                onClick = {}
                            )
                        }
                    }
                }
            }
            BioKeyMessageHost(Modifier.align(Alignment.BottomCenter))
        }
    }
}

/**
 * "No profile"'s second line. In none: the delay it then follows ("Default re-lock delay ·
 * after 5 minutes"). In [currentProfile]: what leaving it does to the app's lock.
 */
@Composable
private fun noProfileSubtitle(currentProfile: SecurityProfile?, isLocked: Boolean, defaultTimeout: LockTimeoutMode): String = when {
    currentProfile == null -> stringResource(
        R.string.profile_no_profile_default,
        stringResource(defaultTimeout.shortLabelRes).replaceFirstChar { it.lowercase() }
    )
    isLocked -> stringResource(R.string.profile_remove_stays_locked)
    else -> stringResource(R.string.profile_remove_stays_unlocked)
}

/**
 * A profile's second line: that it's off, or a re-lock delay of its own. Nothing where it follows
 * the default: the same words under every profile would say nothing.
 */
@Composable
private fun profileSubtitle(profile: SecurityProfile, defaultTimeout: LockTimeoutMode): String? {
    val own = profile.timeoutMode?.takeIf { it != defaultTimeout }
    return when {
        !profile.enabled -> stringResource(R.string.profile_off)
        own != null -> stringResource(own.relockPhraseRes)
        else -> null
    }
}

/**
 * The app's profile: none, one of [profiles], or a new one. Choosing "No profile" takes it out of
 * the one it's in ([onRemoveFromProfile], with its Undo); chosen already, it does nothing.
 */
private fun LazyListScope.profileChoices(
    profiles: List<SecurityProfile>,
    currentProfile: SecurityProfile?,
    isLocked: Boolean,
    defaultTimeout: LockTimeoutMode,
    onMoveToProfile: (String?) -> Unit,
    onRemoveFromProfile: () -> Unit,
    onNewProfile: () -> Unit
) {
    val count = profiles.size + 2
    item(key = "profile_choices") {
        Column(Modifier.selectableGroup()) {
            ProfileChoiceRow(
                index = 0,
                count = count,
                title = stringResource(R.string.profile_no_profile),
                subtitle = noProfileSubtitle(currentProfile, isLocked, defaultTimeout),
                iconKey = NO_PROFILE_ICON,
                selected = currentProfile == null,
                onClick = { if (currentProfile != null) onRemoveFromProfile() }
            )
            profiles.forEachIndexed { i, profile ->
                key(profile.id) {
                    ProfileChoiceRow(
                        index = i + 1,
                        count = count,
                        title = profile.name,
                        subtitle = profileSubtitle(profile, defaultTimeout),
                        iconKey = profile.iconKey,
                        accent = profile.accent,
                        selected = currentProfile?.id == profile.id,
                        onClick = { onMoveToProfile(profile.id) }
                    )
                }
            }
        }
    }
    item {
        Box(Modifier.padding(horizontal = GroupInset).padding(top = GroupGap)) {
            GroupRow(
                index = count - 1,
                count = count,
                title = stringResource(R.string.profile_new),
                icon = Icons.Rounded.Add,
                iconTint = MaterialTheme.colorScheme.onPrimary,
                iconContainer = MaterialTheme.colorScheme.primary,
                onClick = onNewProfile
            )
        }
        Text(
            text = stringResource(R.string.profile_choose_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = GroupInset + 16.dp, end = GroupInset + 16.dp, top = 12.dp)
        )
    }
}

@Composable
private fun ProfileChoiceRow(
    index: Int,
    count: Int,
    title: String,
    subtitle: String?,
    iconKey: String,
    selected: Boolean,
    accent: ProfileAccent = ProfileAccent.DEFAULT,
    onClick: () -> Unit
) {
    Box(Modifier.padding(horizontal = GroupInset).padding(top = if (index == 0) 0.dp else GroupGap)) {
        GroupRow(
            index = index,
            count = count,
            title = title,
            subtitle = subtitle,
            leading = { ProfileBadge(iconKey, 40.dp, active = selected, onContainer = selected, accent = accent) },
            selected = selected,
            onClick = onClick
        ) {
            RadioButton(selected = selected, onClick = null)
        }
    }
}

/**
 * Multi-select picker for adding apps to [profile]: a full-screen page, as Material suggests for
 * a long list with search (and a bottom sheet fights a long list over the overscroll at its end).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AddAppsScreen(
    profile: SecurityProfile,
    installedApps: List<AppItem>,
    /** Every profile, so the list follows any of them gaining apps (auto-sort) while it's open. */
    profiles: List<SecurityProfile>,
    profileOfApp: (String) -> SecurityProfile?,
    lockedApps: Set<String>,
    /** Home screens BioKey never covers: adding one would switch on a lock that does nothing. */
    homeScreens: Set<String>,
    onAdd: (Set<String>) -> Unit,
    onDismiss: () -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf(emptySet<String>()) }
    // Only apps that aren't in any profile yet: an app lives in exactly one profile, and moving
    // it between profiles is done from the app's own options.
    val outside = remember(installedApps, profiles, homeScreens) {
        installedApps.filter { app -> profileOfApp(app.packageName) == null && app.packageName !in homeScreens }
    }
    val trimmedQuery = query.trim()
    val queryLower = trimmedQuery.lowercase()
    val candidates = remember(outside, queryLower) {
        if (queryLower.isEmpty()) outside else outside.filter { queryLower in it.labelLower }
    }
    // An app ticked here that joined another profile meanwhile stays where it is.
    val outsidePackages = remember(outside) { outside.mapTo(HashSet(outside.size)) { it.packageName } }
    val chosen = remember(outsidePackages, selected) {
        if (selected.isEmpty()) emptySet() else selected.filterTo(HashSet()) { it in outsidePackages }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        ProtectDialogWindow()
        EdgeToEdgeDialogBars()
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
                    .rejectObscuredTouches()
            ) {
                TopAppBar(
                    title = {
                        Text(
                            stringResource(R.string.profile_add_to, profile.name),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onDismiss, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.common_close))
                        }
                    },
                    actions = {
                        Button(
                            onClick = { onAdd(chosen) },
                            shapes = ButtonDefaults.shapes(),
                            enabled = chosen.isNotEmpty(),
                            // Its end on the page's margin, as the list's and the search's: the
                            // bar's actions already stand 4 dp in from the edge.
                            modifier = Modifier.padding(end = GroupInset - 4.dp)
                        ) {
                            Text(if (chosen.isEmpty()) stringResource(R.string.profile_add) else stringResource(R.string.profile_add_count, chosen.size))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
                )
                Text(
                    text = stringResource(R.string.profile_add_apps_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = GroupInset + 8.dp)
                )
                SearchPill(query, onChange = { query = it }, modifier = Modifier.padding(horizontal = GroupInset, vertical = 12.dp))
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(start = GroupInset, end = GroupInset, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(GroupGap)
                ) {
                    if (candidates.isEmpty()) {
                        item(key = "none", contentType = "add_app_empty") {
                            Text(
                                text = if (trimmedQuery.isEmpty()) stringResource(R.string.profile_add_none, profile.name)
                                else stringResource(R.string.profile_add_no_match, trimmedQuery),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                    itemsIndexed(candidates, key = { _, app -> app.packageName }, contentType = { _, _ -> "add_app_row" }) { i, app ->
                        val checked = app.packageName in selected
                        GroupRow(
                            index = i,
                            count = candidates.size,
                            title = app.label,
                            // Only what differs is said: most aren't locked yet, and none is in a profile.
                            subtitle = if (app.packageName in lockedApps) stringResource(R.string.profile_locked) else null,
                            leading = { AppIcon(app) },
                            checked = checked,
                            onCheckedChange = {
                                selected = if (it) selected + app.packageName else selected - app.packageName
                            },
                            tintWhenSelected = true
                        ) {
                            Checkbox(checked = checked, onCheckedChange = null)
                        }
                    }
                }
            }
        }
    }
}

/** A full-screen dialog draws under the system bars: give their icons the right contrast. */
@Composable
internal fun EdgeToEdgeDialogBars() {
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    DisposableEffect(view, light) {
        (view.parent as? DialogWindowProvider)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        onDispose { }
    }
}

/**
 * Filled, borderless search field shaped like a pill. Typing counts as using BioKey: the soft
 * keyboard's input never passes through BioKey's own touch handling, so a long search would
 * otherwise hit the idle lock.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SearchPill(query: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val searchApps = stringResource(R.string.profile_search_apps)
    val clearSearch = stringResource(R.string.card_clear)
    TextField(
        value = query,
        onValueChange = {
            LockStateTracker.onOwnAppInteraction()
            onChange(it)
        },
        placeholder = { Text(searchApps) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(24.dp.scaledWithText())) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onChange("") }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Rounded.Close, contentDescription = clearSearch)
                }
            }
        } else null,
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent
        ),
        // Named the way Material's own search field is: the placeholder goes once something is typed.
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .semantics { contentDescription = searchApps }
    )
}
