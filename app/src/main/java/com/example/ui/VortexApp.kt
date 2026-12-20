package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.i18n.VortexI18n
import com.example.i18n.VortexI18n.tr
import com.example.model.AppLanguage
import com.example.model.TunnelMode
import com.example.ui.screens.ConnectScreen
import com.example.ui.screens.DoctorScreen
import com.example.ui.screens.ExitChainScreen
import com.example.ui.screens.NodesScreen
import com.example.ui.screens.ScannerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.LocalVortexColors
import com.example.ui.theme.VortexTheme
import kotlinx.coroutines.launch

@Composable
fun VortexApp(viewModel: VortexViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val nodes by viewModel.nodes.collectAsStateWithLifecycle()
    val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
    val scanResults by viewModel.scanResults.collectAsStateWithLifecycle()
    val warpCredentials by viewModel.warpCredentials.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val nativeCoreStatus by viewModel.nativeCoreStatus.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val scanProgress by viewModel.scanProgress.collectAsStateWithLifecycle()
    val stunReport by viewModel.stunReport.collectAsStateWithLifecycle()
    val stunRunning by viewModel.stunRunning.collectAsStateWithLifecycle()
    val doctorChecks by viewModel.doctorChecks.collectAsStateWithLifecycle()
    val lastEgressResult by viewModel.lastEgressResult.collectAsStateWithLifecycle()
    val egressChecking by viewModel.egressChecking.collectAsStateWithLifecycle()
    val warpBusy by viewModel.warpBusy.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val pingingNodeIds by viewModel.pingingNodeIds.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()
    var pendingVpnMode by remember { mutableStateOf(TunnelMode.AUTO) }

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        viewModel.onVpnPermissionResult(
            granted = result.resultCode == Activity.RESULT_OK,
            requestedMode = pendingVpnMode
        )
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.refreshDoctor()
    }

    fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText("VorteX", text))
        uiScope.launch {
            snackbarHostState.showSnackbar(tr(settings.language, "copied_toast"))
        }
    }

    fun shareOrCopyPayload(title: String, payload: String) {
        copyToClipboard(payload)
        runCatching {
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, payload)
            }
            context.startActivity(Intent.createChooser(shareIntent, title))
        }
    }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is VortexUiEvent.ShowMessage -> snackbarHostState.showSnackbar(event.message)
                is VortexUiEvent.RequestVpnPermission -> {
                    pendingVpnMode = event.targetMode
                    val intent = VpnService.prepare(context)
                    if (intent != null) {
                        vpnPermissionLauncher.launch(intent)
                    } else {
                        viewModel.onVpnPermissionResult(true, event.targetMode)
                    }
                }
                is VortexUiEvent.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                is VortexUiEvent.ShareOrCopyText -> shareOrCopyPayload(event.title, event.payload)
            }
        }
    }

    BackHandler(enabled = selectedTab != VortexTab.CONNECT) {
        viewModel.selectTab(VortexTab.CONNECT)
    }

    val activeNode = remember(nodes, settings.activeNodeId) {
        nodes.firstOrNull { it.id == settings.activeNodeId } ?: nodes.firstOrNull()
    }

    VortexTheme(
        variant = settings.themeVariant,
        language = settings.language
    ) {
        CompositionLocalProvider(
            LocalLayoutDirection provides VortexI18n.layoutDirection(settings.language)
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                val useNavigationRail = maxWidth >= 600.dp

                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets.statusBars,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    bottomBar = {
                        if (!useNavigationRail) {
                            VortexBentoBottomBar(
                                lang = settings.language,
                                selectedTab = selectedTab,
                                onSelectTab = viewModel::selectTab
                            )
                        }
                    }
                ) { innerPadding ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        if (useNavigationRail) {
                            VortexNavigationRail(
                                lang = settings.language,
                                selectedTab = selectedTab,
                                onSelectTab = viewModel::selectTab
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight(),
                            contentAlignment = Alignment.TopCenter
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .widthIn(max = 840.dp)
                            ) {
                                when (selectedTab) {
                                    VortexTab.CONNECT -> ConnectScreen(
                                        settings = settings,
                                        activeNode = activeNode,
                                        telemetry = telemetry,
                                        nativeCoreStatus = nativeCoreStatus,
                                        onToggleConnection = viewModel::toggleConnection,
                                        onSelectMode = viewModel::setTunnelMode,
                                        onOpenExitChain = { viewModel.selectTab(VortexTab.CHAIN) },
                                        onOpenNodes = { viewModel.selectTab(VortexTab.NODES) },
                                        onCopyText = ::copyToClipboard
                                    )
                                    VortexTab.NODES -> NodesScreen(
                                        lang = settings.language,
                                        activeNodeId = activeNode?.id,
                                        nodes = nodes,
                                        subscriptions = subscriptions,
                                        pingingNodeIds = pingingNodeIds,
                                        onSelectNode = viewModel::selectActiveNode,
                                        onAddSubscription = viewModel::addSubscriptionAndSync,
                                        onSyncSubscription = viewModel::syncSubscription,
                                        onDeleteSubscription = viewModel::deleteSubscription,
                                        onImportPayload = viewModel::importStandaloneConfigs,
                                        onUpsertNode = viewModel::upsertNode,
                                        onDeleteNode = viewModel::deleteNode,
                                        onPingNode = viewModel::pingNode,
                                        onPingAll = viewModel::pingAllNodes,
                                        onCopyText = ::copyToClipboard
                                    )
                                    VortexTab.SCANNER -> ScannerScreen(
                                        lang = settings.language,
                                        presets = viewModel.presets,
                                        scanProgress = scanProgress,
                                        results = scanResults,
                                        onStartScan = viewModel::startScan,
                                        onStopScan = viewModel::stopScan,
                                        onApplyResult = viewModel::applyScanResultToConfig,
                                        onExportCsv = viewModel::exportScanCsv,
                                        onExportJson = viewModel::exportScanJson
                                    )
                                    VortexTab.CHAIN -> ExitChainScreen(
                                        lang = settings.language,
                                        config = settings.psiphon,
                                        telemetry = telemetry,
                                        onToggleEnabled = viewModel::setPsiphonEnabled,
                                        onSelectRegion = viewModel::setPsiphonRegion,
                                        onSelectProtocol = viewModel::setPsiphonProtocol,
                                        onToggleDirectFallback = viewModel::setPsiphonDirectFallback,
                                        onChangeMaxRetries = viewModel::setPsiphonMaxRetries,
                                        onRunRecovery = viewModel::triggerPsiphonRecovery
                                    )
                                    VortexTab.DOCTOR -> DoctorScreen(
                                        lang = settings.language,
                                        telemetry = telemetry,
                                        egressResult = lastEgressResult,
                                        egressChecking = egressChecking,
                                        stunReport = stunReport,
                                        stunRunning = stunRunning,
                                        doctorChecks = doctorChecks,
                                        logs = logs,
                                        onVerifyEgress = viewModel::runEgressVerification,
                                        onRunStun = viewModel::runStunProbe,
                                        onRefreshDoctor = viewModel::refreshDoctor,
                                        onApplyFix = viewModel::applyDoctorFix,
                                        onCopyLogs = ::copyToClipboard,
                                        onClearLogs = viewModel::clearLogs
                                    )
                                    VortexTab.SETTINGS -> SettingsScreen(
                                        settings = settings,
                                        warpCredentials = warpCredentials,
                                        warpBusy = warpBusy,
                                        installedApps = installedApps,
                                        onSelectLanguage = viewModel::setLanguage,
                                        onSelectTheme = viewModel::setThemeVariant,
                                        onToggleAutoReconnect = viewModel::setAutoReconnect,
                                        onSavePorts = viewModel::updateLocalPorts,
                                        onSelectSplitMode = viewModel::setSplitTunnelMode,
                                        onToggleSplitPackage = viewModel::toggleSplitTunnelPackage,
                                        onSaveDns = viewModel::updateDns,
                                        onRegisterWarp = viewModel::registerOrRefreshWarp,
                                        onExportWarpWg = viewModel::exportWarpWireGuardConfig,
                                        onImportWarpJson = viewModel::importWarpCredentialsJson,
                                        onAddWarpNode = viewModel::addWarpAsNode,
                                        onExportBackup = viewModel::exportPortableBackup,
                                        onImportBackup = viewModel::importPortableBackup
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun tabIcons(tab: VortexTab): Pair<ImageVector, ImageVector> = when (tab) {
    VortexTab.CONNECT -> Icons.Filled.Bolt to Icons.Outlined.Bolt
    VortexTab.NODES -> Icons.Filled.Storage to Icons.Outlined.Storage
    VortexTab.SCANNER -> Icons.Filled.Radar to Icons.Outlined.Radar
    VortexTab.CHAIN -> Icons.Filled.Hub to Icons.Outlined.Hub
    VortexTab.DOCTOR -> Icons.Filled.HealthAndSafety to Icons.Outlined.HealthAndSafety
    VortexTab.SETTINGS -> Icons.Filled.Settings to Icons.Outlined.Settings
}

@Composable
private fun VortexBentoBottomBar(
    lang: AppLanguage,
    selectedTab: VortexTab,
    onSelectTab: (VortexTab) -> Unit
) {
    val vxColors = LocalVortexColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, vxColors.cardBorder),
        tonalElevation = 4.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            VortexTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val (filledIcon, outlinedIcon) = tabIcons(tab)
                val label = tr(lang, tab.labelKey)

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                        )
                        .clickable { onSelectTab(tab) }
                        .testTag("nav_tab_${tab.id}"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = if (selected) filledIcon else outlinedIcon,
                        contentDescription = label,
                        tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(21.dp)
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        ),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun VortexNavigationRail(
    lang: AppLanguage,
    selectedTab: VortexTab,
    onSelectTab: (VortexTab) -> Unit
) {
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.navigationBars)
    ) {
        VortexTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val (filledIcon, outlinedIcon) = tabIcons(tab)
            val label = tr(lang, tab.labelKey)
            NavigationRailItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    Icon(
                        imageVector = if (selected) filledIcon else outlinedIcon,
                        contentDescription = label
                    )
                },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                modifier = Modifier.testTag("rail_tab_${tab.id}")
            )
        }
    }
}
