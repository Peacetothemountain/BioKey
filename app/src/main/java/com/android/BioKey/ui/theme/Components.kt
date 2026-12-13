package com.android.BioKey.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * BioKey's building blocks, built on Material 3 Expressive (1.5.0): content sits in segmented
 * rounded groups whose rows morph shape on interaction (large outer corners, tight inner corners
 * separated by ListItemDefaults.SegmentedGap), with emphasized section headers above each group.
 */

/** Horizontal inset of groups from the screen edge. */
val GroupInset = 16.dp

/**
 * Widest a list or page gets: a phone uses its whole width; an unfolded foldable (about 790dp), a
 * tablet or landscape gets this, centred, so a switch stays near what it switches.
 */
val MaxContentWidth = 600.dp
private val OuterCorner = 24.dp
private val InnerCorner = 6.dp
/** Gap between rows inside a group (Material 3 Expressive SegmentedGap). */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
val GroupGap = ListItemDefaults.SegmentedGap

/**
 * A size that grows with the user's font size, up to 1.5×, so an icon keeps up with the text
 * beside it at large text; exactly itself at 100%.
 */
@Composable
fun Dp.scaledWithText(): Dp = this * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

/** Between the parts of a line ("Finance · unlocked now"): the dot stays with the word before it. */
const val SEPARATOR = " · "

/** Shape of row [index] of [count] in a group: round outer corners, tight inner ones. */
fun groupShape(index: Int, count: Int): Shape = RoundedCornerShape(
    topStart = if (index == 0) OuterCorner else InnerCorner,
    topEnd = if (index == 0) OuterCorner else InnerCorner,
    bottomStart = if (index == count - 1) OuterCorner else InnerCorner,
    bottomEnd = if (index == count - 1) OuterCorner else InnerCorner
)

/** Material 3 Expressive morphing shapes for segmented row [index] of [count]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun segmentedGroupShapes(index: Int, count: Int): ListItemShapes =
    ListItemDefaults.segmentedShapes(index = index, count = count)

/** Colour of group rows: one step up from the page (or from a sheet, which sets [LocalGroupColor]). */
val groupColor: Color
    @Composable get() = LocalGroupColor.current.takeIf { it != Color.Unspecified } ?: MaterialTheme.colorScheme.surfaceContainer

/** Group rows' colour where they sit on something other than the page: a dark sheet's ([BioKeySheet]). */
val LocalGroupColor = androidx.compose.runtime.staticCompositionLocalOf { Color.Unspecified }

/** Section title above a group; a heading for screen readers, so they can jump between sections. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, top: Dp = SectionHeaderTop) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = color,
        modifier = modifier
            .semantics { heading() }
            .padding(start = GroupInset + 16.dp, end = GroupInset + 16.dp, top = top, bottom = 10.dp)
    )
}

/** The air above a [SectionHeader], after a group of rows. */
val SectionHeaderTop = 24.dp

/**
 * The air above a [SectionHeader] right under something with a touch margin of its own (home's
 * profile chips, drawn 32 dp high in a 48-dp target): the margin already gives 8 dp of it, so the
 * gap looks like the page's other section gaps.
 */
val SectionHeaderTopAfterChips = 12.dp

/** A static group of rows; each row receives its position for [GroupRow]. */
@Composable
fun Group(
    count: Int,
    modifier: Modifier = Modifier,
    row: @Composable (index: Int) -> Unit
) {
    Column(
        modifier = modifier.padding(horizontal = GroupInset),
        verticalArrangement = Arrangement.spacedBy(GroupGap)
    ) {
        repeat(count) { row(it) }
    }
}

/**
 * Material 3 Expressive switch: shows a thumb glyph ([checkedIcon]) when checked so on/off reads
 * by shape as well as colour and position.
 */
@Composable
fun BioKeySwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    checkedIcon: ImageVector = Icons.Rounded.Check
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        enabled = enabled,
        thumbContent = if (checked) {
            { Icon(checkedIcon, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }
        } else null,
        modifier = modifier
    )
}

/**
 * One row of a Material 3 Expressive segmented group: optional leading icon badge, title and
 * supporting text, trailing content.
 *
 * Pass [onClick] (+ optional [onLongClick]) for clickable rows, [selected] + [onClick] for radio
 * choice rows (which morph container colour and shape when chosen), or [checked] + [onCheckedChange]
 * for toggle/checkbox rows. [interaction] remains supported when a caller supplies custom
 * toggleable/selectable modifiers (e.g. Role.Switch on Settings rows).
 *
 * [stateDescription] is what screen readers say of the row's state ("Done") where only its look
 * shows it; the row is then one stop, tappable or not.
 */
@Composable
fun GroupRow(
    index: Int,
    count: Int,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    iconContainer: Color = MaterialTheme.colorScheme.secondaryContainer,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    selected: Boolean? = null,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true,
    tintWhenSelected: Boolean = true,
    interaction: Modifier = Modifier,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    stateDescription: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) = GroupRow(
    index = index, count = count, title = title, modifier = modifier,
    subtitle = subtitle?.let(::AnnotatedString),
    icon = icon, iconTint = iconTint, iconContainer = iconContainer, leading = leading,
    onClick = onClick, onLongClick = onLongClick, onLongClickLabel = onLongClickLabel,
    selected = selected, checked = checked, onCheckedChange = onCheckedChange,
    enabled = enabled, tintWhenSelected = tintWhenSelected,
    interaction = interaction, subtitleColor = subtitleColor, stateDescription = stateDescription, trailing = trailing
)

/**
 * [GroupRow] with a styled [subtitle]: a part of it in a colour of its own ("unlocked now") over
 * [subtitleColor] for the rest.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GroupRow(
    index: Int,
    count: Int,
    title: String,
    subtitle: AnnotatedString?,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    iconTint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    iconContainer: Color = MaterialTheme.colorScheme.secondaryContainer,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    selected: Boolean? = null,
    checked: Boolean? = null,
    onCheckedChange: ((Boolean) -> Unit)? = null,
    enabled: Boolean = true,
    tintWhenSelected: Boolean = true,
    interaction: Modifier = Modifier,
    subtitleColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    stateDescription: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    val shapes = segmentedGroupShapes(index, count)
    val baseContainer = groupColor
    val scheme = MaterialTheme.colorScheme
    val isActiveSelection = (selected == true || checked == true) && tintWhenSelected
    val colors = ListItemDefaults.segmentedColors(
        containerColor = baseContainer,
        contentColor = scheme.onSurface,
        supportingContentColor = subtitleColor,
        selectedContainerColor = if (tintWhenSelected) scheme.secondaryContainer else baseContainer,
        selectedContentColor = if (tintWhenSelected) scheme.onSecondaryContainer else scheme.onSurface,
        selectedSupportingContentColor = if (tintWhenSelected) scheme.onSecondaryContainer.copy(alpha = 0.85f) else subtitleColor,
        disabledContainerColor = baseContainer
    )
    val described = if (stateDescription != null) {
        modifier.semantics(mergeDescendants = true) { this.stateDescription = stateDescription }
    } else modifier
    val contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)
    val titleLines = if (LocalDensity.current.fontScale >= 1.3f) 8 else 2
    val effectiveSubtitleColor = if (isActiveSelection) scheme.onSecondaryContainer.copy(alpha = 0.85f) else subtitleColor

    val leadingSlot: (@Composable () -> Unit)? = when {
        leading != null -> leading
        icon != null -> { { IconBadge(icon, iconTint, iconContainer, size = 40.dp.scaledWithText()) } }
        else -> null
    }
    val supportingSlot: (@Composable () -> Unit)? = if (!subtitle.isNullOrEmpty()) {
        { Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = effectiveSubtitleColor) }
    } else null
    val trailingSlot: (@Composable () -> Unit)? = if (trailing != null) {
        { Row(verticalAlignment = Alignment.CenterVertically, content = trailing) }
    } else null
    val titleSlot: @Composable () -> Unit = {
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = titleLines, overflow = TextOverflow.Ellipsis)
    }

    when {
        interaction != Modifier -> {
            // Custom interaction modifier (e.g. Role.Switch toggleable): preserve exact semantics & shape.
            Surface(shape = shapes.shape, color = baseContainer, modifier = described.fillMaxWidth()) {
                Row(
                    modifier = interaction
                        .fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (leadingSlot != null) {
                        leadingSlot()
                        Spacer(Modifier.width(16.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        titleSlot()
                        if (supportingSlot != null) supportingSlot()
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(12.dp))
                        trailing()
                    }
                }
            }
        }
        selected != null && onClick != null -> {
            SegmentedListItem(
                selected = selected,
                onClick = onClick,
                shapes = shapes,
                modifier = described.fillMaxWidth().heightIn(min = 64.dp),
                enabled = enabled,
                leadingContent = leadingSlot,
                trailingContent = trailingSlot,
                supportingContent = supportingSlot,
                verticalAlignment = Alignment.CenterVertically,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                colors = colors,
                contentPadding = contentPadding,
                content = titleSlot
            )
        }
        checked != null && onCheckedChange != null -> {
            SegmentedListItem(
                checked = checked,
                onCheckedChange = onCheckedChange,
                shapes = shapes,
                modifier = described.fillMaxWidth().heightIn(min = 64.dp),
                enabled = enabled,
                leadingContent = leadingSlot,
                trailingContent = trailingSlot,
                supportingContent = supportingSlot,
                verticalAlignment = Alignment.CenterVertically,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                colors = colors,
                contentPadding = contentPadding,
                content = titleSlot
            )
        }
        onClick != null -> {
            SegmentedListItem(
                onClick = onClick,
                shapes = shapes,
                modifier = described.fillMaxWidth().heightIn(min = 64.dp),
                enabled = enabled,
                leadingContent = leadingSlot,
                trailingContent = trailingSlot,
                supportingContent = supportingSlot,
                verticalAlignment = Alignment.CenterVertically,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                colors = colors,
                contentPadding = contentPadding,
                content = titleSlot
            )
        }
        else -> {
            SegmentedListItem(
                shapes = shapes,
                modifier = described.fillMaxWidth().heightIn(min = 64.dp),
                enabled = enabled,
                leadingContent = leadingSlot,
                trailingContent = trailingSlot,
                supportingContent = supportingSlot,
                verticalAlignment = Alignment.CenterVertically,
                colors = colors,
                contentPadding = contentPadding,
                content = titleSlot
            )
        }
    }
}

/** Icon in a tonal circle, as used at the start of group rows. */
@Composable
fun IconBadge(
    icon: ImageVector,
    tint: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    size: Dp = 40.dp
) {
    Box(
        modifier = Modifier
            .size(size)
            .background(container, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.55f))
    }
}
