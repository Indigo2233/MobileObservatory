package com.indigo.mobileobservatory.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.indigo.mobileobservatory.ui.theme.ObservatoryTheme

/**
 * One primary destination of the app shell. The screen layer owns the mapping
 * between these entries and its own tab enum, so navigation stays testable and
 * the components stay free of screen-specific state.
 */
data class ObservatoryNavEntry(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val contentDescription: String = label,
)

/** Thumb-reachable bottom navigation for phones in portrait. */
@Composable
fun ObservatoryBottomBar(
    entries: List<ObservatoryNavEntry>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) {
        Column {
            DividerLine()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                entries.forEach { entry ->
                    BottomBarItem(
                        entry = entry,
                        selected = entry.key == selectedKey,
                        onClick = { onSelect(entry.key) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBarItem(
    entry: ObservatoryNavEntry,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxHeight()
            .clickable(role = Role.Tab) { onClick() }
            .testTag("workspace-${entry.key}")
            .semantics { contentDescription = entry.contentDescription; this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 56.dp, height = if (LocalDensity.current.fontScale > 1.6f) 24.dp else 28.dp)
                .background(
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(50)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = entry.icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = entry.label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

/**
 * Side rail for landscape phones and tablets. [showLabels] is false on compact
 * landscape phones where vertical space is precious, true on tablets.
 */
@Composable
fun ObservatoryNavRail(
    entries: List<ObservatoryNavEntry>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    showLabels: Boolean = true,
    contentInsets: WindowInsets = WindowInsets(0, 0, 0, 0),
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxHeight().testTag("observatory-nav-rail")
    ) {
        BoxWithConstraints(Modifier.windowInsetsPadding(contentInsets)) {
            // Keep the last workspace on screen on short phones, including at 2× text size.
            val tight = maxHeight < 84.dp * entries.size
            Row {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(if (showLabels) ObservatoryTheme.dimens.railWidth else ObservatoryTheme.dimens.railWidthCompact)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = if (tight) 0.dp else 8.dp),
                    verticalArrangement = if (tight) Arrangement.SpaceEvenly else Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    entries.forEach { entry ->
                        RailItem(
                            entry = entry,
                            selected = entry.key == selectedKey,
                            showLabel = showLabels,
                            tight = tight,
                            onClick = { onSelect(entry.key) }
                        )
                    }
                }
                DividerLine(vertical = true)
            }
        }
    }
}

@Composable
private fun RailItem(
    entry: ObservatoryNavEntry,
    tight: Boolean,
    selected: Boolean,
    showLabel: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (showLabel) 64.dp else 52.dp)
            .padding(horizontal = 4.dp)
            .clickable(role = Role.Tab) { onClick() }
            .testTag("workspace-${entry.key}")
            .semantics { contentDescription = entry.contentDescription; this.selected = selected }
            .padding(vertical = if (tight) 0.dp else 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = if (showLabel) 48.dp else 44.dp,
                    // CJK glyph metrics can exceed the requested line height at 200%.
                    height = if (tight && showLabel) 26.dp else 30.dp)
                .background(
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surface,
                    shape = RoundedCornerShape(50)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = entry.icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
        if (showLabel) {
            Text(
                text = entry.label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 13.sp,
                lineHeight = if (tight) 16.sp else 18.sp,
                color = if (selected) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2
            )
        }
    }
}

@Composable
private fun DividerLine(vertical: Boolean = false) {
    val color = ObservatoryTheme.colors.hairline
    if (vertical) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(1.dp)
                .background(color)
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(color)
        )
    }
}
