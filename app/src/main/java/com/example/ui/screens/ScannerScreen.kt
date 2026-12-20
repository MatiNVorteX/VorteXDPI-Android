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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Shield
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.diagnostics.ScanProgress
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.ScanOptions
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
    onStartScan: (ScannerPreset, ScanOptions) -> Unit,
    onStopScan: () -> Unit,
    onApplyResult: (ScanResultItem) -> Unit,
    onExportCsv: () -> Unit,
    onExportJson: () -> Unit
) {
    var selectedPreset by remember { mutableStateOf(presets.first()) }
    var customTargets by remember { mutableStateOf("") }
    var customSni by remember { mutableStateOf("") }
    var customPortText by remember { mutableStateOf("") }

    var concurrency by remember { mutableIntStateOf(presets.first().maxConcurrency) }
    var timeoutMs by remember { mutableIntStateOf(presets.first().timeoutMs) }
    var probesPerTarget by remember { mutableIntStateOf(presets.first().probesPerTarget) }

    var verifiedOnly by remember { mutableStateOf(false) }
    var maxRttFilter by remember { mutableIntStateOf(10_000) }
    var selectedGroup by remember { mutableStateOf<String?>(null) }

    val availableGroups = remember(results) { results.map { it.group }.distinct() }
    val filteredResults = remember(results, verifiedOnly, maxRttFilter, selectedGroup) {
        results.filter { item ->
            val rttPasses = if (maxRttFilter >= 10_000) true else item.rttMs in 1..maxRttFilter
            (!verifiedOnly || item.verified) &&
                rttPasses &&
                (selectedGroup == null || item.group == selectedGroup)
        }.sortedWith(
            compareByDescending<ScanResultItem> { it.verified }
                .thenByDescending { it.successRatePercent }
                .thenBy { if (it.rttMs > 0) it.rttMs else Int.MAX_VALUE }
        )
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

        // Preset Picker + Tuning Options + Custom Override + Start/Stop Controls
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "presets_section"), icon = Icons.Default.Radar)
                Spacer(Modifier.height(8.dp))

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    presets.forEach { preset ->
                        val isSelected = selectedPreset.id == preset.id
                        Surface(
                            onClick = {
                                selectedPreset = preset
                                concurrency = preset.maxConcurrency
                                timeoutMs = preset.timeoutMs
                                probesPerTarget = preset.probesPerTarget
                            },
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
                                        color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    MonoValueText(
                                        text = "${preset.defaultProtocol.badge} · :${preset.port}",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("scanner_custom_targets_input")
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customSni,
                        onValueChange = { customSni = it },
                        placeholder = { Text(tr(lang, "custom_sni_hint")) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1.7f)
                            .testTag("scanner_custom_sni_input")
                    )
                    OutlinedTextField(
                        value = customPortText,
                        onValueChange = { raw ->
                            customPortText = raw.filter(Char::isDigit).take(5)
                        },
                        placeholder = { Text(tr(lang, "custom_port_hint")) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("scanner_custom_port_input")
                    )
                }

                Spacer(Modifier.height(10.dp))

                // Concurrency / Timeout / Probe count tuning chips
                Text(
                    text = "${tr(lang, "scan_concurrency_label")}: $concurrency",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(4, 6, 8, 12).forEach { value ->
                        FilterChip(
                            selected = concurrency == value,
                            onClick = { concurrency = value },
                            label = { Text("$value×") },
                            modifier = Modifier.testTag("scan_conc_$value")
                        )
                    }
                }

                Text(
                    text = "${tr(lang, "scan_timeout_label")}: ${timeoutMs}ms · ${tr(lang, "scan_probes_label")}: $probesPerTarget",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(1500, 2500, 4000).forEach { ms ->
                        FilterChip(
                            selected = timeoutMs == ms,
                            onClick = { timeoutMs = ms },
                            label = { Text("${ms}ms") },
                            modifier = Modifier.testTag("scan_timeout_$ms")
                        )
                    }
                    listOf(1, 2, 3, 4).forEach { count ->
                        FilterChip(
                            selected = probesPerTarget == count,
                            onClick = { probesPerTarget = count },
                            label = { Text("${count}p") },
                            modifier = Modifier.testTag("scan_probes_$count")
                        )
                    }
                }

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
                            onClick = {
                                val parsedPort = customPortText.toIntOrNull()?.takeIf { it in 1..65535 }
                                onStartScan(
                                    selectedPreset,
                                    ScanOptions(
                                        concurrency = concurrency,
                                        timeoutMs = timeoutMs,
                                        probesPerTarget = probesPerTarget,
                                        customTargets = customTargets,
                                        customSni = customSni,
                                        customPort = parsedPort
                                    )
                                )
                            },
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

                    val best = filteredResults.firstOrNull { it.verified } ?: filteredResults.firstOrNull()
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
                    Spacer(Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MonoValueText(
                            text = "${scanProgress.completed}/${scanProgress.total} · ${scanProgress.verifiedCount} ✓",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSizeSp = 11
                        )
                        StatusPill(
                            text = if (scanProgress.protectedByVpnService) {
                                tr(lang, "scan_vpn_protected")
                            } else {
                                tr(lang, "scan_direct_socket")
                            },
                            accentColor = if (scanProgress.protectedByVpnService) vxColors.emerald else vxColors.cyan,
                            backgroundColor = if (scanProgress.protectedByVpnService) vxColors.emeraldContainer else MaterialTheme.colorScheme.surfaceVariant,
                            leadingDot = false
                        )
                    }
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
                        selected = !verifiedOnly && selectedGroup == null && maxRttFilter >= 10_000,
                        onClick = {
                            verifiedOnly = false
                            selectedGroup = null
                            maxRttFilter = 10_000
                        },
                        label = { Text(tr(lang, "filter_all")) },
                        modifier = Modifier.testTag("filter_all_chip")
                    )
                    FilterChip(
                        selected = verifiedOnly,
                        onClick = { verifiedOnly = !verifiedOnly },
                        label = { Text(tr(lang, "filter_verified")) },
                        leadingIcon = { Icon(Icons.Default.Verified, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("filter_verified_chip")
                    )
                    listOf(150, 300, 800, 2000).forEach { cap ->
                        FilterChip(
                            selected = maxRttFilter == cap,
                            onClick = { maxRttFilter = if (maxRttFilter == cap) 10_000 else cap },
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
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("export_csv_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_export_csv"))
                        }
                        OutlinedButton(
                            onClick = onExportJson,
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("export_json_button")
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(tr(lang, "btn_export_json"))
                        }
                    }
                }
            }
        }

        // Results List with Top-10 Highlight Badges & Multi-Stage Telemetry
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
                val isTop10 = idx < 10 && item.verified
                BentoCard(
                    borderColor = when {
                        idx == 0 && item.verified -> MaterialTheme.colorScheme.primary
                        item.verified -> vxColors.emerald.copy(alpha = 0.45f)
                        else -> vxColors.cardBorder
                    },
                    contentPadding = PaddingValues(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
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
                                StatusPill(
                                    text = item.protocolHint.ifBlank { item.group },
                                    accentColor = if (item.verified) vxColors.emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                                    backgroundColor = if (item.verified) vxColors.emeraldContainer else MaterialTheme.colorScheme.surfaceVariant,
                                    leadingDot = false
                                )
                                if (item.tlsVerified) {
                                    StatusPill(
                                        text = item.tlsVersion.ifBlank { tr(lang, "tls_badge") },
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
                                text = "${item.probesPassed}/${item.probesTotal} (${item.successRatePercent}%) · ${item.probeStage.ifBlank { item.group }} · HS ${item.handshakeMs}ms",
                                fontSizeSp = 11,
                                color = if (item.successRatePercent >= 100) vxColors.emerald else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val alpnSuffix = if (item.alpnProtocol.isNotBlank()) " · ALPN ${item.alpnProtocol}" else ""
                            MonoValueText(
                                text = "SNI: ${item.sni}$alpnSuffix",
                                fontSizeSp = 11,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (item.echDetail.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Shield,
                                        contentDescription = null,
                                        tint = if (item.echSupported) vxColors.cyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Text(
                                        text = item.echDetail,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (item.echSupported) vxColors.cyan else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (!item.errorMessage.isNullOrBlank()) {
                                Text(
                                    text = item.errorMessage,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (item.verified) vxColors.amber else vxColors.coral,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))
                        Column(horizontalAlignment = Alignment.End) {
                            MonoValueText(
                                text = if (item.rttMs > 0) "${item.rttMs} ms" else "FAIL",
                                fontSizeSp = 15,
                                color = when {
                                    item.rttMs <= 0 -> vxColors.coral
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
