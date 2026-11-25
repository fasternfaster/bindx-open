package org.bindx.client.ui.sample

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.bindx.client.BindXClient
import org.bindx.client.DiscoveredModel

/**
 * Compact top bar shared by all BindX sample spoke apps:
 * - App title + daemon connection indicator
 * - Model picker dropdown populated from [BindXConnectionState.models]
 * - Refresh button & optional trailing actions (e.g., Clear)
 * - "Open BindX" fallback banner when disconnected or no models are installed
 */
@Composable
fun SampleTopBar(
    title: String,
    connection: BindXConnectionState,
    modifier: Modifier = Modifier,
    modelBadge: (DiscoveredModel) -> String? = { null },
    trailingActions: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    var pickerExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Surface(color = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val dotColor = when {
                        connection.client != null -> Color(0xFF10B981)
                        connection.isConnecting -> Color(0xFFF59E0B)
                        else -> Color(0xFFEF4444)
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    trailingActions()
                    IconButton(
                        onClick = { connection.refreshModels() },
                        enabled = connection.client != null,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh models",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                // Model picker row
                Box(modifier = Modifier.fillMaxWidth()) {
                    val selected = connection.selectedModel
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = connection.models.isNotEmpty()) {
                                pickerExpanded = true
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = when {
                                    selected != null -> selected.displayName
                                    connection.isConnecting -> "Connecting to BindX…"
                                    connection.client == null -> "BindX disconnected"
                                    else -> "No models installed"
                                },
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            val badge = selected?.let(modelBadge)
                            if (!badge.isNullOrBlank()) {
                                Spacer(Modifier.width(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(4.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                ) {
                                    Text(
                                        text = badge,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            Icon(
                                imageVector = Icons.Default.ArrowDropDown,
                                contentDescription = "Select model",
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = pickerExpanded,
                        onDismissRequest = { pickerExpanded = false },
                    ) {
                        connection.models.forEach { model ->
                            val badge = modelBadge(model)
                            DropdownMenuItem(
                                text = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = model.displayName,
                                            fontWeight = if (model.id == selected?.id) FontWeight.Bold else FontWeight.Normal,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (!badge.isNullOrBlank()) {
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = badge,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                        }
                                    }
                                },
                                onClick = {
                                    connection.selectedModel = model
                                    pickerExpanded = false
                                },
                            )
                        }
                    }
                }

                // Fallback banner when runtime is missing, disconnected, or has no models for this modality
                val bannerText = when {
                    !connection.isRuntimeInstalled -> "BindX Runtime not installed."
                    connection.error != null -> connection.error
                    connection.client != null && connection.models.isEmpty() ->
                        "No models installed for this modality. Open BindX Manager to download one."
                    else -> null
                }
                if (bannerText != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bannerText,
                            color = Color(0xFFFCA5A5),
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                if (!BindXClient.openManager(context)) {
                                    BindXClient.openBindX(context)
                                }
                            },
                        ) {
                            Text("Open BindX", fontSize = 11.sp)
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
    }
}
