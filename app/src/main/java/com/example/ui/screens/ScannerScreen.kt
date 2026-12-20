package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.diagnostics.ScanProgress
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.ScanResultItem
import com.example.model.ScannerPreset
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.theme.LocalVortexColors

@Composable
fun ScannerScreen(
    lang: AppLanguage,
    presets: List<ScannerPreset>,
    scanProgress: ScanProgress,
    results: List<ScanResultItem>,
    onStartScan: (ScannerPreset, String, String) -> Unit,
    onStopScan: () -> Unit,
    onApplyResult: (ScanResultItem) -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit
) {
    var selectedPreset by remember { mutableStateOf(presets.first()) }
    var customTargets by remember { mutableStateOf("") }
    var customSni by remember { mutableStateOf("") }

    var verifiedOnly by remember { mutableStateOf(false) }
    var maxRttFilter by remember { mutableIntStateOf(2000) }
    var selectedGroup by remember { mutableStateOf<String?>(null) }

    val availableGroups = remember(results) { results.map { it.group }.distinct() }
    val filteredResults = remember(results, verifiedOnly, maxRttFilter, selectedGroup) {
        results.filter { item ->
            (!verifiedOnly || item.verified) &&
                item.rttMs <= maxRttFilter &&
                (selectedGroup == null || item.group == selectedGroup)
        }.sortedBy { it.rttMs }
    }

    val vxColors = LocalVortexColors.current

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("scanner_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "scanner_header"),
                subtitle = tr(lang, "scanner_subtitle")
            )
        }

        // Preset Picker + Custom Override + Start/Stop Controls
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "presets_section"), icon = Icons.Default.Radar)
                Spacer(Modifier.height(8.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { preset ->
                        val isSelected = selectedPreset.id == preset.id
                        Surface(
                            onClick = { selectedPreset = preset },
                            shape = MaterialTheme.shapes.medium,
                            color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) MaterialTheme.colorScheme.primary else vxColors.cardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("preset_${preset.id}")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = preset.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                                    )
                                    MonoValueText(
                                        text = "${preset.targets.size} IPs · :${preset.port}",
                                        fontSizeSp = 11,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = preset.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = customTargets,
                    onValueChange = { customTargets = it },
                    placeholder = { Text(tr(lang, "custom_targets_hint")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = customSni,
                    onValueChange = { customSni = it },
                    placeholder = { Text(tr(lang, "custom_sni_hint")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (scanProgress.running) {
                        Button(
                            onClick = onStopScan,
                            colors = ButtonDefaults.buttonColors(containerColor = vxColors.coral),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("stop_scan_button")
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_stop_scan"))
                        }
                    } else {
                        Button(
                            onClick = { onStartScan(selectedPreset, customTargets, customSni) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("start_scan_button")
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_start_scan"))
                        }
                    }

                    val best = filteredResults.firstOrNull()
                    if (best != null && !scanProgress.running) {
                        OutlinedButton(
                            onClick = { onApplyResult(best) },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("apply_best_scan_button")
                        ) {
                            Icon(Icons.Default.Bolt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(tr(lang, "btn_apply_best"), maxLines = 1)
                        }
                    }
                }

                if (scanProgress.running || scanProgress.total > 0) {
                    Spacer(Modifier.height(10.dp))
                    val progress = if (scanProgress.total > 0) {
                        scanProgress.completed.toFloat() / scanProgress.total.toFloat()
                    } else 0f
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    MonoValueText(
                        text = "${scanProgress.activePresetName}: ${scanProgress.completed}/${scanProgress.total}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSizeSp = 11
                    )
                }
            }
        }

        // Filters & CSV/JSON Export Row
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = verifiedOnly,
                        onClick = { verifiedOnly = !verifiedOnly },
                        label = { Text(tr(lang, "filter_verified")) },
                        leadingIcon = { Icon(Icons.Default.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    )
                    listOf(150, 300, 800, 2000).forEach { cap ->
                        FilterChip(
                            selected = maxRttFilter == cap,
                            onClick = { maxRttFilter = cap },
                            label = { Text("≤${cap}ms") }
                        )
                    }
                    availableGroups.forEach { grp ->
                        FilterChip(
                            selected = selectedGroup == grp,
                            onClick = { selectedGroup = if (selectedGroup == grp) null else grp },
                            label = { Text(grp) }
                        )
                    }
                }
                if (results.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onExportCsv,
                            modifier = Modifier.testTag("export_csv_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_export_csv"))
                        }
                        OutlinedButton(
                            onClick = onExportJson,
                            modifier = Modifier.testTag("export_json_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_export_json"))
                        }
                    }
                }
            }
        }

        // Results List with Top-10 Highlight Badges
        if (filteredResults.isEmpty()) {
            item {
                BentoCard {
                    Text(
                        text = tr(lang, "scan_empty"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            itemsIndexed(filteredResults, key = { _, item -> item.id }) { idx, item ->
                val isTop10 = idx < 10
                BentoCard(
                    borderColor = if (idx == 0) MaterialTheme.colorScheme.primary else vxColors.cardBorder,
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isTop10) {
                                    StatusPill(
                                        text = tr(lang, "top_10_badge", idx + 1),
                                        accentColor = MaterialTheme.colorScheme.primary,
                                        backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                                        leadingDot = false
                                    )
                                }
                                if (item.tlsVerified) {
                                    StatusPill(
                                        text = tr(lang, "tls_badge"),
                                        accentColor = vxColors.emerald,
                                        backgroundColor = vxColors.emeraldContainer,
                                        leadingDot = false
                                    )
                                }
                                if (item.echSupported) {
                                    StatusPill(
                                        text = tr(lang, "ech_badge"),
                                        accentColor = vxColors.cyan,
                                        backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                                        leadingDot = false
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            MonoValueText(
                                text = item.endpoint,
                                fontSizeSp = 14,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            MonoValueText(
                                text = "SNI: ${item.sni} · HS: ${item.handshakeMs} ms · ${item.group}",
                                fontSizeSp = 11,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        Column(horizontalAlignment = Alignment.End) {
                            MonoValueText(
                                text = "${item.rttMs} ms",
                                fontSizeSp = 15,
                                color = when {
                                    item.rttMs <= 110 -> vxColors.emerald
                                    item.rttMs <= 250 -> vxColors.amber
                                    else -> vxColors.coral
                                }
                            )
                            TextButton(
                                onClick = { onApplyResult(item) },
                                modifier = Modifier.testTag("apply_scan_${idx}")
                            ) {
                                Text(
                                    text = tr(lang, "btn_apply_node"),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
