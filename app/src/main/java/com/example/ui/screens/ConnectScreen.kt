package com.example.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.ConnectionState
import com.example.model.NativeCoreAvailability
import com.example.model.NativeCoreStatus
import com.example.model.ProxyNode
import com.example.model.TelemetrySnapshot
import com.example.model.TunnelMode
import com.example.model.VortexSettings
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.components.ThroughputSparkline
import com.example.ui.components.formatBytes
import com.example.ui.components.formatDuration
import com.example.ui.components.formatSpeed
import com.example.ui.theme.LocalVortexColors
import kotlinx.coroutines.delay

@Composable
fun ConnectScreen(
    settings: VortexSettings,
    activeNode: ProxyNode?,
    telemetry: TelemetrySnapshot,
    nativeCoreStatus: NativeCoreStatus,
    onToggleConnection: () -> Unit,
    onSelectMode: (TunnelMode) -> Unit,
    onOpenExitChain: () -> Unit,
    onOpenNodes: () -> Unit,
    onCopyText: (String) -> Unit
) {
    val lang = settings.language
    val vxColors = LocalVortexColors.current

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(telemetry.state) {
        while (telemetry.state == ConnectionState.CONNECTED) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val (stateLabel, stateAccent, stateBg) = when (telemetry.state) {
        ConnectionState.CONNECTED -> Triple(tr(lang, "state_connected"), vxColors.emerald, vxColors.emeraldContainer)
        ConnectionState.CONNECTING -> Triple(tr(lang, "state_connecting"), vxColors.amber, vxColors.amberContainer)
        ConnectionState.RECOVERING -> Triple(tr(lang, "state_recovering"), vxColors.amber, vxColors.amberContainer)
        ConnectionState.DISCONNECTING -> Triple(tr(lang, "state_disconnecting"), vxColors.amber, vxColors.amberContainer)
        ConnectionState.ERROR -> Triple(tr(lang, "state_error"), vxColors.coral, vxColors.coralContainer)
        ConnectionState.DISCONNECTED -> Triple(
            tr(lang, "state_disconnected"),
            MaterialTheme.colorScheme.onSurfaceVariant,
            MaterialTheme.colorScheme.surfaceVariant
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("connect_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "connect_header"),
                subtitle = tr(lang, "connect_subtitle"),
                trailing = {
                    StatusPill(
                        text = stateLabel,
                        accentColor = stateAccent,
                        backgroundColor = stateBg,
                        modifier = Modifier.testTag("connection_status_pill")
                    )
                }
            )
        }

        // Hero Connect Card with Atmospheric Background + Animated Power Core
        item {
            HeroConnectCard(
                lang = lang,
                telemetry = telemetry,
                activeNode = activeNode,
                stateAccent = stateAccent,
                onToggleConnection = onToggleConnection
            )
        }

        // Direct Tunnel Mode Selector (Auto / Proxy / TUN) synced with config & status
        item {
            BentoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "mode_label"), icon = Icons.Default.Router)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (telemetry.tunInterfaceActive) {
                            StatusPill(
                                text = tr(lang, "tun_active_badge", telemetry.tunPacketsDrained),
                                accentColor = vxColors.emerald,
                                backgroundColor = vxColors.emeraldContainer,
                                leadingDot = true
                            )
                        }
                        StatusPill(
                            text = "${tr(lang, "mode_synced")}: ${telemetry.effectiveMode.name}",
                            accentColor = MaterialTheme.colorScheme.primary,
                            backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                            leadingDot = false
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(
                        TunnelMode.AUTO to tr(lang, "mode_auto"),
                        TunnelMode.PROXY to tr(lang, "mode_proxy"),
                        TunnelMode.TUN to tr(lang, "mode_tun")
                    ).forEach { (mode, label) ->
                        val selected = settings.tunnelMode == mode
                        Surface(
                            onClick = { onSelectMode(mode) },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("mode_btn_${mode.id}"),
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(
                                1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else vxColors.cardBorder
                            )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Live Throughput & Sparkline Bento Card
        item {
            BentoCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "card_throughput"), icon = Icons.Default.Speed)
                    MonoValueText(
                        text = "↓ ${formatBytes(telemetry.totalDownloadBytes)} · ↑ ${formatBytes(telemetry.totalUploadBytes)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSizeSp = 11
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowDownward,
                            contentDescription = tr(lang, "download_label"),
                            tint = vxColors.emerald,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = tr(lang, "download_label"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            MonoValueText(
                                text = formatSpeed(telemetry.downloadBps),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSizeSp = 15
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ArrowUpward,
                            contentDescription = tr(lang, "upload_label"),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Column {
                            Text(
                                text = tr(lang, "upload_label"),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            MonoValueText(
                                text = formatSpeed(telemetry.uploadBps),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSizeSp = 15
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                ThroughputSparkline(
                    downSamples = telemetry.speedHistoryDownKbps,
                    upSamples = telemetry.speedHistoryUpKbps,
                    downColor = vxColors.emerald,
                    upColor = MaterialTheme.colorScheme.primary
                )
            }
        }

        // 2-Column Bento Telemetry Grid: Local Proxy & Session Flows/Duration
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BentoCard(modifier = Modifier.weight(1f), contentPadding = PaddingValues(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BentoSectionLabel(text = tr(lang, "card_local_proxy"))
                        IconButton(
                            onClick = { onCopyText(telemetry.localSocksAddress) },
                            modifier = Modifier.testTag("copy_local_proxy_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = tr(lang, "btn_copy"),
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Text(
                        text = "SOCKS5",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoValueText(text = telemetry.localSocksAddress, fontSizeSp = 12)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "HTTP",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoValueText(text = telemetry.localHttpAddress, fontSizeSp = 12)
                }

                BentoCard(modifier = Modifier.weight(1f), contentPadding = PaddingValues(14.dp)) {
                    BentoSectionLabel(text = tr(lang, "card_session"), icon = Icons.Default.Timer)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = tr(lang, "duration_label"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoValueText(
                        text = if (telemetry.state == ConnectionState.CONNECTED) {
                            formatDuration(telemetry.connectedSinceEpochMs, nowMs)
                        } else {
                            "00:00:00"
                        },
                        fontSizeSp = 15,
                        color = if (telemetry.state == ConnectionState.CONNECTED) vxColors.emerald else MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = tr(lang, "active_flows"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    MonoValueText(
                        text = "${telemetry.activeConnections}",
                        fontSizeSp = 15
                    )
                }
            }
        }

        // Route Topology (Entry -> Exit) + Quick Psiphon Exit Chain Indicator
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "card_entry_exit"), icon = Icons.Default.Hub)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onOpenNodes() }
                        .padding(12.dp)
                        .testTag("quick_entry_node_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr(lang, "entry_label"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = activeNode?.let { "${it.name} · ${it.host}:${it.port}" } ?: telemetry.entrySummary,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onOpenExitChain() }
                        .padding(12.dp)
                        .testTag("quick_exit_chain_row"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr(lang, "quick_exit_title"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = if (settings.psiphon.enabled) {
                                "${tr(lang, "psiphon_enabled_pill")} · ${telemetry.psiphonRegion} (${telemetry.psiphonProtocol})"
                            } else {
                                telemetry.exitSummary
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    StatusPill(
                        text = if (settings.psiphon.enabled) settings.psiphon.region else tr(lang, "psiphon_off_pill"),
                        accentColor = if (settings.psiphon.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        backgroundColor = if (settings.psiphon.enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                    )
                }
            }
        }

        // Compact Core Runtime / ABI Badge
        item {
            BentoCard(contentPadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Memory,
                        contentDescription = null,
                        tint = if (nativeCoreStatus.availability == NativeCoreAvailability.NATIVE_READY) {
                            vxColors.emerald
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${tr(lang, "core_abi_label")} · ${nativeCoreStatus.primaryAbi}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = nativeCoreStatus.detailMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun HeroConnectCard(
    lang: AppLanguage,
    telemetry: TelemetrySnapshot,
    activeNode: ProxyNode?,
    stateAccent: Color,
    onToggleConnection: () -> Unit
) {
    val isConnected = telemetry.state == ConnectionState.CONNECTED
    val isBusy = telemetry.state == ConnectionState.CONNECTING || telemetry.state == ConnectionState.RECOVERING
    val buttonBg by animateColorAsState(
        targetValue = when {
            isConnected -> LocalVortexColors.current.emerald
            isBusy -> LocalVortexColors.current.amber
            else -> MaterialTheme.colorScheme.primary
        },
        label = "power_btn_color"
    )

    val pulse = rememberInfiniteTransition(label = "connect_pulse")
    val ringScale by pulse.animateFloat(
        initialValue = 1.0f,
        targetValue = if (isBusy || isConnected) 1.18f else 1.02f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (isBusy) 900 else 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "ring_scale"
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            width = 1.2.dp,
            color = if (isConnected) LocalVortexColors.current.emerald.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
        )
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(id = R.drawable.img_vortex_hero_bg_1797791282505),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .matchParentSize()
                    .alpha(if (LocalVortexColors.current.isDark) 0.34f else 0.12f)
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.65f)
                            )
                        )
                    )
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (isConnected) Icons.Default.Security else Icons.Default.Bolt,
                            contentDescription = null,
                            tint = stateAccent,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = activeNode?.name ?: "Direct Local Relay",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = telemetry.statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isBusy && telemetry.fallbackStage.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        MonoValueText(
                            text = "${tr(lang, "fallback_stage_label")} #${telemetry.fallbackAttempt}: ${telemetry.fallbackStage}",
                            color = LocalVortexColors.current.amber,
                            fontSizeSp = 11
                        )
                    }
                    if (telemetry.egressIp.isNotBlank()) {
                        Spacer(Modifier.height(6.dp))
                        val flowSuffix = if (telemetry.verifiedBytesIn > 0L || telemetry.verifiedBytesOut > 0L) {
                            " · ↓${formatBytes(telemetry.verifiedBytesIn)} ↑${formatBytes(telemetry.verifiedBytesOut)}"
                        } else ""
                        MonoValueText(
                            text = "Egress: ${telemetry.egressIp}$flowSuffix",
                            color = if (telemetry.egressVerified) LocalVortexColors.current.emerald else LocalVortexColors.current.amber,
                            fontSizeSp = 11
                        )
                    }
                    if (!telemetry.lastError.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = telemetry.lastError,
                            style = MaterialTheme.typography.bodySmall,
                            color = LocalVortexColors.current.coral,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.width(12.dp))

                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .scale(ringScale)
                            .clip(CircleShape)
                            .background(buttonBg.copy(alpha = 0.16f))
                    )
                    Surface(
                        onClick = onToggleConnection,
                        modifier = Modifier
                            .size(78.dp)
                            .testTag("primary_connect_button"),
                        shape = CircleShape,
                        color = buttonBg,
                        shadowElevation = 8.dp
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PowerSettingsNew,
                                contentDescription = if (isConnected) tr(lang, "btn_disconnect") else tr(lang, "btn_connect"),
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                            Text(
                                text = when {
                                    isConnected -> tr(lang, "btn_disconnect")
                                    isBusy -> tr(lang, "btn_connecting")
                                    else -> tr(lang, "btn_connect")
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = Color.White,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
