package com.kgjr.remotecam.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kgjr.remotecam.ui.theme.Radius
import com.kgjr.remotecam.ui.theme.RcColors
import com.kgjr.remotecam.ui.theme.Sizes
import com.kgjr.remotecam.ui.theme.Space
import kotlin.math.roundToInt

enum class Tone(val color: Color) {
    Info(RcColors.Accent),
    Success(RcColors.Success),
    Warning(RcColors.Warning),
    Danger(RcColors.Danger),
    Live(RcColors.Live),
    Neutral(RcColors.TextMuted),
}

@Composable
fun RcCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    trailing: @Composable (RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(Radius.lg)
            .background(RcColors.SurfaceRaised)
            .border(1.dp, RcColors.Outline, Radius.lg)
            .padding(Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        if (title != null || trailing != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    color = RcColors.TextPrimary,
                    modifier = Modifier.weight(1f),
                )
                trailing?.invoke(this)
            }
        }
        content()
    }
}

@Composable
fun Hint(text: String, color: Color = RcColors.TextSecondary) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
fun SectionLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = RcColors.TextMuted)
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(modifier.size(Sizes.dot).background(color, CircleShape))
}

@Composable
fun StatusChip(text: String, tone: Tone) {
    Row(
        modifier = Modifier
            .clip(Radius.pill)
            .background(tone.color.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(tone.color, Modifier.size(6.dp))
        Spacer(Modifier.width(6.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = tone.color, maxLines = 1)
    }
}

@Composable
fun OverlayPill(text: String, modifier: Modifier = Modifier, dot: Color? = null) {
    Row(
        modifier = modifier
            .clip(Radius.pill)
            .background(RcColors.Scrim)
            .border(1.dp, RcColors.Outline, Radius.pill)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            StatusDot(dot)
            Spacer(Modifier.width(Space.sm))
        }
        Text(text, style = MaterialTheme.typography.labelMedium, color = RcColors.TextPrimary, maxLines = 1)
    }
}

@Composable
fun InfoRow(label: String, value: String, tone: Tone) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(tone.color)
        Spacer(Modifier.width(Space.md))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = RcColors.TextSecondary)
        Spacer(Modifier.width(Space.md))
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            color = RcColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    danger: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.height(Sizes.control),
        shape = Radius.md,
        contentPadding = PaddingValues(horizontal = Space.lg),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (danger) RcColors.Danger else RcColors.Accent,
            contentColor = if (danger) RcColors.OnDanger else RcColors.OnAccent,
            disabledContainerColor = RcColors.SurfaceHigh,
            disabledContentColor = RcColors.TextMuted,
        ),
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = RcColors.TextSecondary)
            Spacer(Modifier.width(10.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(Sizes.control),
        shape = Radius.md,
        border = BorderStroke(1.dp, if (enabled) RcColors.OutlineStrong else RcColors.Outline),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = RcColors.TextPrimary,
            disabledContentColor = RcColors.TextMuted,
        ),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, tone: Tone = Tone.Info) {
    TextButton(onClick = onClick, colors = ButtonDefaults.textButtonColors(contentColor = tone.color)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
fun RcTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    isPassword: Boolean = false,
    enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null,
) {
    var revealed by rememberSaveable { mutableStateOf(false) }
    val masked = isPassword && !revealed
    val trailingContent: (@Composable () -> Unit)? = when {
        trailing != null -> trailing
        isPassword -> {
            {
                TextButton(onClick = { revealed = !revealed }, enabled = enabled) {
                    Text(
                        if (revealed) "Hide" else "Show",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (enabled) RcColors.AccentText else RcColors.TextMuted,
                    )
                }
            }
        }
        else -> null
    }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        modifier = modifier.fillMaxWidth(),
        shape = Radius.md,
        trailingIcon = trailingContent,
        visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (isPassword) KeyboardType.Password else KeyboardType.Text),
        textStyle = MaterialTheme.typography.bodyLarge,
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = RcColors.TextPrimary,
            unfocusedTextColor = RcColors.TextPrimary,
            disabledTextColor = RcColors.TextMuted,
            focusedContainerColor = RcColors.SurfaceHigh,
            unfocusedContainerColor = RcColors.SurfaceHigh,
            disabledContainerColor = RcColors.Surface,
            focusedBorderColor = RcColors.Accent,
            unfocusedBorderColor = RcColors.Outline,
            focusedLabelColor = RcColors.Accent,
            unfocusedLabelColor = RcColors.TextSecondary,
            focusedTrailingIconColor = RcColors.Accent,
            unfocusedTrailingIconColor = RcColors.TextSecondary,
            cursorColor = RcColors.Accent,
        ),
    )
}

@Composable
fun InlineProgress(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = RcColors.Accent)
        Spacer(Modifier.width(Space.md))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = RcColors.TextPrimary)
    }
}

@Composable
fun Notice(text: String, tone: Tone = Tone.Warning) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Radius.md)
            .background(tone.color.copy(alpha = 0.10f))
            .border(1.dp, tone.color.copy(alpha = 0.25f), Radius.md)
            .padding(horizontal = Space.md, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        StatusDot(tone.color, Modifier.padding(top = 5.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = RcColors.TextPrimary)
    }
}

@Composable
fun SegmentedTabs(tabs: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(Radius.md)
            .background(RcColors.Surface)
            .border(1.dp, RcColors.Outline, Radius.md)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        tabs.forEachIndexed { index, label ->
            val active = index == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(Radius.sm)
                    .background(if (active) RcColors.AccentContainer else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) RcColors.AccentText else RcColors.TextSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun <T> ChoiceGrid(
    items: List<T>,
    selected: T?,
    label: (T) -> String,
    hint: (T) -> String,
    onClick: (T) -> Unit,
    columns: Int = 2,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        items.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                row.forEach { item ->
                    ChoiceTile(label(item), hint(item), item == selected, { onClick(item) }, Modifier.weight(1f))
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ChoiceTile(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Column(
        modifier = modifier
            .clip(Radius.md)
            .background(if (selected) RcColors.AccentContainer else RcColors.SurfaceHigh)
            .border(1.dp, if (selected) RcColors.Accent else RcColors.Outline, Radius.md)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.md, vertical = 10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = if (selected) RcColors.AccentText else RcColors.TextPrimary)
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = RcColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun SettingSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = RcColors.TextSecondary, modifier = Modifier.weight(1f))
            Text("${(value * 100).roundToInt()}", style = MaterialTheme.typography.labelMedium, color = RcColors.TextPrimary)
        }
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = RcColors.Accent,
                activeTrackColor = RcColors.Accent,
                inactiveTrackColor = RcColors.SurfaceHigh,
            ),
        )
    }
}
