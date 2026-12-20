package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Backup
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.DnsConfig
import com.example.model.InstalledAppInfo
import com.example.model.SplitTunnelMode
import com.example.model.ThemeVariant
import com.example.model.VortexSettings
import com.example.model.WarpCredentials
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.theme.LocalVortexColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: VortexSettings,
    warpCredentials: WarpCredentials,
    warpBusy: Boolean,
    installedApps: List<InstalledAppInfo>,
    onSelectLanguage: (AppLanguage) -> Unit,
    onSelectTheme: (ThemeVariant) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onSavePorts: (Int, Int) -> Unit,
    onSelectSplitMode: (SplitTunnelMode) -> Unit,
    onToggleSplitPackage: (String) -> Unit,
    onSaveDns: (DnsConfig) -> Unit,
    onRegisterWarp: () -> Unit,
    onExportWarpWg: () -> Unit,
    onImportWarpJson: (String) -> Unit,
    onAddWarpNode: () -> Unit,
    onExportBackup: () -> Unit,
    onImportBackup: (String) -> Unit
) {
    val lang = settings.language
    val vxColors = LocalVortexColors.current

    var socksPortText by remember(settings.localSocksPort) { mutableStateOf(settings.localSocksPort.toString()) }
    var httpPortText by remember(settings.localHttpPort) { mutableStateOf(settings.localHttpPort.toString()) }
    var primaryDns by remember(settings.dns.primaryDns) { mutableStateOf(settings.dns.primaryDns) }
    var secondaryDns by remember(settings.dns.secondaryDns) { mutableStateOf(settings.dns.secondaryDns) }
    var dohUrl by remember(settings.dns.dohUrl) { mutableStateOf(settings.dns.dohUrl) }

    var showAppsPicker by remember { mutableStateOf(false) }
    var showImportWarpDialog by remember { mutableStateOf(false) }
    var showImportBackupDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "settings_header"),
                subtitle = tr(lang, "settings_subtitle")
            )
        }

        // 1. Language (EN / FA RTL) & Bento Theme Variants
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "sec_appearance"), icon = Icons.Default.Palette)
                Spacer(Modifier.height(10.dp))

                Text(
                    text = tr(lang, "label_language"),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppLanguage.entries.forEach { option ->
                        FilterChip(
                            selected = settings.language == option,
                            onClick = { onSelectLanguage(option) },
                            label = { Text("${option.nativeLabel} (${if (option.isRtl) "RTL" else "LTR"})") },
                            modifier = Modifier.testTag("lang_chip_${option.code}")
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = tr(lang, "label_theme"),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(
                        ThemeVariant.VORTEX_DARK to tr(lang, "theme_vortex_dark"),
                        ThemeVariant.AMOLED_PITCH to tr(lang, "theme_amoled_pitch"),
                        ThemeVariant.SLATE_CONTRAST to tr(lang, "theme_slate_contrast"),
                        ThemeVariant.DAYLIGHT_BENTO to tr(lang, "theme_daylight_bento")
                    ).forEach { (variant, label) ->
                        FilterChip(
                            selected = settings.themeVariant == variant,
                            onClick = { onSelectTheme(variant) },
                            label = { Text(label) },
                            modifier = Modifier.testTag("theme_chip_${variant.id}")
                        )
                    }
                }
            }
        }

        // 2. Tunnel Auto-Reconnect & Local Ports
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "sec_tunnel"), icon = Icons.Default.SettingsEthernet)
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr(lang, "auto_reconnect_title"), style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr(lang, "auto_reconnect_desc"),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = settings.autoReconnect,
                        onCheckedChange = onToggleAutoReconnect,
                        modifier = Modifier.testTag("auto_reconnect_switch")
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = socksPortText,
                        onValueChange = { socksPortText = it.filter(Char::isDigit) },
                        label = { Text(tr(lang, "label_socks_port")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = httpPortText,
                        onValueChange = { httpPortText = it.filter(Char::isDigit) },
                        label = { Text(tr(lang, "label_http_port")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onSavePorts(
                            socksPortText.toIntOrNull() ?: 10808,
                            httpPortText.toIntOrNull() ?: 10809
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("save_ports_button")
                ) {
                    Text(tr(lang, "btn_save"))
                }
            }
        }

        // 3. Per-App Split-Tunneling (PackageManager)
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "sec_split"), icon = Icons.Default.Apps)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = settings.splitTunnel.mode == SplitTunnelMode.BYPASS_SELECTED,
                        onClick = { onSelectSplitMode(SplitTunnelMode.BYPASS_SELECTED) },
                        label = { Text(tr(lang, "split_bypass")) },
                        modifier = Modifier.testTag("split_mode_bypass")
                    )
                    FilterChip(
                        selected = settings.splitTunnel.mode == SplitTunnelMode.ONLY_SELECTED,
                        onClick = { onSelectSplitMode(SplitTunnelMode.ONLY_SELECTED) },
                        label = { Text(tr(lang, "split_only")) },
                        modifier = Modifier.testTag("split_mode_only")
                    )
                }
                Spacer(Modifier.height(10.dp))
                OutlinedButton(
                    onClick = { showAppsPicker = true },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("manage_split_apps_button")
                ) {
                    Icon(Icons.Default.Apps, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(tr(lang, "btn_manage_apps", settings.splitTunnel.selectedPackages.size))
                }
            }
        }

        // 4. DNS & Routing
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "sec_dns"), icon = Icons.Default.Dns)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("1.1.1.1" to "Cloudflare", "8.8.8.8" to "Google", "9.9.9.9" to "Quad9").forEach { (ip, label) ->
                        FilterChip(
                            selected = primaryDns == ip,
                            onClick = { primaryDns = ip },
                            label = { Text("$label ($ip)") }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = primaryDns,
                        onValueChange = { primaryDns = it },
                        label = { Text(tr(lang, "label_primary_dns")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = secondaryDns,
                        onValueChange = { secondaryDns = it },
                        label = { Text(tr(lang, "label_secondary_dns")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = dohUrl,
                    onValueChange = { dohUrl = it },
                    label = { Text(tr(lang, "label_doh")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(tr(lang, "fakedns_title"), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.dns.fakeDnsEnabled,
                        onCheckedChange = {
                            onSaveDns(settings.dns.copy(fakeDnsEnabled = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(tr(lang, "bypass_lan_title"), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = settings.dns.bypassLan,
                        onCheckedChange = {
                            onSaveDns(settings.dns.copy(bypassLan = it))
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = {
                        onSaveDns(
                            settings.dns.copy(
                                primaryDns = primaryDns.trim(),
                                secondaryDns = secondaryDns.trim(),
                                dohUrl = dohUrl.trim()
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("save_dns_button")
                ) {
                    Text(tr(lang, "btn_save"))
                }
            }
        }

        // 5. Cloudflare WARP Account Vault
        item {
            BentoCard(
                borderColor = if (warpCredentials.isConfigured) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                else vxColors.cardBorder
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    BentoSectionLabel(text = tr(lang, "sec_warp"), icon = Icons.Default.VpnKey)
                    StatusPill(
                        text = if (warpCredentials.isConfigured) "KEYSTORE" else "EMPTY",
                        accentColor = if (warpCredentials.isConfigured) vxColors.emerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        backgroundColor = if (warpCredentials.isConfigured) vxColors.emeraldContainer else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (warpCredentials.isConfigured) tr(lang, "warp_status_ready") else tr(lang, "warp_status_empty"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (warpCredentials.isConfigured) {
                    Spacer(Modifier.height(6.dp))
                    MonoValueText(
                        text = "Endpoint: ${warpCredentials.endpoint} · MTU: ${warpCredentials.mtu}",
                        fontSizeSp = 12
                    )
                    MonoValueText(
                        text = "Reserved: [${warpCredentials.reservedBytes.joinToString(",")}] · IPv4: ${warpCredentials.ipv4Address}",
                        fontSizeSp = 11,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = onRegisterWarp,
                    enabled = !warpBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("warp_register_button")
                ) {
                    if (warpBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Default.CloudSync, contentDescription = null)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(tr(lang, "btn_warp_register"))
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = onAddWarpNode, enabled = warpCredentials.isConfigured) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(lang, "btn_warp_create_node"))
                    }
                    OutlinedButton(onClick = onExportWarpWg, enabled = warpCredentials.isConfigured) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(tr(lang, "btn_warp_export"))
                    }
                    OutlinedButton(onClick = { showImportWarpDialog = true }) {
                        Text(tr(lang, "btn_warp_import"))
                    }
                }
            }
        }

        // 6. Portable Backup & Restore
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "sec_backup"), icon = Icons.Default.Backup)
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onExportBackup,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("export_backup_button")
                    ) {
                        Icon(Icons.Default.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(lang, "btn_export_backup"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = { showImportBackupDialog = true },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("import_backup_button")
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr(lang, "btn_import_backup"), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showAppsPicker) {
        SplitTunnelAppsDialog(
            lang = lang,
            apps = installedApps,
            selectedPackages = settings.splitTunnel.selectedPackages.toSet(),
            onTogglePackage = onToggleSplitPackage,
            onDismiss = { showAppsPicker = false }
        )
    }

    if (showImportWarpDialog) {
        JsonPasteDialog(
            title = tr(lang, "btn_warp_import"),
            confirmLabel = tr(lang, "btn_import"),
            cancelLabel = tr(lang, "btn_cancel"),
            onDismiss = { showImportWarpDialog = false },
            onConfirm = { json ->
                onImportWarpJson(json)
                showImportWarpDialog = false
            }
        )
    }

    if (showImportBackupDialog) {
        JsonPasteDialog(
            title = tr(lang, "btn_import_backup"),
            confirmLabel = tr(lang, "btn_import"),
            cancelLabel = tr(lang, "btn_cancel"),
            onDismiss = { showImportBackupDialog = false },
            onConfirm = { json ->
                onImportBackup(json)
                showImportBackupDialog = false
            }
        )
    }
}

@Composable
private fun SplitTunnelAppsDialog(
    lang: AppLanguage,
    apps: List<InstalledAppInfo>,
    selectedPackages: Set<String>,
    onTogglePackage: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    var manualPkg by remember { mutableStateOf("") }

    val filtered = remember(apps, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) apps else apps.filter {
            it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(lang, "dialog_apps_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(tr(lang, "search_apps_hint")) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = manualPkg,
                        onValueChange = { manualPkg = it },
                        placeholder = { Text(tr(lang, "manual_pkg_hint")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            if (manualPkg.isNotBlank()) {
                                onTogglePackage(manualPkg.trim())
                                manualPkg = ""
                            }
                        }
                    ) {
                        Text(tr(lang, "btn_add"))
                    }
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { it.packageName }) { app ->
                        val checked = app.packageName in selectedPackages
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, LocalVortexColors.current.cardBorder),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onTogglePackage(app.packageName) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { onTogglePackage(app.packageName) }
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = app.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    MonoValueText(
                                        text = app.packageName,
                                        fontSizeSp = 10,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text(tr(lang, "btn_done")) }
        }
    )
}

@Composable
private fun JsonPasteDialog(
    title: String,
    confirmLabel: String,
    cancelLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var payload by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = payload,
                onValueChange = { payload = it },
                minLines = 5,
                maxLines = 10,
                placeholder = { Text("{ ... }") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { onConfirm(payload) }, enabled = payload.isNotBlank()) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(cancelLabel) }
        }
    )
}
