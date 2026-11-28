package com.fitnessapp.summary.ui.components

import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.padding(vertical = 8.dp)
    )
}

/**
 * The app's basic readout: one number, what it is, and an optional line of context
 * under it. [accent] tints the emoji chip - the metric colours in the theme are used
 * consistently so a colour means the same thing on every screen.
 */
@Composable
fun MetricCard(
    emoji: String,
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier,
    caption: String? = null,
    unit: String? = null
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        BoxWithConstraints(Modifier.padding(12.dp)) {
            val scale = LocalDensity.current.fontScale
            val compact = maxWidth < (96 * scale).dp
            val numberStyle = when {
                maxWidth < (78 * scale).dp -> MaterialTheme.typography.bodyLarge
                compact -> MaterialTheme.typography.headlineSmall
                else -> MaterialTheme.typography.headlineMedium
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (compact) {
                    MetricIcon(emoji, accent)
                    Text(label, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetricIcon(emoji, accent)
                        Text(label, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f))
                    }
                }
                Text(value, style = numberStyle, color = MaterialTheme.colorScheme.onSurface)
                if (unit != null && value != "-") Text(unit, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                caption?.let { Text(it, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/** A label/value line inside a card, for secondary numbers that don't warrant a tile. */
@Composable
fun StatRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        val stacked = maxWidth < (220 * LocalDensity.current.fontScale).dp
        if (stacked) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(value, style = MaterialTheme.typography.bodyLarge, color = valueColor,
                    textAlign = TextAlign.End, modifier = Modifier.weight(0.85f))
            }
        }
    }
}

/** Card wrapper with a title, used for the grouped sections on the day/week screens. */
@Composable
fun InfoCard(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            content()
        }
    }
}

/**
 * Shown wherever there's genuinely nothing to draw. Says what to do about it rather
 * than just "нет данных" - an empty day is almost always a permissions or sync
 * problem, and a dead end with no next step is the worst version of that.
 */
@Composable
fun EmptyState(
    emoji: String,
    title: String,
    message: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(presentationIcon(emoji), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp)
        )
    }
}

/** Small rounded chip for a status/label. */
@Composable
fun Chip(text: String, color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(color.copy(alpha = 0.15f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            // Metric hues are for graphics; body text needs a higher contrast.
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
fun positiveTextColor():Color=if(MaterialTheme.colorScheme.surface.luminance()>0.5f)
    Color(0xFF166534) else Color(0xFF86EFAC)
@Composable
fun warningTextColor():Color=if(MaterialTheme.colorScheme.surface.luminance()>0.5f)
    Color(0xFF92400E) else Color(0xFFFCD34D)

/** Stable vector artwork; the label is the accessible name, never the decorative icon. */
internal fun presentationIcon(symbol: String): ImageVector = when {
    symbol.startsWith("👟") || symbol.startsWith("🚶") -> Icons.Filled.DirectionsWalk
    symbol.startsWith("🏃") -> Icons.Filled.DirectionsRun
    symbol.startsWith("🚴") || symbol.startsWith("🚵") -> Icons.Filled.DirectionsBike
    symbol.startsWith("🏊") -> Icons.Filled.Pool
    symbol.startsWith("🏋") -> Icons.Filled.FitnessCenter
    symbol.startsWith("📍") -> Icons.Filled.Place
    symbol.startsWith("🔥") -> Icons.Filled.LocalFireDepartment
    symbol.startsWith("❤") || symbol.startsWith("💓") -> Icons.Filled.Favorite
    symbol.startsWith("🌙") -> Icons.Filled.Bedtime
    symbol.startsWith("🟢") -> Icons.Filled.CheckCircle
    symbol.startsWith("⚡") -> Icons.Filled.Bolt
    symbol.startsWith("🔋") -> Icons.Filled.BatteryFull
    symbol.startsWith("⌚") -> Icons.Filled.Watch
    symbol.startsWith("📊") || symbol.startsWith("📈") -> Icons.Filled.Insights
    else -> Icons.Filled.FitnessCenter
}

@Composable
internal fun MetricIcon(symbol: String, accent: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(28.dp).background(accent.copy(alpha = 0.15f), CircleShape),
        contentAlignment = Alignment.Center) {
        Icon(presentationIcon(symbol), contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(18.dp))
    }
}
