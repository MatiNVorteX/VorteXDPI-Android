package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.core.EgressVerificationResult
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.DoctorCheckItem
import com.example.model.DoctorFixAction
import com.example.model.DoctorSeverity
import com.example.model.LogEntry
import com.example.model.LogLevel
import com.example.model.StunProbeReport
import com.example.model.TelemetrySnapshot
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.components.formatBytes
import com.example.ui.theme.LocalVortexColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DoctorScreen(
    lang: AppLanguage,
    telemetry: TelemetrySnapshot,
    egressResult: EgressVerificationResult?,
    egressChecking: Boolean,
    stunReport: StunProbeReport?,
    stunRunning: Boolean,
    doctorChecks: List<DoctorCheckItem>,
    logs: List<LogEntry>,
    onVerifyEgress: () -> Unit,
    onRunStun: () -> Unit,
    onRefreshDoctor: () -> Unit,
    onApplyFix: (DoctorFixAction) -> Unit,
    onCopyLogs: (String) -> Unit,
    onClearLogs: () -> Unit
) {
    val vxColors = LocalVortexColors.current
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("doctor_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "doctor_header"),
                subtitle = tr(lang, "doctor_subtitle")
            )
        }

        // Traffic Summary + Multi-Endpoint Egress Verification Card
        item {
            BentoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "egress_card_title"), icon = Icons.Default.Public)
                    MonoValueText(
                        text = "↓${formatBytes(telemetry.totalDownloadBytes)} ↑${formatBytes(telemetry.totalUploadBytes)}",
                        fontSizeSp = 11,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (egressResult != null) {
                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = if (egressResult.verified) vxColors.emeraldContainer else vxColors.coralContainer,
                        border = BorderStroke(
                            1.dp,
                            (if (egressResult.verified) vxColors.emerald else vxColors.coral).copy(alpha = 0.45f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            MonoValueText(
                                text = egressResult.summary,
                                color = if (egressResult.verified) vxColors.emerald else vxColors.coral,
                                fontSizeSp = 12,
                                maxLines = 2
                            )
                            if (egressResult.egressIp.isNotBlank()) {
                                MonoValueText(
                                    text = "IP: ${egressResult.egressIp} · Mode: ${telemetry.effectiveMode.name}",
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSizeSp = 11
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Button(
                    onClick = onVerifyEgress,
                    enabled = !egressChecking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("verify_egress_button")
                ) {
                    if (egressChecking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(tr(lang, "btn_verify_egress"))
                }
            }
        }

        // RFC 5389 STUN Probe Card
        item {
            BentoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "stun_card_title"), icon = Icons.Default.NetworkCheck)
                    if (stunReport != null) {
                        StatusPill(
                            text = if (stunReport.reachable) "UDP OK" else "BLOCKED",
                            accentColor = if (stunReport.reachable) vxColors.emerald else vxColors.coral,
                            backgroundColor = if (stunReport.reachable) vxColors.emeraldContainer else vxColors.coralContainer
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (stunReport != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MaterialTheme.shapes.medium)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StunKeyValueRow(tr(lang, "stun_reachable"), stunReport.reachable.toString())
                        StunKeyValueRow(tr(lang, "stun_server"), stunReport.server)
                        StunKeyValueRow(tr(lang, "stun_mapped"), stunReport.mappedAddr)
                        StunKeyValueRow(
                            tr(lang, "stun_rtt"),
                            if (stunReport.rttMs >= 0) "${stunReport.rttMs} ms" else "-"
                        )
                        StunKeyValueRow(tr(lang, "stun_nat"), stunReport.natHint)
                        Text(
                            text = stunReport.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedButton(
                    onClick = onRunStun,
                    enabled = !stunRunning,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("run_stun_probe_button")
                ) {
                    if (stunRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.NetworkCheck, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(tr(lang, "btn_run_stun"))
                }
            }
        }

        // System, Split-Tunnel, Routing & DNS Diagnostics with One-Tap Fixes
        item {
            BentoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "doctor_checks_title"), icon = Icons.Default.HealthAndSafety)
                    IconButton(
                        onClick = onRefreshDoctor,
                        modifier = Modifier.testTag("refresh_doctor_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = tr(lang, "btn_run_doctor"),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    doctorChecks.forEach { check ->
                        val (icon, tint) = when (check.severity) {
                            DoctorSeverity.OK -> Icons.Default.CheckCircle to vxColors.emerald
                            DoctorSeverity.WARN -> Icons.Default.Warning to vxColors.amber
                            DoctorSeverity.ERROR -> Icons.Default.Error to vxColors.coral
                        }
                        Surface(
                            shape = MaterialTheme.shapes.medium,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, vxColors.cardBorder)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
                                    Text(
                                        text = check.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = check.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (check.fixAction != DoctorFixAction.NONE) {
                                    Spacer(Modifier.height(4.dp))
                                    OutlinedButton(
                                        onClick = { onApplyFix(check.fixAction) },
                                        modifier = Modifier.testTag("doctor_fix_${check.id}")
                                    ) {
                                        Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(check.fixLabel.ifBlank { "Fix" })
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Live Engine Console Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BentoSectionLabel(text = "${tr(lang, "logs_title")} (${logs.size})", icon = Icons.Default.Terminal)
                Row {
                    IconButton(
                        onClick = {
                            val dump = logs.joinToString("\n") { entry ->
                                "${timeFormat.format(Date(entry.timestampMs))} [${entry.level}/${entry.tag}] ${entry.message}"
                            }
                            onCopyLogs(dump)
                        },
                        modifier = Modifier.testTag("copy_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = tr(lang, "btn_copy_logs"),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    IconButton(
                        onClick = onClearLogs,
                        modifier = Modifier.testTag("clear_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = tr(lang, "btn_clear_logs"),
                            tint = vxColors.coral
                        )
                    }
                }
            }
        }

        if (logs.isEmpty()) {
            item {
                BentoCard {
                    Text(
                        text = tr(lang, "logs_empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(logs.reversed().take(80), key = { it.id }) { entry ->
                val levelColor = when (entry.level) {
                    LogLevel.ERROR -> vxColors.coral
                    LogLevel.WARN -> vxColors.amber
                    LogLevel.INFO -> vxColors.emerald
                    LogLevel.DEBUG -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, vxColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MonoValueText(
                            text = timeFormat.format(Date(entry.timestampMs)),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSizeSp = 10
                        )
                        MonoValueText(
                            text = "[${entry.tag}]",
                            color = levelColor,
                            fontSizeSp = 10
                        )
                        MonoValueText(
                            text = entry.message,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSizeSp = 11,
                            maxLines = 4,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun StunKeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.width(12.dp))
        MonoValueText(
            text = value,
            color = MaterialTheme.colorScheme.onSurface,
            fontSizeSp = 12
        )
    }
}
