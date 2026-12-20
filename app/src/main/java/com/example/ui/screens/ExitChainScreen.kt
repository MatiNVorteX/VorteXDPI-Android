package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SyncLock
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.ConnectionState
import com.example.model.PsiphonConfig
import com.example.model.PsiphonProtocol
import com.example.model.TelemetrySnapshot
import com.example.model.VortexRegions
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.theme.LocalVortexColors
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExitChainScreen(
    lang: AppLanguage,
    config: PsiphonConfig,
    telemetry: TelemetrySnapshot,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectRegion: (String) -> Unit,
    onSelectProtocol: (PsiphonProtocol) -> Unit,
    onToggleDirectFallback: (Boolean) -> Unit,
    onChangeMaxRetries: (Int) -> Unit,
    onRunRecovery: () -> Unit
) {
    val vxColors = LocalVortexColors.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("chain_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "chain_header"),
                subtitle = tr(lang, "chain_subtitle")
            )
        }

        // Master Toggle: Exit with Psiphon
        item {
            BentoCard(
                borderColor = if (config.enabled) MaterialTheme.colorScheme.primary else vxColors.cardBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = tr(lang, "psiphon_master_title"),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = tr(lang, "psiphon_master_desc"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = onToggleEnabled,
                        modifier = Modifier.testTag("psiphon_master_switch")
                    )
                }
            }
        }

        // Dynamic Hop Pipeline & Live Upstream Port Sync
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "chain_topology_title"), icon = Icons.Default.Hub)
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HopPill(title = "Device", sub = telemetry.effectiveMode.name, active = true)
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    HopPill(
                        title = "Primary",
                        sub = if (telemetry.upstreamSyncPort > 0) "127.0.0.1:${telemetry.upstreamSyncPort}" else "Dynamic",
                        active = telemetry.state == ConnectionState.CONNECTED || telemetry.state == ConnectionState.RECOVERING
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    HopPill(
                        title = if (config.enabled) "Psiphon (${telemetry.psiphonRegion})" else "Direct",
                        sub = if (config.enabled) telemetry.psiphonProtocol else "Bypass Chain",
                        active = telemetry.psiphonActive
                    )
                }

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = tr(lang, "upstream_sync_label"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        MonoValueText(
                            text = if (telemetry.upstreamSyncPort > 0) {
                                "127.0.0.1:${telemetry.upstreamSyncPort} (Live Bound)"
                            } else {
                                "Allocated dynamically at connect"
                            },
                            fontSizeSp = 12,
                            color = if (telemetry.upstreamSyncPort > 0) vxColors.emerald else MaterialTheme.colorScheme.onSurface
                        )
                    }
                    StatusPill(
                        text = if (telemetry.psiphonActive) "CHAINED" else "STANDBY",
                        accentColor = if (telemetry.psiphonActive) vxColors.emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        backgroundColor = if (telemetry.psiphonActive) vxColors.emeraldContainer else MaterialTheme.colorScheme.surface
                    )
                }
            }
        }

        // Region Selector Grid
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "region_section"), icon = Icons.Default.Public)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    VortexRegions.PSIPHON_REGIONS.forEach { (code, name) ->
                        val selected = config.region == code
                        FilterChip(
                            selected = selected,
                            onClick = { onSelectRegion(code) },
                            label = {
                                Text(
                                    text = if (code == "AUTO") name else "$code · $name",
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                )
                            },
                            modifier = Modifier.testTag("region_chip_$code")
                        )
                    }
                }
            }
        }

        // Transport Profile Selector
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "protocol_section"), icon = Icons.Default.SyncLock)
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PsiphonProtocol.entries.forEach { proto ->
                        FilterChip(
                            selected = config.protocolPreference == proto,
                            onClick = { onSelectProtocol(proto) },
                            label = { Text(proto.label) },
                            modifier = Modifier.testTag("proto_chip_${proto.name}")
                        )
                    }
                }
            }
        }

        // Automatic Handshake Recovery Loop Settings + LKG + Manual Trigger
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "recovery_section"), icon = Icons.Default.Autorenew)
                Spacer(Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr(lang, "direct_fallback_title"),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = tr(lang, "direct_fallback_desc"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = config.allowDirectUpstreamFallback,
                        onCheckedChange = onToggleDirectFallback,
                        modifier = Modifier.testTag("direct_fallback_switch")
                    )
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = tr(lang, "max_retries_label", config.maxRecoveryRetries),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Slider(
                    value = config.maxRecoveryRetries.toFloat(),
                    onValueChange = { onChangeMaxRetries(it.roundToInt()) },
                    valueRange = 1f..8f,
                    steps = 6,
                    modifier = Modifier.testTag("recovery_retries_slider")
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = tr(lang, "lkg_title"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        MonoValueText(
                            text = if (!config.lastKnownGoodRegion.isNullOrBlank()) {
                                "${config.lastKnownGoodRegion} · ${config.lastKnownGoodProtocol ?: "Auto"}"
                            } else {
                                tr(lang, "lkg_none")
                            },
                            fontSizeSp = 12,
                            color = if (!config.lastKnownGoodRegion.isNullOrBlank()) vxColors.emerald else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (telemetry.psiphonRecoveryAttempt > 0) {
                        MonoValueText(
                            text = "${telemetry.psiphonRecoveryAttempt}/${telemetry.psiphonMaxRetries}",
                            fontSizeSp = 12,
                            color = vxColors.amber
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onRunRecovery,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("run_psiphon_recovery_button")
                ) {
                    Icon(Icons.Default.Autorenew, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr(lang, "btn_run_recovery"))
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun HopPill(title: String, sub: String, active: Boolean) {
    val vxColors = LocalVortexColors.current
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (active) MaterialTheme.colorScheme.primary else vxColors.cardBorder
        )
    ) {
        Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                )
                MonoValueText(
                    text = sub,
                    fontSizeSp = 10,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
