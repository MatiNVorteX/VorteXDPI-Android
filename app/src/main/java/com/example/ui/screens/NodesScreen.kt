package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RssFeed
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.NodeUriParser
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.NodeProtocol
import com.example.model.ProxyNode
import com.example.model.SubscriptionItem
import com.example.ui.components.BentoCard
import com.example.ui.components.BentoScreenHeader
import com.example.ui.components.BentoSectionLabel
import com.example.ui.components.MonoValueText
import com.example.ui.components.StatusPill
import com.example.ui.theme.LocalVortexColors

@Composable
fun NodesScreen(
    lang: AppLanguage,
    activeNodeId: String?,
    nodes: List<ProxyNode>,
    subscriptions: List<SubscriptionItem>,
    pingingNodeIds: Set<String>,
    onSelectNode: (String) -> Unit,
    onAddSubscription: (String, String) -> Unit,
    onSyncSubscription: (String) -> Unit,
    onDeleteSubscription: (String) -> Unit,
    onImportPayload: (String) -> Unit,
    onUpsertNode: (ProxyNode) -> Unit,
    onDeleteNode: (String) -> Unit,
    onPingNode: (ProxyNode) -> Unit,
    onPingAll: () -> Unit,
    onCopyText: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedProtocolFilter by remember { mutableStateOf<NodeProtocol?>(null) }
    var expandedNodeId by remember { mutableStateOf<String?>(null) }

    var showAddSubDialog by remember { mutableStateOf(false) }
    var showImportDialog by remember { mutableStateOf(false) }
    var editingNode by remember { mutableStateOf<ProxyNode?>(null) }
    var showCreateNode by remember { mutableStateOf(false) }

    val filteredNodes = remember(nodes, searchQuery, selectedProtocolFilter) {
        nodes.filter { node ->
            val protoMatch = selectedProtocolFilter == null || node.protocol == selectedProtocolFilter
            val q = searchQuery.trim().lowercase()
            val queryMatch = q.isEmpty() ||
                node.name.lowercase().contains(q) ||
                node.host.lowercase().contains(q) ||
                node.protocol.badge.lowercase().contains(q) ||
                node.group.lowercase().contains(q)
            protoMatch && queryMatch
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("nodes_screen_list"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            BentoScreenHeader(
                title = tr(lang, "nodes_header"),
                subtitle = tr(lang, "nodes_subtitle")
            )
        }

        // Quick Action Row
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { showAddSubDialog = true },
                    modifier = Modifier.testTag("add_sub_button")
                ) {
                    Icon(Icons.Default.RssFeed, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr(lang, "btn_add_sub"))
                }
                OutlinedButton(
                    onClick = { showImportDialog = true },
                    modifier = Modifier.testTag("import_uri_button")
                ) {
                    Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr(lang, "btn_import_uri"))
                }
                OutlinedButton(
                    onClick = { showCreateNode = true },
                    modifier = Modifier.testTag("new_node_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr(lang, "btn_new_node"))
                }
                OutlinedButton(
                    onClick = onPingAll,
                    modifier = Modifier.testTag("ping_all_button")
                ) {
                    Icon(Icons.Default.NetworkPing, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(tr(lang, "btn_ping_all"))
                }
            }
        }

        // Subscriptions Section
        item {
            BentoCard {
                BentoSectionLabel(text = tr(lang, "subscriptions_section"), icon = Icons.Default.RssFeed)
                Spacer(Modifier.height(8.dp))
                if (subscriptions.isEmpty()) {
                    Text(
                        text = tr(lang, "no_subscriptions"),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        subscriptions.forEach { sub ->
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, LocalVortexColors.current.cardBorder)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = sub.name,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                        MonoValueText(
                                            text = "${sub.nodeCount} nodes · ${sub.url}",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            fontSizeSp = 11
                                        )
                                        if (!sub.lastError.isNullOrBlank()) {
                                            Text(
                                                text = sub.lastError,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = LocalVortexColors.current.coral
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { onSyncSubscription(sub.id) },
                                        modifier = Modifier.testTag("sync_sub_${sub.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = tr(lang, "btn_refresh"),
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    IconButton(
                                        onClick = { onDeleteSubscription(sub.id) },
                                        modifier = Modifier.testTag("delete_sub_${sub.id}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = tr(lang, "btn_delete"),
                                            tint = LocalVortexColors.current.coral
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Search & Protocol Filters
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nodes_search_input"),
                    placeholder = { Text(tr(lang, "search_nodes_hint")) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedProtocolFilter == null,
                        onClick = { selectedProtocolFilter = null },
                        label = { Text("All (${nodes.size})") }
                    )
                    NodeProtocol.entries.forEach { proto ->
                        val count = nodes.count { it.protocol == proto }
                        if (count > 0) {
                            FilterChip(
                                selected = selectedProtocolFilter == proto,
                                onClick = {
                                    selectedProtocolFilter = if (selectedProtocolFilter == proto) null else proto
                                },
                                label = { Text("${proto.badge} ($count)") }
                            )
                        }
                    }
                }
            }
        }

        // Nodes List
        items(filteredNodes, key = { it.id }) { node ->
            val isActive = node.id == activeNodeId
            val isExpanded = expandedNodeId == node.id
            val isPinging = node.id in pingingNodeIds
            val vxColors = LocalVortexColors.current

            BentoCard(
                borderColor = if (isActive) MaterialTheme.colorScheme.primary else vxColors.cardBorder,
                contentPadding = PaddingValues(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectNode(node.id) }
                        .testTag("node_card_${node.id}"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            StatusPill(
                                text = node.protocol.badge,
                                accentColor = MaterialTheme.colorScheme.primary,
                                backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                                leadingDot = false
                            )
                            if (isActive) {
                                StatusPill(
                                    text = tr(lang, "active_badge"),
                                    accentColor = vxColors.emerald,
                                    backgroundColor = vxColors.emeraldContainer
                                )
                            }
                            if (node.echEnabled) {
                                StatusPill(
                                    text = "ECH",
                                    accentColor = vxColors.cyan,
                                    backgroundColor = MaterialTheme.colorScheme.surfaceVariant,
                                    leadingDot = false
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = node.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        MonoValueText(
                            text = "${node.host}:${node.port} · ${node.transport.uppercase()}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSizeSp = 11
                        )
                    }

                    // RTT Badge + Expand Toggle
                    Column(horizontalAlignment = Alignment.End) {
                        if (isPinging) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                        } else if (node.rttMs != null) {
                            val rttText = if (node.rttMs >= 0) "${node.rttMs} ms" else "Timeout"
                            val rttColor = when {
                                node.rttMs < 0 -> vxColors.coral
                                node.rttMs <= 120 -> vxColors.emerald
                                node.rttMs <= 260 -> vxColors.amber
                                else -> vxColors.coral
                            }
                            MonoValueText(text = rttText, color = rttColor, fontSizeSp = 12)
                        }
                        IconButton(
                            onClick = { expandedNodeId = if (isExpanded) null else node.id },
                            modifier = Modifier.testTag("expand_node_${node.id}")
                        ) {
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (isExpanded) "Collapse" else "Expand"
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = isExpanded) {
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        if (node.sni.isNotBlank()) {
                            MonoValueText(
                                text = "SNI: ${node.sni} · Security: ${node.security} · ALPN: ${node.alpn}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSizeSp = 11,
                                maxLines = 2
                            )
                            Spacer(Modifier.height(8.dp))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            TextButton(onClick = { onSelectNode(node.id) }) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(lang, "btn_select"))
                            }
                            TextButton(onClick = { onPingNode(node) }) {
                                Icon(Icons.Default.NetworkPing, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(lang, "btn_ping"))
                            }
                            TextButton(onClick = { onCopyText(NodeUriParser.buildUri(node)) }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(lang, "btn_copy"))
                            }
                            TextButton(onClick = { editingNode = node }) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(tr(lang, "btn_edit"))
                            }
                            TextButton(onClick = { onDeleteNode(node.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = vxColors.coral,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(tr(lang, "btn_delete"), color = vxColors.coral)
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showAddSubDialog) {
        AddSubscriptionDialog(
            lang = lang,
            onDismiss = { showAddSubDialog = false },
            onConfirm = { name, url ->
                onAddSubscription(name, url)
                showAddSubDialog = false
            }
        )
    }

    if (showImportDialog) {
        ImportUriDialog(
            lang = lang,
            onDismiss = { showImportDialog = false },
            onImport = { payload ->
                onImportPayload(payload)
                showImportDialog = false
            }
        )
    }

    if (showCreateNode || editingNode != null) {
        NodeEditorDialog(
            lang = lang,
            initial = editingNode,
            onDismiss = {
                showCreateNode = false
                editingNode = null
            },
            onSave = { node ->
                onUpsertNode(node)
                showCreateNode = false
                editingNode = null
            }
        )
    }
}

@Composable
private fun AddSubscriptionDialog(
    lang: AppLanguage,
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(lang, "dialog_add_sub_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(tr(lang, "label_sub_name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(tr(lang, "label_sub_url")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name, url) }, enabled = url.isNotBlank()) {
                Text(tr(lang, "btn_save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(lang, "btn_cancel")) }
        }
    )
}

@Composable
private fun ImportUriDialog(
    lang: AppLanguage,
    onDismiss: () -> Unit,
    onImport: (String) -> Unit
) {
    var payload by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(lang, "dialog_import_uri_title")) },
        text = {
            OutlinedTextField(
                value = payload,
                onValueChange = { payload = it },
                label = { Text(tr(lang, "label_uri_payload")) },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(onClick = { onImport(payload) }, enabled = payload.isNotBlank()) {
                Text(tr(lang, "btn_import"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(lang, "btn_cancel")) }
        }
    )
}

@Composable
private fun NodeEditorDialog(
    lang: AppLanguage,
    initial: ProxyNode?,
    onDismiss: () -> Unit,
    onSave: (ProxyNode) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var protocol by remember { mutableStateOf(initial?.protocol ?: NodeProtocol.VLESS) }
    var host by remember { mutableStateOf(initial?.host ?: "") }
    var portStr by remember { mutableStateOf((initial?.port ?: 443).toString()) }
    var sni by remember { mutableStateOf(initial?.sni ?: "") }
    var group by remember { mutableStateOf(initial?.group ?: "Custom") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(lang, "dialog_edit_node_title")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(tr(lang, "label_node_name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    NodeProtocol.entries.forEach { p ->
                        FilterChip(
                            selected = protocol == p,
                            onClick = { protocol = p },
                            label = { Text(p.badge) }
                        )
                    }
                }
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text(tr(lang, "label_host")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = portStr,
                        onValueChange = { portStr = it.filter(Char::isDigit) },
                        label = { Text(tr(lang, "label_port")) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = group,
                        onValueChange = { group = it },
                        label = { Text(tr(lang, "label_group")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = sni,
                    onValueChange = { sni = it },
                    label = { Text(tr(lang, "label_sni")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val port = portStr.toIntOrNull()?.coerceIn(1, 65535) ?: 443
                    val node = (initial ?: ProxyNode(name = name, protocol = protocol, host = host, port = port)).copy(
                        name = name.trim().ifBlank { "${protocol.badge} ${host.trim()}" },
                        protocol = protocol,
                        host = host.trim(),
                        port = port,
                        sni = sni.trim(),
                        group = group.trim().ifBlank { "Custom" },
                        tls = protocol !in setOf(NodeProtocol.WIREGUARD, NodeProtocol.AMNEZIA_WG, NodeProtocol.WARP, NodeProtocol.SOCKS5)
                    )
                    onSave(node)
                },
                enabled = host.isNotBlank()
            ) {
                Text(tr(lang, "btn_save"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(lang, "btn_cancel")) }
        }
    )
}
