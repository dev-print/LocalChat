package com.the2use.idk.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.the2use.idk.data.AppScreen
import com.the2use.idk.data.AttachmentInfo
import com.the2use.idk.data.ChatKind
import com.the2use.idk.data.ChatMessage
import com.the2use.idk.data.ChatThread
import com.the2use.idk.data.LocalChatUiState
import com.the2use.idk.data.MessageStatus
import com.the2use.idk.data.MessageType
import com.the2use.idk.data.PeerEndpoint
import com.the2use.idk.network.LanTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private val OnlineGreen = Color(0xFF2E7D32)
private val QuickEmojis = listOf("👍", "❤️", "😂", "🔥", "😮", "✅")

@Composable
fun LocalChatApp(viewModel: LocalChatViewModel) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var showEditNameDialog by remember { mutableStateOf(false) }

    if (state.isAppLocked) {
        PinLockScreen(
            expectedLength = state.settings.appPin.length.coerceIn(4, 6),
            onSubmitPin = { pin -> viewModel.unlockApp(pin) }
        )
        return
    }

    LaunchedEffect(state.statusBanner) {
        val message = state.statusBanner
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            viewModel.clearBanner()
        }
    }

    BackHandler(enabled = state.currentScreen != AppScreen.Chats) {
        viewModel.navigateBack()
    }

    when (val screen = state.currentScreen) {
        AppScreen.Chats -> {
            ChatsHomeScreen(
                state = state,
                snackbarHostState = snackbarHostState,
                onOpenDiscover = { viewModel.navigateTo(AppScreen.Discover) },
                onOpenCreateGroup = { viewModel.navigateTo(AppScreen.CreateGroup) },
                onOpenSettings = { viewModel.navigateTo(AppScreen.Settings) },
                onOpenChat = { chatId -> viewModel.navigateTo(AppScreen.ChatRoom(chatId)) }
            )
        }

        AppScreen.Discover -> {
            DiscoverDevicesScreen(
                state = state,
                snackbarHostState = snackbarHostState,
                onBack = { viewModel.navigateBack() },
                onRefresh = { viewModel.refreshDiscovery() },
                onSelectPeer = { peer -> viewModel.openOrCreateDirectChat(peer) },
                onManualConnect = { host, port -> viewModel.connectByManualAddress(host, port) }
            )
        }

        AppScreen.CreateGroup -> {
            CreateGroupScreen(
                state = state,
                snackbarHostState = snackbarHostState,
                onBack = { viewModel.navigateBack() },
                onRefresh = { viewModel.refreshDiscovery() },
                onCreateGroup = { name, members -> viewModel.createGroupChat(name, members) }
            )
        }

        AppScreen.Settings -> {
            SettingsScreen(
                state = state,
                snackbarHostState = snackbarHostState,
                onBack = { viewModel.navigateBack() },
                onEditName = { showEditNameDialog = true },
                onUpdateSettings = { transform -> viewModel.updateSecuritySettings(transform) },
                onRegenerateShareCode = { viewModel.regenerateShareCode() },
                onResetPairedDevices = { viewModel.resetPairedDevices() },
                onToggleServer = {
                    if (state.isServerRunning) viewModel.stopServers() else viewModel.restartServers()
                }
            )
        }

        is AppScreen.ChatRoom -> {
            val chat = state.chats.firstOrNull { it.id == screen.chatId }
            if (chat == null) {
                LaunchedEffect(Unit) { viewModel.navigateTo(AppScreen.Chats) }
            } else {
                ChatRoomScreen(
                    chat = chat,
                    messages = state.messagesByChat[chat.id].orEmpty(),
                    state = state,
                    snackbarHostState = snackbarHostState,
                    onBack = { viewModel.navigateBack() },
                    onSendText = { text, replyTo -> viewModel.sendTextMessage(chat.id, text, replyTo) },
                    onSendFile = { uri, replyTo -> viewModel.sendFileMessage(chat.id, uri, replyTo) },
                    onCreateVoiceFile = { msgId -> viewModel.createVoiceOutputFile(msgId) },
                    onSendVoice = { file, dur, replyTo -> viewModel.sendVoiceMessage(chat.id, file, dur, replyTo) },
                    onReact = { msgId, emoji -> viewModel.toggleReaction(chat.id, msgId, emoji) },
                    onDeleteMessage = { msgId -> viewModel.deleteMessage(chat.id, msgId) },
                    onTyping = { typing -> viewModel.setLocalTyping(chat.id, typing) },
                    onUpdateGroup = { title, ids ->
                        viewModel.updateGroupChat(chat.id, title, ids, state.profile.name)
                    },
                    onClearChat = { viewModel.clearChatHistory(chat.id) },
                    onDeleteChat = { viewModel.deleteChatThread(chat.id) }
                )
            }
        }
    }

    if (showEditNameDialog) {
        EditNameDialog(
            currentName = state.profile.name,
            onDismiss = { showEditNameDialog = false },
            onSave = { newName ->
                viewModel.updateDeviceName(newName)
                showEditNameDialog = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatsHomeScreen(
    state: LocalChatUiState,
    snackbarHostState: SnackbarHostState,
    onOpenDiscover: () -> Unit,
    onOpenCreateGroup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChat: (String) -> Unit
) {
    val onlineCount = state.discoveredPeers.count { it.isOnline }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    val filteredChats = remember(state.chats, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) state.chats
        else state.chats.filter {
            it.title.lowercase().contains(q) || it.lastMessagePreview.lowercase().contains(q)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    if (searchOpen) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Chats durchsuchen...") },
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Column {
                            Text(
                                text = "LocalChat",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = buildString {
                                    append(state.profile.name)
                                    if (state.localIp != null && state.localPort > 0) {
                                        append(" • ")
                                        append(state.localIp)
                                    }
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (searchOpen) {
                                searchOpen = false
                                searchQuery = ""
                            } else {
                                searchOpen = true
                            }
                        }
                    ) {
                        Icon(
                            imageVector = if (searchOpen) AppIcons.Close else AppIcons.Search,
                            contentDescription = "Suche"
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = AppIcons.Settings,
                            contentDescription = "Einstellungen"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onOpenDiscover) {
                Icon(imageVector = AppIcons.Add, contentDescription = "Connect device")
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(onClick = onOpenDiscover, modifier = Modifier.weight(1f)) {
                    Icon(AppIcons.Wifi, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (onlineCount > 0) "Devices ($onlineCount)" else "Find Devices",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                FilledTonalButton(onClick = onOpenCreateGroup, modifier = Modifier.weight(1f)) {
                    Icon(AppIcons.Group, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("New Group", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            if (filteredChats.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = AppIcons.Wifi,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            text = if (searchQuery.isNotBlank()) "Keine Treffer" else "No chats yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (searchQuery.isNotBlank()) {
                                "Keine Chats gefunden für \"$searchQuery\""
                            } else {
                                "Verbinde ein Gerät im lokalen WLAN oder öffne den QR-Code für iPhone & Laptop."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        if (searchQuery.isBlank()) {
                            Spacer(Modifier.height(20.dp))
                            Button(onClick = onOpenDiscover) {
                                Text("Find Nearby Devices")
                            }
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(filteredChats, key = { it.id }) { chat ->
                        val onlineIds = state.onlinePeerIds()
                        val isOnline = if (chat.kind == ChatKind.DIRECT) {
                            val otherId = chat.memberIds.firstOrNull { it != state.profile.id }
                            otherId != null && onlineIds.contains(otherId)
                        } else {
                            chat.memberIds.any { it != state.profile.id && onlineIds.contains(it) }
                        }
                        ChatRow(chat = chat, isOnline = isOnline, onClick = { onOpenChat(chat.id) })
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 76.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRow(chat: ChatThread, isOnline: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(modifier = Modifier.size(48.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(
                        if (chat.kind == ChatKind.GROUP) MaterialTheme.colorScheme.tertiaryContainer
                        else MaterialTheme.colorScheme.primaryContainer
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (chat.kind == ChatKind.GROUP) {
                    Icon(AppIcons.Group, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                } else {
                    Text(
                        text = chat.title.take(1).uppercase(),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
            if (isOnline) {
                Box(
                    modifier = Modifier
                        .size(13.dp)
                        .align(Alignment.BottomEnd)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(2.dp)
                        .clip(CircleShape)
                        .background(OnlineGreen)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = chat.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = formatTimestamp(chat.updatedAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(2.dp))
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = chat.lastMessagePreview.ifBlank { "No messages yet" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (chat.unreadCount > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = chat.unreadCount.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoverDevicesScreen(
    state: LocalChatUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onSelectPeer: (PeerEndpoint) -> Unit,
    onManualConnect: (String, String) -> Unit
) {
    var showManualDialog by remember { mutableStateOf(false) }
    var showQrDialog by remember { mutableStateOf(false) }
    val peers = state.allSelectablePeers()
    val context = LocalContext.current
    val webUrl = if (state.localIp != null && state.webPort > 0) {
        "http://${state.localIp}:${state.webPort}"
    } else null

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("Connect Device") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh) {
                        Icon(AppIcons.Refresh, contentDescription = "Refresh scan")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "This device: ${state.profile.name}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = if (state.localIp != null && state.localPort > 0) {
                                    "Android LAN: ${state.localIp}:${state.localPort}"
                                } else "Starting local listener...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                            )
                        }
                        TextButton(onClick = { showManualDialog = true }) {
                            Text("Enter IP")
                        }
                    }
                    if (webUrl != null) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.15f)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "iPhone & Laptop Web App",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                                Text(
                                    text = webUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (state.settings.requireShareCode) {
                                    Text(
                                        text = "Code: ${state.settings.shareCode}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                }
                            }
                            Row {
                                TextButton(onClick = { showQrDialog = true }) { Text("QR") }
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("LocalChat URL", webUrl))
                                        Toast.makeText(context, "Copied $webUrl", Toast.LENGTH_SHORT).show()
                                    }
                                ) { Text("Copy") }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(bottom = 8.dp)
            ) {
                Text(
                    text = "Nearby & Recent Devices",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (state.isDiscovering) {
                    Spacer(Modifier.width(10.dp))
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                }
            }

            if (peers.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Öffne LocalChat auf einem anderen Gerät im selben WLAN oder nutze den QR-Code oben.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    items(peers, key = { it.id }) { peer ->
                        PeerCard(
                            peer = peer,
                            trailing = { TextButton(onClick = { onSelectPeer(peer) }) { Text("Chat") } },
                            onClick = { onSelectPeer(peer) }
                        )
                    }
                }
            }
        }
    }

    if (showManualDialog) {
        ManualConnectDialog(
            onDismiss = { showManualDialog = false },
            onConnect = { host, port ->
                showManualDialog = false
                onManualConnect(host, port)
            }
        )
    }

    if (showQrDialog && webUrl != null) {
        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            title = { Text("Scan to Join") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QrCodeView(content = webUrl, size = 210.dp)
                    Text(
                        text = webUrl,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (state.settings.requireShareCode) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = "Code: ${state.settings.shareCode}",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 4.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Text(
                        text = "Mit der iPhone-Kamera scannen (gleiches WLAN).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQrDialog = false }) { Text("Done") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateGroupScreen(
    state: LocalChatUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onCreateGroup: (String, List<PeerEndpoint>) -> Unit
) {
    var groupName by remember { mutableStateOf("") }
    val selectedIds = remember { mutableStateListOf<String>() }
    val peers = state.allSelectablePeers()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("New Group") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(onClick = onRefresh) { Icon(AppIcons.Refresh, contentDescription = "Refresh scan") }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .padding(horizontal = 16.dp)
        ) {
            OutlinedTextField(
                value = groupName,
                onValueChange = { groupName = it },
                label = { Text("Group name") },
                placeholder = { Text("z. B. WG, Familie, Büro") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
            Text(
                text = "Select devices (${selectedIds.size} selected)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(8.dp))
            if (peers.isEmpty()) {
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Noch keine Geräte gefunden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(peers, key = { it.id }) { peer ->
                        val isSelected = selectedIds.contains(peer.id)
                        PeerCard(
                            peer = peer,
                            trailing = {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        if (checked && !selectedIds.contains(peer.id)) selectedIds.add(peer.id)
                                        else if (!checked) selectedIds.remove(peer.id)
                                    }
                                )
                            },
                            onClick = {
                                if (isSelected) selectedIds.remove(peer.id) else selectedIds.add(peer.id)
                            }
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = { onCreateGroup(groupName, peers.filter { selectedIds.contains(it.id) }) },
                enabled = groupName.isNotBlank() && selectedIds.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
            ) { Text("Create Group") }
        }
    }
}

@Composable
private fun PeerCard(peer: PeerEndpoint, trailing: @Composable () -> Unit, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = AppIcons.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (peer.isOnline) OnlineGreen else Color.Gray)
                    )
                    Spacer(Modifier.width(6.dp))
                    val subtitle = when {
                        peer.host == "web" || peer.id.startsWith("web:") ->
                            if (peer.isOnline) "Online • Browser" else "Offline • Browser"
                        peer.isOnline -> "Online • ${peer.host}:${peer.port}"
                        else -> "Offline • ${peer.host}"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            trailing()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatRoomScreen(
    chat: ChatThread,
    messages: List<ChatMessage>,
    state: LocalChatUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onSendText: (String, ChatMessage?) -> Unit,
    onSendFile: (android.net.Uri, ChatMessage?) -> Unit,
    onCreateVoiceFile: (String) -> File,
    onSendVoice: (File, Long, ChatMessage?) -> Unit,
    onReact: (String, String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onTyping: (Boolean) -> Unit,
    onUpdateGroup: (String, List<String>) -> Unit,
    onClearChat: () -> Unit,
    onDeleteChat: () -> Unit
) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var selectedMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var showManageGroupDialog by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    // Voice recording state
    var isRecording by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordingFile by remember { mutableStateOf<File?>(null) }
    var recordingStartMs by remember { mutableLongStateOf(0L) }
    var recordingElapsedSec by remember { mutableLongStateOf(0L) }

    val listState = rememberLazyListState()
    val onlineIds = state.onlinePeerIds()

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onSendFile(uri, replyTarget)
            replyTarget = null
        }
    }

    fun startVoiceRecording() {
        val msgId = UUID.randomUUID().toString()
        val file = onCreateVoiceFile(msgId)
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        runCatching {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioEncodingBitRate(64_000)
            rec.setAudioSamplingRate(22_050)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            recordingFile = file
            recordingStartMs = System.currentTimeMillis()
            recordingElapsedSec = 0L
            isRecording = true
        }.onFailure {
            runCatching { rec.release() }
            Toast.makeText(context, "Sprachaufnahme konnte nicht gestartet werden", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopVoiceRecording(send: Boolean) {
        val rec = recorder
        val file = recordingFile
        val dur = System.currentTimeMillis() - recordingStartMs
        recorder = null
        recordingFile = null
        isRecording = false
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
        }
        if (send && file != null && file.exists() && file.length() > 0L) {
            onSendVoice(file, dur, replyTarget)
            replyTarget = null
        } else {
            file?.delete()
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startVoiceRecording()
        else Toast.makeText(context, "Mikrofon-Berechtigung benötigt", Toast.LENGTH_SHORT).show()
    }

    DisposableEffect(Unit) {
        onDispose {
            if (isRecording) stopVoiceRecording(send = false)
        }
    }

    LaunchedEffect(isRecording) {
        while (isRecording) {
            recordingElapsedSec = (System.currentTimeMillis() - recordingStartMs) / 1000L
            delay(500)
        }
    }

    val filteredMessages = remember(messages, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) messages
        else messages.filter {
            it.text.lowercase().contains(q) ||
                it.senderName.lowercase().contains(q) ||
                (it.attachment?.fileName?.lowercase()?.contains(q) == true)
        }
    }

    LaunchedEffect(filteredMessages.size, searchQuery) {
        if (searchQuery.isBlank() && filteredMessages.isNotEmpty()) {
            listState.animateScrollToItem(filteredMessages.lastIndex)
        }
    }

    val typingNames = state.typingByChat[chat.id].orEmpty()
        .filter { it != state.profile.id }
        .map { id -> chat.memberNames[id] ?: state.peerById(id)?.name ?: "Jemand" }

    val subtitle = when {
        typingNames.isNotEmpty() -> "${typingNames.joinToString(", ")} tippt..."
        chat.kind == ChatKind.GROUP -> {
            val onlineCount = chat.memberIds.count { it != state.profile.id && onlineIds.contains(it) }
            "${chat.memberIds.size} Mitglieder • $onlineCount online"
        }
        else -> {
            val otherId = chat.memberIds.firstOrNull { it != state.profile.id }
            if (otherId != null && onlineIds.contains(otherId)) "Online im WLAN" else "Offline"
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    if (showSearch) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text("Im Chat suchen...") },
                            singleLine = true,
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        Column {
                            Text(
                                text = chat.title,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (typingNames.isNotEmpty()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (showSearch) {
                                showSearch = false
                                searchQuery = ""
                            } else showSearch = true
                        }
                    ) {
                        Icon(
                            imageVector = if (showSearch) AppIcons.Close else AppIcons.Search,
                            contentDescription = "Suche"
                        )
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Icon(AppIcons.MoreVert, contentDescription = "Optionen")
                        }
                        DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                            if (chat.kind == ChatKind.GROUP) {
                                DropdownMenuItem(
                                    text = { Text("Gruppe verwalten") },
                                    onClick = {
                                        showMenu = false
                                        showManageGroupDialog = true
                                    }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text("Chat leeren") },
                                onClick = {
                                    showMenu = false
                                    showClearConfirm = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("Chat löschen", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMenu = false
                                    showDeleteConfirm = true
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredMessages, key = { it.id }) { message ->
                    val isMine = message.senderId == state.profile.id
                    MessageBubble(
                        message = message,
                        isMine = isMine,
                        showSenderName = chat.kind == ChatKind.GROUP && !isMine,
                        onOpenAttachment = { attachment -> openAttachment(context, attachment) },
                        onLongPressOrTapActions = { selectedMessage = message },
                        onToggleReaction = { emoji -> onReact(message.id, emoji) }
                    )
                }
            }

            // Reply preview bar
            val rt = replyTarget
            if (rt != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(32.dp)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Antwort an ${rt.senderName}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when (rt.type) {
                                    MessageType.AUDIO -> "Sprachnachricht"
                                    MessageType.FILE -> rt.attachment?.fileName ?: rt.text
                                    else -> rt.text
                                },
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { replyTarget = null }) {
                            Icon(AppIcons.Close, contentDescription = "Antwort abbrechen", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            // Composer
            Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
                if (isRecording) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.error)
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Aufnahme: ${formatDuration(recordingElapsedSec * 1000L)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { stopVoiceRecording(send = false) }) {
                                Text("Abbrechen")
                            }
                            FilledIconButton(
                                onClick = { stopVoiceRecording(send = true) },
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                )
                            ) {
                                Icon(AppIcons.Send, contentDescription = "Aufnahme senden")
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = { filePicker.launch(arrayOf("*/*")) }) {
                            Icon(AppIcons.AttachFile, contentDescription = "Attach file")
                        }
                        OutlinedTextField(
                            value = draft,
                            onValueChange = {
                                draft = it
                                onTyping(it.isNotBlank())
                            },
                            placeholder = { Text("Message") },
                            shape = RoundedCornerShape(24.dp),
                            maxLines = 4,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        if (draft.isNotBlank()) {
                            FilledIconButton(
                                onClick = {
                                    onSendText(draft, replyTarget)
                                    draft = ""
                                    replyTarget = null
                                }
                            ) {
                                Icon(AppIcons.Send, contentDescription = "Send message")
                            }
                        } else {
                            FilledIconButton(
                                onClick = {
                                    val granted = ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.RECORD_AUDIO
                                    ) == PackageManager.PERMISSION_GRANTED
                                    if (granted) startVoiceRecording()
                                    else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            ) {
                                Icon(AppIcons.Mic, contentDescription = "Sprachnachricht aufnehmen")
                            }
                        }
                    }
                }
            }
        }
    }

    // Message actions dialog (Reactions, Reply, Delete)
    val sel = selectedMessage
    if (sel != null) {
        AlertDialog(
            onDismissRequest = { selectedMessage = null },
            title = { Text(sel.senderName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        QuickEmojis.forEach { emoji ->
                            Text(
                                text = emoji,
                                fontSize = 24.sp,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        onReact(sel.id, emoji)
                                        selectedMessage = null
                                    }
                                    .padding(6.dp)
                            )
                        }
                    }
                    HorizontalDivider()
                    TextButton(
                        onClick = {
                            replyTarget = sel
                            selectedMessage = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Antworten", modifier = Modifier.fillMaxWidth())
                    }
                    TextButton(
                        onClick = {
                            onDeleteMessage(sel.id)
                            selectedMessage = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Nachricht löschen",
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMessage = null }) { Text("Schließen") }
            }
        )
    }

    if (showManageGroupDialog) {
        ManageGroupDialog(
            chat = chat,
            state = state,
            onDismiss = { showManageGroupDialog = false },
            onSave = { newTitle, newMemberIds ->
                onUpdateGroup(newTitle, newMemberIds)
                showManageGroupDialog = false
            }
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Chat leeren?") },
            text = { Text("Alle Nachrichten und Dateien in diesem Chat werden lokal gelöscht.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onClearChat()
                        showClearConfirm = false
                    }
                ) { Text("Leeren", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Abbrechen") }
            }
        )
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("Chat löschen?") },
            text = { Text("\"${chat.title}\" wird dauerhaft von diesem Gerät entfernt.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteChat()
                        showDeleteConfirm = false
                    }
                ) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text("Abbrechen") }
            }
        )
    }
}

@Composable
private fun ManageGroupDialog(
    chat: ChatThread,
    state: LocalChatUiState,
    onDismiss: () -> Unit,
    onSave: (String, List<String>) -> Unit
) {
    var title by remember { mutableStateOf(chat.title) }
    val allPeers = state.allSelectablePeers()
    val chosenIds = remember {
        mutableStateListOf<String>().apply {
            addAll(chat.memberIds.filter { it != state.profile.id })
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Gruppe verwalten") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Gruppenname") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Text("Mitglieder", style = MaterialTheme.typography.labelLarge)
                allPeers.forEach { peer ->
                    val checked = chosenIds.contains(peer.id)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (checked) chosenIds.remove(peer.id) else chosenIds.add(peer.id)
                            }
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { c ->
                                if (c && !chosenIds.contains(peer.id)) chosenIds.add(peer.id)
                                else if (!c) chosenIds.remove(peer.id)
                            }
                        )
                        Text(
                            text = if (peer.isOnline) "${peer.name} (online)" else peer.name,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, chosenIds.toList()) },
                enabled = title.isNotBlank() && chosenIds.isNotEmpty()
            ) { Text("Speichern") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Abbrechen") }
        }
    )
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
private fun MessageBubble(
    message: ChatMessage,
    isMine: Boolean,
    showSenderName: Boolean,
    onOpenAttachment: (AttachmentInfo) -> Unit,
    onLongPressOrTapActions: () -> Unit,
    onToggleReaction: (String) -> Unit
) {
    if (message.type == MessageType.SYSTEM) {
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }
        return
    }

    val bubbleColor = if (isMine) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceContainerHighest
    val textColor = if (isMine) MaterialTheme.colorScheme.onPrimaryContainer
    else MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(
        topStart = 18.dp,
        topEnd = 18.dp,
        bottomStart = if (isMine) 18.dp else 4.dp,
        bottomEnd = if (isMine) 4.dp else 18.dp
    )

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isMine) Alignment.End else Alignment.Start
    ) {
        Surface(
            color = bubbleColor,
            shape = shape,
            modifier = Modifier
                .widthIn(max = 295.dp)
                .clip(shape)
                .combinedClickable(
                    onClick = {},
                    onLongClick = onLongPressOrTapActions
                )
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                if (showSenderName) {
                    Text(
                        text = message.senderName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(2.dp))
                }

                // Quoted reply block
                if (!message.replyPreviewText.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .width(2.5.dp)
                                .height(26.dp)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(6.dp))
                        Column {
                            Text(
                                text = message.replySenderName ?: "Antwort",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = message.replyPreviewText,
                                style = MaterialTheme.typography.labelSmall,
                                color = textColor.copy(alpha = 0.8f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                val att = message.attachment
                when {
                    message.type == MessageType.AUDIO && att != null -> {
                        VoiceMessagePlayer(attachment = att, textColor = textColor)
                    }
                    message.type == MessageType.FILE && att != null && isImageAttachment(att) -> {
                        InlineImagePreview(
                            attachment = att,
                            textColor = textColor,
                            onClick = { onOpenAttachment(att) }
                        )
                    }
                    message.type == MessageType.FILE && att != null -> {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
                                .clickable { onOpenAttachment(att) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(AppIcons.FileDoc, contentDescription = null, tint = textColor, modifier = Modifier.size(24.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Text(
                                    text = att.fileName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = textColor,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${formatFileSize(att.sizeBytes)} • Tap to open",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = textColor.copy(alpha = 0.75f)
                                )
                            }
                        }
                    }
                    else -> {
                        Text(text = message.text, style = MaterialTheme.typography.bodyMedium, color = textColor)
                    }
                }

                Spacer(Modifier.height(3.dp))
                Row(
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Text(
                        text = formatTimestamp(message.timestampMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = textColor.copy(alpha = 0.65f)
                    )
                    if (isMine) {
                        Spacer(Modifier.width(4.dp))
                        when (message.status) {
                            MessageStatus.SENT -> Icon(AppIcons.Check, contentDescription = "Sent", tint = textColor.copy(alpha = 0.75f), modifier = Modifier.size(13.dp))
                            MessageStatus.FAILED -> Icon(AppIcons.ErrorOutline, contentDescription = "Failed", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(13.dp))
                            MessageStatus.SENDING -> CircularProgressIndicator(modifier = Modifier.size(10.dp), strokeWidth = 1.5.dp)
                            MessageStatus.RECEIVED -> Unit
                        }
                    }
                }
            }
        }

        // Reaction pills
        if (message.reactions.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                message.reactions.forEach { (emoji, users) ->
                    if (users.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            tonalElevation = 1.dp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { onToggleReaction(emoji) }
                        ) {
                            Text(
                                text = "$emoji ${users.size}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceMessagePlayer(attachment: AttachmentInfo, textColor: Color) {
    var isPlaying by remember(attachment.localPath) { mutableStateOf(false) }
    var player by remember(attachment.localPath) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(attachment.localPath) {
        onDispose {
            runCatching { player?.stop() }
            runCatching { player?.release() }
        }
    }

    Row(
        modifier = Modifier
            .widthIn(min = 180.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.45f))
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = {
                if (isPlaying) {
                    runCatching { player?.pause() }
                    isPlaying = false
                } else {
                    val file = File(attachment.localPath)
                    if (!file.exists()) return@IconButton
                    val mp = player ?: MediaPlayer().apply {
                        setDataSource(attachment.localPath)
                        prepare()
                        setOnCompletionListener { isPlaying = false }
                    }.also { player = it }
                    runCatching {
                        mp.start()
                        isPlaying = true
                    }
                }
            },
            modifier = Modifier.size(36.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) AppIcons.Pause else AppIcons.Play,
                contentDescription = if (isPlaying) "Pause" else "Abspielen",
                tint = textColor
            )
        }
        Column {
            Text(
                text = "Sprachnachricht",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = textColor
            )
            Text(
                text = if (attachment.durationMs > 0) formatDuration(attachment.durationMs)
                else formatFileSize(attachment.sizeBytes),
                style = MaterialTheme.typography.labelSmall,
                color = textColor.copy(alpha = 0.75f)
            )
        }
    }
}

@Composable
private fun EditNameDialog(currentName: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(currentName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Device Name") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Sichtbar für andere Geräte") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun ManualConnectDialog(onDismiss: () -> Unit, onConnect: (String, String) -> Unit) {
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(LanTransport.DEFAULT_PORT.toString()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Connect by IP") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = host,
                    onValueChange = { host = it },
                    label = { Text("IP Address") },
                    placeholder = { Text("192.168.1.42") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it },
                    label = { Text("Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConnect(host, port) }, enabled = host.isNotBlank()) { Text("Connect") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun openAttachment(context: Context, attachment: AttachmentInfo) {
    val file = File(attachment.localPath)
    if (!file.exists()) {
        Toast.makeText(context, "File not found on device", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, attachment.mimeType.ifBlank { "*/*" })
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app available to open this file", Toast.LENGTH_SHORT).show()
    }
}

private fun formatTimestamp(ms: Long): String {
    if (ms <= 0L) return ""
    return SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
}

private fun formatDuration(ms: Long): String {
    val sec = (ms / 1000L).coerceAtLeast(0L)
    val m = sec / 60L
    val s = sec % 60L
    return String.format(Locale.getDefault(), "%d:%02d", m, s)
}

private fun formatFileSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
}

private fun isImageAttachment(att: AttachmentInfo): Boolean {
    if (att.mimeType.startsWith("image/", ignoreCase = true)) return true
    val lower = att.fileName.lowercase(Locale.getDefault())
    return lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
        lower.endsWith(".png") || lower.endsWith(".webp") ||
        lower.endsWith(".gif") || lower.endsWith(".bmp")
}

@Composable
private fun InlineImagePreview(attachment: AttachmentInfo, textColor: Color, onClick: () -> Unit) {
    val imageBitmap by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
        value = withContext(Dispatchers.IO) { decodeSampledBitmap(attachment.localPath) }
    }

    Column(modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)) {
        val bmp = imageBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = attachment.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .widthIn(min = 160.dp, max = 250.dp)
                    .height(190.dp)
                    .clip(RoundedCornerShape(12.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .width(200.dp)
                    .height(120.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center
            ) { CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp) }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "${attachment.fileName} • ${formatFileSize(attachment.sizeBytes)}",
            style = MaterialTheme.typography.labelSmall,
            color = textColor.copy(alpha = 0.8f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun decodeSampledBitmap(path: String): ImageBitmap? {
    val maxDim = 960
    return runCatching {
        val file = File(path)
        if (!file.exists()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim || bounds.outHeight / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeFile(path, opts)?.asImageBitmap()
    }.getOrNull()
}
