package com.the2use.idk.service

import android.content.Context
import android.net.Uri
import com.the2use.idk.data.AppScreen
import com.the2use.idk.data.AttachmentInfo
import com.the2use.idk.data.ChatKind
import com.the2use.idk.data.ChatMessage
import com.the2use.idk.data.ChatThread
import com.the2use.idk.data.LocalChatStore
import com.the2use.idk.data.LocalChatUiState
import com.the2use.idk.data.MessageStatus
import com.the2use.idk.data.MessageType
import com.the2use.idk.data.PeerEndpoint
import com.the2use.idk.data.PersistedState
import com.the2use.idk.data.SecuritySettings
import com.the2use.idk.data.ShareCodeMode
import com.the2use.idk.data.directChatIdFor
import com.the2use.idk.data.generateRandomPin
import com.the2use.idk.network.IncomingPacket
import com.the2use.idk.network.LanDiscoveryManager
import com.the2use.idk.network.LanTransport
import com.the2use.idk.network.LanWebServer
import com.the2use.idk.network.WebActionResult
import com.the2use.idk.network.WebBridgeHandler
import com.the2use.idk.network.WireEnvelope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class LocalChatRuntime private constructor(context: Context) : WebBridgeHandler {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val store = LocalChatStore(appContext)
    val notifications = NotificationHelper(appContext)

    private val _uiState = MutableStateFlow(LocalChatUiState())
    val uiState: StateFlow<LocalChatUiState> = _uiState.asStateFlow()

    private val webClients = ConcurrentHashMap<String, PeerEndpoint>()
    private val typingTimestamps = ConcurrentHashMap<String, ConcurrentHashMap<String, Pair<String, Long>>>()
    private val serversRunning = AtomicBoolean(false)

    @Volatile
    private var appInForeground: Boolean = true

    private val discoveryManager = LanDiscoveryManager(
        context = appContext,
        onPeersChanged = { peers -> handleDiscoveredPeers(peers) },
        onDiscoveryStateChanged = { running ->
            _uiState.update { it.copy(isDiscovering = running) }
        }
    )

    private val transport = LanTransport(
        store = store,
        onServerStarted = { port, ip ->
            _uiState.update {
                it.copy(
                    localPort = port,
                    localIp = ip,
                    isServerRunning = true
                )
            }
            discoveryManager.start(_uiState.value.profile, port)
            notifications.updateServiceNotification(serviceStatusText())
        },
        onPacketReceived = { packet -> handleIncomingPacket(packet) }
    )

    private val webServer = LanWebServer(
        context = appContext,
        store = store,
        handler = this,
        onServerStarted = { port ->
            _uiState.update { it.copy(webPort = port) }
            notifications.updateServiceNotification(serviceStatusText())
        }
    )

    init {
        val loaded = store.load()
        _uiState.update {
            it.copy(
                profile = loaded.profile,
                knownPeers = loaded.knownPeers,
                chats = loaded.chats.sortedByDescending { chat -> chat.updatedAtMs },
                messagesByChat = loaded.messagesByChat,
                settings = loaded.settings,
                pairedIds = loaded.pairedIds,
                isAppLocked = loaded.settings.appPinEnabled && loaded.settings.appPin.isNotBlank()
            )
        }
        ensureStarted()
    }

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground = inForeground
        if (!inForeground) {
            val s = _uiState.value.settings
            if (s.appPinEnabled && s.appPin.isNotBlank()) {
                _uiState.update { it.copy(isAppLocked = true) }
            }
        }
    }

    fun unlockApp(pin: String): Boolean {
        val s = _uiState.value.settings
        if (!s.appPinEnabled || s.appPin.isBlank() || pin == s.appPin) {
            _uiState.update { it.copy(isAppLocked = false) }
            return true
        }
        return false
    }

    fun ensureStarted() {
        if (serversRunning.compareAndSet(false, true)) {
            transport.start()
            webServer.start()
        }
    }

    fun stopServers() {
        serversRunning.set(false)
        discoveryManager.stop()
        transport.stop()
        webServer.stop()
        _uiState.update { it.copy(isServerRunning = false, isDiscovering = false) }
    }

    fun serviceStatusText(): String {
        val state = _uiState.value
        return if (state.localIp != null && state.webPort > 0) {
            "Web: http://${state.localIp}:${state.webPort}"
        } else if (state.localIp != null && state.localPort > 0) {
            "Listening on ${state.localIp}:${state.localPort}"
        } else {
            "Starting local listener & web app..."
        }
    }

    fun navigateTo(screen: AppScreen) {
        _uiState.update { state ->
            val updatedChats = if (screen is AppScreen.ChatRoom) {
                state.chats.map { chat ->
                    if (chat.id == screen.chatId) chat.copy(unreadCount = 0) else chat
                }
            } else state.chats
            state.copy(
                currentScreen = screen,
                chats = updatedChats,
                statusBanner = null
            )
        }
        if (screen is AppScreen.ChatRoom) persistCurrentState()
    }

    fun navigateBack() {
        when (_uiState.value.currentScreen) {
            AppScreen.Chats -> Unit
            AppScreen.Discover, AppScreen.CreateGroup, AppScreen.Settings, is AppScreen.ChatRoom -> {
                navigateTo(AppScreen.Chats)
            }
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    fun refreshDiscovery() {
        ensureStarted()
        discoveryManager.refresh()
        _uiState.update { it.copy(statusBanner = "Scanning local Wi-Fi for devices...") }
    }

    fun updateDeviceName(newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return
        val updatedProfile = _uiState.value.profile.copy(name = trimmed.take(32))
        _uiState.update {
            it.copy(
                profile = updatedProfile,
                statusBanner = "Name updated to ${updatedProfile.name}"
            )
        }
        discoveryManager.updateProfile(updatedProfile)
        persistAndBroadcast()
    }

    fun updateSecuritySettings(transform: (SecuritySettings) -> SecuritySettings) {
        _uiState.update { state ->
            val updated = transform(state.settings)
            state.copy(
                settings = updated,
                isAppLocked = if (!updated.appPinEnabled) false else state.isAppLocked
            )
        }
        persistAndBroadcast()
    }

    fun regenerateShareCode() {
        val newCode = generateRandomPin(4)
        _uiState.update { state ->
            state.copy(
                settings = state.settings.copy(shareCode = newCode),
                pairedIds = emptySet(),
                statusBanner = "Neuer Teilungs-Code: $newCode"
            )
        }
        persistAndBroadcast()
    }

    fun resetPairedDevices() {
        _uiState.update {
            it.copy(
                pairedIds = emptySet(),
                statusBanner = "Alle gekoppelten Geräte zurückgesetzt"
            )
        }
        persistAndBroadcast()
    }

    fun connectByManualAddress(rawHost: String, rawPort: String) {
        val host = rawHost.trim()
        val port = rawPort.trim().toIntOrNull() ?: LanTransport.DEFAULT_PORT
        if (host.isBlank() || port !in 1..65535) {
            _uiState.update { it.copy(statusBanner = "Enter a valid IP address and port") }
            return
        }
        scope.launch {
            val state = _uiState.value
            val ack = transport.sendHello(host, port, state.profile, state.settings.shareCode)
            if (ack != null) {
                val syntheticId = "manual:$host:$port"
                val existing = state.knownPeers.firstOrNull { it.host == host && it.port == port }
                val peer = existing?.copy(isOnline = true, lastSeenMs = System.currentTimeMillis())
                    ?: PeerEndpoint(
                        id = syntheticId,
                        name = "$host:$port",
                        host = host,
                        port = port,
                        isOnline = true
                    )
                mergeKnownPeer(peer)
                _uiState.update {
                    it.copy(
                        discoveredPeers = mergePeersWithWeb(it.discoveredPeers.filterNot { p -> p.id == peer.id } + peer),
                        statusBanner = "Connected to ${peer.name}"
                    )
                }
                openOrCreateDirectChat(peer)
            } else {
                _uiState.update { it.copy(statusBanner = "Could not reach $host:$port") }
            }
        }
    }

    fun openOrCreateDirectChat(peer: PeerEndpoint) {
        val state = _uiState.value
        val chatId = directChatIdFor(state.profile.id, peer.id)
        val existing = state.chats.firstOrNull { it.id == chatId }
        val now = System.currentTimeMillis()

        val updatedChats = if (existing == null) {
            val newChat = ChatThread(
                id = chatId,
                title = peer.name,
                kind = ChatKind.DIRECT,
                memberIds = listOf(state.profile.id, peer.id),
                memberNames = mapOf(state.profile.id to state.profile.name, peer.id to peer.name),
                createdAtMs = now,
                updatedAtMs = now,
                lastMessagePreview = "Tap to start chatting"
            )
            (state.chats + newChat).sortedByDescending { it.updatedAtMs }
        } else {
            state.chats.map {
                if (it.id == chatId) {
                    it.copy(
                        title = peer.name,
                        unreadCount = 0,
                        memberNames = it.memberNames + (peer.id to peer.name) + (state.profile.id to state.profile.name)
                    )
                } else it
            }.sortedByDescending { it.updatedAtMs }
        }

        _uiState.update {
            it.copy(
                chats = updatedChats,
                currentScreen = AppScreen.ChatRoom(chatId),
                statusBanner = null
            )
        }
        persistAndBroadcast()

        if (existing == null && peer.isOnline && !isWebPeer(peer)) {
            scope.launch {
                transport.sendHello(peer.host, peer.port, state.profile, state.settings.shareCode)
            }
        }
    }

    fun createGroupChat(groupName: String, selectedPeers: List<PeerEndpoint>) {
        val trimmedName = groupName.trim()
        if (trimmedName.isBlank()) {
            _uiState.update { it.copy(statusBanner = "Enter a group name") }
            return
        }
        if (selectedPeers.isEmpty()) {
            _uiState.update { it.copy(statusBanner = "Select at least one device for the group") }
            return
        }

        val state = _uiState.value
        val now = System.currentTimeMillis()
        val chatId = "grp:${UUID.randomUUID()}"
        val memberIds = (selectedPeers.map { it.id } + state.profile.id).distinct()
        val memberNames = buildMap {
            put(state.profile.id, state.profile.name)
            selectedPeers.forEach { put(it.id, it.name) }
        }

        val newGroup = ChatThread(
            id = chatId,
            title = trimmedName,
            kind = ChatKind.GROUP,
            memberIds = memberIds,
            memberNames = memberNames,
            createdAtMs = now,
            updatedAtMs = now,
            lastMessagePreview = "Group created with ${selectedPeers.size} device(s)"
        )

        val systemMsg = ChatMessage(
            chatId = chatId,
            senderId = state.profile.id,
            senderName = state.profile.name,
            type = MessageType.SYSTEM,
            text = "${state.profile.name} created group \"$trimmedName\"",
            timestampMs = now,
            status = MessageStatus.SENT
        )

        _uiState.update { current ->
            val messages = current.messagesByChat[chatId].orEmpty() + systemMsg
            current.copy(
                chats = (current.chats + newGroup).sortedByDescending { it.updatedAtMs },
                messagesByChat = current.messagesByChat + (chatId to messages),
                currentScreen = AppScreen.ChatRoom(chatId),
                statusBanner = null
            )
        }
        persistAndBroadcast()

        val inviteEnvelope = WireEnvelope(
            packetType = LanTransport.PACKET_GROUP_INVITE,
            messageId = systemMsg.id,
            chatId = chatId,
            chatKind = ChatKind.GROUP,
            chatTitle = trimmedName,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = memberIds,
            memberNames = memberNames,
            text = systemMsg.text,
            timestampMs = now,
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(newGroup, inviteEnvelope, null, state.profile.id)
    }

    override fun updateGroupChat(
        chatId: String,
        newTitle: String,
        memberIds: List<String>,
        actorName: String
    ): Boolean {
        val trimmedTitle = newTitle.trim()
        val state = _uiState.value
        val existing = state.chats.firstOrNull { it.id == chatId && it.kind == ChatKind.GROUP } ?: return false
        val finalTitle = trimmedTitle.ifBlank { existing.title }
        val finalMembers = (memberIds + state.profile.id).distinct()
        val finalNames = buildMap {
            putAll(existing.memberNames)
            finalMembers.forEach { id ->
                if (!containsKey(id)) {
                    put(
                        id,
                        when (id) {
                            state.profile.id -> state.profile.name
                            else -> webClients[id]?.name ?: state.peerById(id)?.name ?: "Device"
                        }
                    )
                }
            }
        }
        val now = System.currentTimeMillis()
        val sysMsg = ChatMessage(
            chatId = chatId,
            senderId = state.profile.id,
            senderName = actorName,
            type = MessageType.SYSTEM,
            text = "$actorName updated group \"$finalTitle\" (${finalMembers.size} members)",
            timestampMs = now,
            status = MessageStatus.SENT
        )

        var updatedGroup: ChatThread? = null
        _uiState.update { current ->
            val updated = current.chats.map { chat ->
                if (chat.id == chatId) {
                    chat.copy(
                        title = finalTitle,
                        memberIds = finalMembers,
                        memberNames = finalNames,
                        updatedAtMs = now,
                        lastMessagePreview = sysMsg.text
                    ).also { updatedGroup = it }
                } else chat
            }.sortedByDescending { it.updatedAtMs }
            val msgs = current.messagesByChat[chatId].orEmpty() + sysMsg
            current.copy(chats = updated, messagesByChat = current.messagesByChat + (chatId to msgs))
        }
        persistAndBroadcast()

        updatedGroup?.let { group ->
            val env = WireEnvelope(
                packetType = LanTransport.PACKET_GROUP_UPDATE,
                messageId = sysMsg.id,
                chatId = group.id,
                chatKind = ChatKind.GROUP,
                chatTitle = group.title,
                senderId = state.profile.id,
                senderName = state.profile.name,
                senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
                memberIds = group.memberIds,
                memberNames = group.memberNames,
                text = sysMsg.text,
                timestampMs = now,
                shareCode = state.settings.shareCode
            )
            forwardToLanPeers(group, env, null, state.profile.id)
        }
        return true
    }

    override fun clearChatHistory(chatId: String): Boolean {
        val state = _uiState.value
        val existingMsgs = state.messagesByChat[chatId].orEmpty()
        existingMsgs.forEach { msg -> store.deleteAttachmentFile(msg.attachment?.localPath) }
        _uiState.update { current ->
            val updatedChats = current.chats.map { chat ->
                if (chat.id == chatId) {
                    chat.copy(lastMessagePreview = "Chat cleared", unreadCount = 0)
                } else chat
            }
            current.copy(
                chats = updatedChats,
                messagesByChat = current.messagesByChat + (chatId to emptyList())
            )
        }
        persistAndBroadcast()
        return true
    }

    override fun deleteChatThread(chatId: String): Boolean {
        val state = _uiState.value
        val existingMsgs = state.messagesByChat[chatId].orEmpty()
        existingMsgs.forEach { msg -> store.deleteAttachmentFile(msg.attachment?.localPath) }
        _uiState.update { current ->
            val nextScreen = if ((current.currentScreen as? AppScreen.ChatRoom)?.chatId == chatId) {
                AppScreen.Chats
            } else current.currentScreen
            current.copy(
                chats = current.chats.filterNot { it.id == chatId },
                messagesByChat = current.messagesByChat - chatId,
                currentScreen = nextScreen
            )
        }
        persistAndBroadcast()
        return true
    }

    fun deleteMessage(chatId: String, messageId: String) {
        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        val target = state.messagesByChat[chatId].orEmpty().firstOrNull { it.id == messageId } ?: return
        store.deleteAttachmentFile(target.attachment?.localPath)

        _uiState.update { current ->
            val remaining = current.messagesByChat[chatId].orEmpty().filterNot { it.id == messageId }
            val lastPreview = remaining.lastOrNull()?.let { messagePreview(it) } ?: "No messages"
            val updatedChats = current.chats.map { c ->
                if (c.id == chatId) c.copy(lastMessagePreview = lastPreview) else c
            }
            current.copy(
                chats = updatedChats,
                messagesByChat = current.messagesByChat + (chatId to remaining)
            )
        }
        persistAndBroadcast()

        val env = WireEnvelope(
            packetType = LanTransport.PACKET_DELETE_MSG,
            messageId = messageId,
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = "",
            timestampMs = System.currentTimeMillis(),
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(chat, env, null, state.profile.id)
    }

    fun toggleReaction(chatId: String, messageId: String, emoji: String, actorId: String? = null) {
        val state = _uiState.value
        val userId = actorId ?: state.profile.id
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        _uiState.update { current ->
            val updatedMsgs = current.messagesByChat[chatId].orEmpty().map { msg ->
                if (msg.id == messageId) {
                    val map = msg.reactions.toMutableMap()
                    val users = map[emoji].orEmpty().toMutableList()
                    if (users.contains(userId)) users.remove(userId) else users.add(userId)
                    if (users.isEmpty()) map.remove(emoji) else map[emoji] = users
                    msg.copy(reactions = map)
                } else msg
            }
            current.copy(messagesByChat = current.messagesByChat + (chatId to updatedMsgs))
        }
        persistAndBroadcast()

        if (actorId == null || actorId == state.profile.id) {
            val env = WireEnvelope(
                packetType = LanTransport.PACKET_REACT,
                messageId = messageId,
                chatId = chat.id,
                chatKind = chat.kind,
                chatTitle = chat.title,
                senderId = state.profile.id,
                senderName = state.profile.name,
                senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
                memberIds = chat.memberIds,
                memberNames = chat.memberNames,
                text = "",
                timestampMs = System.currentTimeMillis(),
                emoji = emoji,
                shareCode = state.settings.shareCode
            )
            forwardToLanPeers(chat, env, null, state.profile.id)
        }
    }

    fun setLocalTyping(chatId: String, isTyping: Boolean) {
        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        updateTypingState(chatId, state.profile.id, state.profile.name, isTyping)

        val env = WireEnvelope(
            packetType = LanTransport.PACKET_TYPING,
            messageId = "typing-${System.currentTimeMillis()}",
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = if (isTyping) "1" else "0",
            timestampMs = System.currentTimeMillis(),
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(chat, env, null, state.profile.id)
    }

    private fun updateTypingState(chatId: String, senderId: String, senderName: String, isTyping: Boolean) {
        val map = typingTimestamps.getOrPut(chatId) { ConcurrentHashMap() }
        if (isTyping) {
            map[senderId] = senderName to (System.currentTimeMillis() + TYPING_TTL_MS)
        } else {
            map.remove(senderId)
        }
        emitTypingSnapshot(chatId)
        if (isTyping) {
            scope.launch {
                delay(TYPING_TTL_MS + 150)
                emitTypingSnapshot(chatId)
            }
        }
    }

    private fun emitTypingSnapshot(chatId: String) {
        val now = System.currentTimeMillis()
        val map = typingTimestamps[chatId] ?: return
        map.entries.removeIf { it.value.second < now }
        val activeIds = map.keys.toList()
        _uiState.update { state ->
            state.copy(typingByChat = state.typingByChat + (chatId to activeIds))
        }
        webServer.broadcastUpdate("typing")
    }

    fun sendTextMessage(chatId: String, rawText: String, replyTo: ChatMessage? = null) {
        val text = rawText.trim()
        if (text.isBlank()) return

        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        val now = System.currentTimeMillis()
        val message = ChatMessage(
            chatId = chatId,
            senderId = state.profile.id,
            senderName = state.profile.name,
            type = MessageType.TEXT,
            text = text,
            timestampMs = now,
            status = MessageStatus.SENDING,
            replyToMessageId = replyTo?.id,
            replySenderName = replyTo?.senderName,
            replyPreviewText = replyTo?.let { messagePreview(it) }
        )

        appendMessageAndUpdateChat(chatId, message, text, incrementUnreadForOthers = false)
        setLocalTyping(chatId, false)

        val envelope = WireEnvelope(
            packetType = LanTransport.PACKET_TEXT,
            messageId = message.id,
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = text,
            timestampMs = now,
            replyToMessageId = message.replyToMessageId,
            replySenderName = message.replySenderName,
            replyPreviewText = message.replyPreviewText,
            shareCode = state.settings.shareCode
        )

        dispatchToChatMembers(chat, envelope, null, message.id, state.profile.id)
    }

    fun sendFileMessage(chatId: String, uri: Uri, replyTo: ChatMessage? = null) {
        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId } ?: return
        val messageId = UUID.randomUUID().toString()

        scope.launch {
            val attachment = store.copyUriToAttachments(uri, messageId)
            if (attachment == null) {
                _uiState.update { it.copy(statusBanner = "Could not read selected file") }
                return@launch
            }
            val isAudio = attachment.mimeType.startsWith("audio/", ignoreCase = true)
            sendAttachmentInternal(chat, messageId, attachment, isAudio, replyTo)
        }
    }

    fun sendVoiceMessage(chatId: String, file: File, durationMs: Long, replyTo: ChatMessage? = null) {
        val chat = _uiState.value.chats.firstOrNull { it.id == chatId } ?: return
        val messageId = file.nameWithoutExtension.substringBefore("_voice").ifBlank { UUID.randomUUID().toString() }
        val attachment = AttachmentInfo(
            fileName = file.name,
            mimeType = "audio/mp4",
            sizeBytes = file.length(),
            localPath = file.absolutePath,
            durationMs = durationMs
        )
        sendAttachmentInternal(chat, messageId, attachment, isAudio = true, replyTo = replyTo)
    }

    private fun sendAttachmentInternal(
        chat: ChatThread,
        messageId: String,
        attachment: AttachmentInfo,
        isAudio: Boolean,
        replyTo: ChatMessage?
    ) {
        val state = _uiState.value
        val now = System.currentTimeMillis()
        val msgType = if (isAudio) MessageType.AUDIO else MessageType.FILE
        val preview = if (isAudio) "Voice message" else "File: ${attachment.fileName}"
        val message = ChatMessage(
            id = messageId,
            chatId = chat.id,
            senderId = state.profile.id,
            senderName = state.profile.name,
            type = msgType,
            text = if (isAudio) "Voice message" else attachment.fileName,
            timestampMs = now,
            status = MessageStatus.SENDING,
            attachment = attachment,
            replyToMessageId = replyTo?.id,
            replySenderName = replyTo?.senderName,
            replyPreviewText = replyTo?.let { messagePreview(it) }
        )
        appendMessageAndUpdateChat(chat.id, message, preview, incrementUnreadForOthers = false)

        val envelope = WireEnvelope(
            packetType = if (isAudio) LanTransport.PACKET_AUDIO else LanTransport.PACKET_FILE,
            messageId = messageId,
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = message.text,
            timestampMs = now,
            fileName = attachment.fileName,
            mimeType = attachment.mimeType,
            payloadSize = attachment.sizeBytes,
            durationMs = attachment.durationMs,
            replyToMessageId = message.replyToMessageId,
            replySenderName = message.replySenderName,
            replyPreviewText = message.replyPreviewText,
            shareCode = state.settings.shareCode
        )
        dispatchToChatMembers(chat, envelope, File(attachment.localPath), messageId, state.profile.id)
    }

    // --- WebBridgeHandler ---

    override fun verifyAndPairWebClient(clientId: String, clientName: String, code: String): Boolean {
        val state = _uiState.value
        if (!state.settings.requireShareCode || code.trim() == state.settings.shareCode) {
            if (clientId.isNotBlank()) {
                _uiState.update { it.copy(pairedIds = it.pairedIds + clientId) }
                touchWebClient(clientId, clientName)
                persistAndBroadcast()
            }
            return true
        }
        return false
    }

    override fun isWebClientAuthorizedForSend(clientId: String, providedCode: String): WebActionResult {
        val s = _uiState.value.settings
        if (!s.requireShareCode) return WebActionResult(ok = true)
        return when (s.shareCodeMode) {
            ShareCodeMode.ONCE -> {
                if (_uiState.value.pairedIds.contains(clientId) || providedCode.trim() == s.shareCode) {
                    if (!_uiState.value.pairedIds.contains(clientId)) {
                        _uiState.update { it.copy(pairedIds = it.pairedIds + clientId) }
                        persistCurrentState()
                    }
                    WebActionResult(ok = true)
                } else {
                    WebActionResult(ok = false, error = "Pairing code required", codeRequired = true)
                }
            }
            ShareCodeMode.ALWAYS -> {
                if (providedCode.trim() == s.shareCode) {
                    WebActionResult(ok = true)
                } else {
                    WebActionResult(ok = false, error = "Share code required for every send", codeRequired = true)
                }
            }
        }
    }

    override fun getStateJson(clientId: String, clientName: String): String {
        if (clientId.isNotBlank()) touchWebClient(clientId, clientName)
        val state = _uiState.value
        val now = System.currentTimeMillis()

        val peersJson = JSONArray().apply {
            put(
                JSONObject()
                    .put("id", state.profile.id)
                    .put("name", state.profile.name)
                    .put("isOnline", true)
                    .put("kindLabel", "Android Host")
            )
            state.allSelectablePeers()
                .filter { it.id != clientId && it.id != state.profile.id }
                .forEach { peer ->
                    val isWeb = isWebPeer(peer)
                    val online = if (isWeb) {
                        val wc = webClients[peer.id]
                        wc != null && (now - wc.lastSeenMs) < WEB_ONLINE_WINDOW_MS
                    } else peer.isOnline
                    put(
                        JSONObject()
                            .put("id", peer.id)
                            .put("name", peer.name)
                            .put("isOnline", online)
                            .put("kindLabel", if (isWeb) "Browser" else "Android LAN")
                    )
                }
        }

        val visibleChats = state.chats.filter { it.memberIds.contains(clientId) }
        val chatsJson = JSONArray().apply {
            visibleChats.forEach { chat ->
                put(
                    JSONObject()
                        .put("id", chat.id)
                        .put("title", chat.title)
                        .put("kind", chat.kind.name)
                        .put("memberIds", JSONArray(chat.memberIds))
                        .put("memberNames", JSONObject(chat.memberNames))
                        .put("updatedAtMs", chat.updatedAtMs)
                        .put("lastMessagePreview", chat.lastMessagePreview)
                )
            }
        }

        val messagesJson = JSONObject().apply {
            visibleChats.forEach { chat ->
                put(
                    chat.id,
                    JSONArray().apply {
                        state.messagesByChat[chat.id].orEmpty().forEach { m ->
                            val obj = JSONObject()
                                .put("id", m.id)
                                .put("chatId", m.chatId)
                                .put("senderId", m.senderId)
                                .put("senderName", m.senderName)
                                .put("type", m.type.name)
                                .put("text", m.text)
                                .put("timestampMs", m.timestampMs)
                            m.replyToMessageId?.let { obj.put("replyToMessageId", it) }
                            m.replySenderName?.let { obj.put("replySenderName", it) }
                            m.replyPreviewText?.let { obj.put("replyPreviewText", it) }
                            if (m.reactions.isNotEmpty()) {
                                val rObj = JSONObject()
                                m.reactions.forEach { (emoji, users) -> rObj.put(emoji, JSONArray(users)) }
                                obj.put("reactions", rObj)
                            }
                            m.attachment?.let { att ->
                                obj.put(
                                    "attachment",
                                    JSONObject()
                                        .put("fileName", att.fileName)
                                        .put("mimeType", att.mimeType)
                                        .put("sizeBytes", att.sizeBytes)
                                        .put("durationMs", att.durationMs)
                                )
                            }
                            put(obj)
                        }
                    }
                )
            }
        }

        val typingJson = JSONObject().apply {
            visibleChats.forEach { chat ->
                val map = typingTimestamps[chat.id] ?: return@forEach
                val activeNames = map.entries
                    .filter { it.key != clientId && it.value.second >= now }
                    .map { it.value.first }
                if (activeNames.isNotEmpty()) {
                    put(chat.id, JSONArray(activeNames))
                }
            }
        }

        val securityJson = JSONObject()
            .put("requireShareCode", state.settings.requireShareCode)
            .put("shareCodeMode", state.settings.shareCodeMode.name)
            .put("isPaired", !state.settings.requireShareCode || state.pairedIds.contains(clientId))

        return JSONObject()
            .put("peers", peersJson)
            .put("chats", chatsJson)
            .put("messagesByChat", messagesJson)
            .put("typingByChat", typingJson)
            .put("security", securityJson)
            .toString()
    }

    override fun updateWebClientName(clientId: String, newName: String) {
        if (clientId.isBlank() || newName.isBlank()) return
        val trimmed = newName.trim().take(32)
        touchWebClient(clientId, trimmed)
        _uiState.update { state ->
            val updatedChats = state.chats.map { chat ->
                if (chat.memberIds.contains(clientId)) {
                    val updatedTitle = if (chat.kind == ChatKind.DIRECT && chat.memberIds.contains(state.profile.id)) {
                        trimmed
                    } else chat.title
                    chat.copy(
                        title = updatedTitle,
                        memberNames = chat.memberNames + (clientId to trimmed)
                    )
                } else chat
            }
            state.copy(chats = updatedChats)
        }
        persistAndBroadcast()
    }

    override fun openDirectChat(clientId: String, clientName: String, peerId: String): String {
        if (clientId.isBlank() || peerId.isBlank()) return ""
        touchWebClient(clientId, clientName)
        val state = _uiState.value
        val chatId = directChatIdFor(clientId, peerId)
        if (state.chats.any { it.id == chatId }) return chatId

        val targetName = when (peerId) {
            state.profile.id -> state.profile.name
            else -> webClients[peerId]?.name ?: state.peerById(peerId)?.name ?: "Device"
        }
        val title = if (peerId == state.profile.id) clientName else targetName
        val now = System.currentTimeMillis()
        val newChat = ChatThread(
            id = chatId,
            title = title,
            kind = ChatKind.DIRECT,
            memberIds = listOf(clientId, peerId),
            memberNames = mapOf(clientId to clientName, peerId to targetName),
            createdAtMs = now,
            updatedAtMs = now,
            lastMessagePreview = "Tap to start chatting"
        )
        _uiState.update { current ->
            current.copy(chats = (current.chats + newChat).sortedByDescending { it.updatedAtMs })
        }
        persistAndBroadcast()
        return chatId
    }

    override fun createGroupChat(
        clientId: String,
        clientName: String,
        groupName: String,
        memberIds: List<String>
    ): String {
        val trimmed = groupName.trim()
        if (clientId.isBlank() || trimmed.isBlank() || memberIds.isEmpty()) return ""
        touchWebClient(clientId, clientName)

        val state = _uiState.value
        val now = System.currentTimeMillis()
        val chatId = "grp:${UUID.randomUUID()}"
        val allMembers = (memberIds + clientId).distinct()
        val names = buildMap {
            allMembers.forEach { id ->
                val name = when (id) {
                    clientId -> clientName
                    state.profile.id -> state.profile.name
                    else -> webClients[id]?.name ?: state.peerById(id)?.name ?: "Device"
                }
                put(id, name)
            }
        }
        val group = ChatThread(
            id = chatId,
            title = trimmed,
            kind = ChatKind.GROUP,
            memberIds = allMembers,
            memberNames = names,
            createdAtMs = now,
            updatedAtMs = now,
            lastMessagePreview = "$clientName created group"
        )
        val systemMsg = ChatMessage(
            chatId = chatId,
            senderId = clientId,
            senderName = clientName,
            type = MessageType.SYSTEM,
            text = "$clientName created group \"$trimmed\"",
            timestampMs = now,
            status = MessageStatus.RECEIVED
        )

        _uiState.update { current ->
            val msgs = current.messagesByChat[chatId].orEmpty() + systemMsg
            current.copy(
                chats = (current.chats + group).sortedByDescending { it.updatedAtMs },
                messagesByChat = current.messagesByChat + (chatId to msgs)
            )
        }
        persistAndBroadcast()

        if (allMembers.contains(state.profile.id)) {
            maybeNotify(chatId, trimmed, clientName, "created group \"$trimmed\"", isGroup = true)
        }

        val inviteEnvelope = WireEnvelope(
            packetType = LanTransport.PACKET_GROUP_INVITE,
            messageId = systemMsg.id,
            chatId = chatId,
            chatKind = ChatKind.GROUP,
            chatTitle = trimmed,
            senderId = state.profile.id,
            senderName = state.profile.name,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = allMembers,
            memberNames = names,
            text = systemMsg.text,
            timestampMs = now,
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(group, inviteEnvelope, null, state.profile.id)
        return chatId
    }

    override fun sendTextFromWeb(
        chatId: String,
        clientId: String,
        clientName: String,
        text: String,
        replyToMessageId: String?
    ): WebActionResult {
        val clean = text.trim()
        if (clean.isBlank()) return WebActionResult(ok = false, error = "Empty message")
        touchWebClient(clientId, clientName)
        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId }
            ?: return WebActionResult(ok = false, error = "Chat not found")
        val replyMsg = replyToMessageId?.let { rid ->
            state.messagesByChat[chatId].orEmpty().firstOrNull { it.id == rid }
        }
        val now = System.currentTimeMillis()
        val msg = ChatMessage(
            chatId = chatId,
            senderId = clientId,
            senderName = clientName,
            type = MessageType.TEXT,
            text = clean,
            timestampMs = now,
            status = MessageStatus.RECEIVED,
            replyToMessageId = replyMsg?.id,
            replySenderName = replyMsg?.senderName,
            replyPreviewText = replyMsg?.let { messagePreview(it) }
        )
        appendMessageAndUpdateChat(chatId, msg, clean, incrementUnreadForOthers = true)
        updateTypingState(chatId, clientId, clientName, false)

        if (chat.memberIds.contains(state.profile.id)) {
            maybeNotify(chat.id, chat.title, clientName, clean, chat.kind == ChatKind.GROUP)
        }

        val envelope = WireEnvelope(
            packetType = LanTransport.PACKET_TEXT,
            messageId = msg.id,
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = clientId,
            senderName = clientName,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = clean,
            timestampMs = now,
            replyToMessageId = msg.replyToMessageId,
            replySenderName = msg.replySenderName,
            replyPreviewText = msg.replyPreviewText,
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(chat, envelope, null, state.profile.id)
        return WebActionResult(ok = true)
    }

    override fun sendFileFromWeb(
        chatId: String,
        clientId: String,
        clientName: String,
        messageId: String,
        attachment: AttachmentInfo,
        isAudio: Boolean,
        replyToMessageId: String?
    ): WebActionResult {
        touchWebClient(clientId, clientName)
        val state = _uiState.value
        val chat = state.chats.firstOrNull { it.id == chatId }
            ?: return WebActionResult(ok = false, error = "Chat not found")
        val replyMsg = replyToMessageId?.let { rid ->
            state.messagesByChat[chatId].orEmpty().firstOrNull { it.id == rid }
        }
        val now = System.currentTimeMillis()
        val msgType = if (isAudio) MessageType.AUDIO else MessageType.FILE
        val preview = if (isAudio) "Voice message" else "File: ${attachment.fileName}"
        val msg = ChatMessage(
            id = messageId,
            chatId = chatId,
            senderId = clientId,
            senderName = clientName,
            type = msgType,
            text = if (isAudio) "Voice message" else attachment.fileName,
            timestampMs = now,
            status = MessageStatus.RECEIVED,
            attachment = attachment,
            replyToMessageId = replyMsg?.id,
            replySenderName = replyMsg?.senderName,
            replyPreviewText = replyMsg?.let { messagePreview(it) }
        )
        appendMessageAndUpdateChat(chatId, msg, preview, incrementUnreadForOthers = true)

        if (chat.memberIds.contains(state.profile.id)) {
            maybeNotify(chat.id, chat.title, clientName, preview, chat.kind == ChatKind.GROUP)
        }

        val envelope = WireEnvelope(
            packetType = if (isAudio) LanTransport.PACKET_AUDIO else LanTransport.PACKET_FILE,
            messageId = messageId,
            chatId = chat.id,
            chatKind = chat.kind,
            chatTitle = chat.title,
            senderId = clientId,
            senderName = clientName,
            senderPort = state.localPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            memberIds = chat.memberIds,
            memberNames = chat.memberNames,
            text = msg.text,
            timestampMs = now,
            fileName = attachment.fileName,
            mimeType = attachment.mimeType,
            payloadSize = attachment.sizeBytes,
            durationMs = attachment.durationMs,
            replyToMessageId = msg.replyToMessageId,
            replySenderName = msg.replySenderName,
            replyPreviewText = msg.replyPreviewText,
            shareCode = state.settings.shareCode
        )
        forwardToLanPeers(chat, envelope, File(attachment.localPath), state.profile.id)
        return WebActionResult(ok = true)
    }

    override fun toggleReactionFromWeb(chatId: String, messageId: String, clientId: String, emoji: String): Boolean {
        if (emoji.isBlank()) return false
        toggleReaction(chatId, messageId, emoji, actorId = clientId)
        return true
    }

    override fun deleteMessageFromWeb(chatId: String, messageId: String): Boolean {
        deleteMessage(chatId, messageId)
        return true
    }

    override fun setTypingFromWeb(chatId: String, clientId: String, clientName: String, isTyping: Boolean) {
        touchWebClient(clientId, clientName)
        updateTypingState(chatId, clientId, clientName, isTyping)
    }

    override fun findAttachmentByMessageId(messageId: String): AttachmentInfo? {
        _uiState.value.messagesByChat.values.forEach { list ->
            val found = list.firstOrNull { it.id == messageId }?.attachment
            if (found != null) return found
        }
        return null
    }

    private fun maybeNotify(chatId: String, title: String, senderName: String, body: String, isGroup: Boolean) {
        val viewingThisChat = appInForeground && (_uiState.value.currentScreen as? AppScreen.ChatRoom)?.chatId == chatId
        if (!viewingThisChat) {
            notifications.notifyIncomingMessage(
                chatId = chatId,
                title = title,
                senderName = senderName,
                body = body,
                isGroup = isGroup
            )
        }
    }

    private fun touchWebClient(clientId: String, clientName: String) {
        val now = System.currentTimeMillis()
        val peer = PeerEndpoint(
            id = clientId,
            name = clientName.ifBlank { "Browser Device" },
            host = WEB_HOST_MARKER,
            port = 0,
            lastSeenMs = now,
            isOnline = true
        )
        val previous = webClients.put(clientId, peer)
        val changed = previous == null || previous.name != peer.name || (now - previous.lastSeenMs) > WEB_ONLINE_WINDOW_MS
        if (changed) {
            mergeKnownPeer(peer)
            _uiState.update { state ->
                val lanOnly = state.discoveredPeers.filterNot { isWebPeer(it) }
                state.copy(discoveredPeers = mergePeersWithWeb(lanOnly))
            }
            webServer.broadcastUpdate("peers")
        }
    }

    private fun mergePeersWithWeb(lanPeers: List<PeerEndpoint>): List<PeerEndpoint> {
        val now = System.currentTimeMillis()
        val activeWeb = webClients.values.map {
            it.copy(isOnline = (now - it.lastSeenMs) < WEB_ONLINE_WINDOW_MS)
        }
        return (lanPeers + activeWeb)
            .distinctBy { it.id }
            .sortedWith(compareByDescending<PeerEndpoint> { it.isOnline }.thenBy { it.name.lowercase() })
    }

    private fun dispatchToChatMembers(
        chat: ChatThread,
        envelope: WireEnvelope,
        attachmentFile: File?,
        messageId: String,
        excludeSenderId: String
    ) {
        scope.launch {
            val state = _uiState.value
            val members = chat.memberIds.filter { it != excludeSenderId }
            val webTargets = members.filter { id ->
                val p = state.peerById(id)
                (p != null && isWebPeer(p)) || id.startsWith("web:")
            }
            val lanTargets = members.mapNotNull { memberId ->
                state.peerById(memberId)?.takeUnless { isWebPeer(it) }
            }

            if (webTargets.isEmpty() && lanTargets.isEmpty()) {
                updateMessageStatus(chat.id, messageId, MessageStatus.FAILED)
                _uiState.update { it.copy(statusBanner = "No reachable device for this chat") }
                return@launch
            }

            var anySucceeded = webTargets.isNotEmpty()
            lanTargets.forEach { target ->
                val ok = transport.sendPacket(target.host, target.port, envelope, attachmentFile)
                if (ok) anySucceeded = true
            }

            updateMessageStatus(
                chat.id,
                messageId,
                if (anySucceeded) MessageStatus.SENT else MessageStatus.FAILED
            )
        }
    }

    private fun forwardToLanPeers(
        chat: ChatThread,
        envelope: WireEnvelope,
        attachmentFile: File?,
        excludeSenderId: String
    ) {
        scope.launch {
            val state = _uiState.value
            val lanTargets = chat.memberIds
                .filter { it != excludeSenderId }
                .mapNotNull { memberId -> state.peerById(memberId)?.takeUnless { isWebPeer(it) } }
            lanTargets.forEach { target ->
                transport.sendPacket(target.host, target.port, envelope, attachmentFile)
            }
        }
    }

    private fun handleDiscoveredPeers(peers: List<PeerEndpoint>) {
        _uiState.update { state ->
            val knownMap = state.knownPeers.associateBy { it.id }.toMutableMap()
            peers.forEach { peer -> knownMap[peer.id] = peer.copy(lastSeenMs = System.currentTimeMillis()) }
            val updatedChats = state.chats.map { chat ->
                if (chat.kind == ChatKind.DIRECT) {
                    val otherId = chat.memberIds.firstOrNull { it != state.profile.id }
                    val updatedPeer = otherId?.let { id -> peers.firstOrNull { it.id == id } }
                    if (updatedPeer != null) {
                        chat.copy(
                            title = updatedPeer.name,
                            memberNames = chat.memberNames + (updatedPeer.id to updatedPeer.name)
                        )
                    } else chat
                } else chat
            }
            state.copy(
                discoveredPeers = mergePeersWithWeb(peers),
                knownPeers = knownMap.values.sortedByDescending { it.lastSeenMs },
                chats = updatedChats
            )
        }
        persistAndBroadcast()
    }

    private fun handleIncomingPacket(packet: IncomingPacket): String {
        val env = packet.envelope
        val state = _uiState.value
        if (env.senderId.isBlank() || env.senderId == state.profile.id) return "OK"

        // Check share code for LAN peers if enabled
        if (state.settings.requireShareCode && env.packetType != LanTransport.PACKET_TYPING) {
            val isPaired = state.pairedIds.contains(env.senderId)
            val needsCode = state.settings.shareCodeMode == ShareCodeMode.ALWAYS || !isPaired
            if (needsCode) {
                if (env.shareCode.trim() != state.settings.shareCode) {
                    return "ERR_CODE"
                }
                if (!isPaired) {
                    _uiState.update { it.copy(pairedIds = it.pairedIds + env.senderId) }
                }
            }
        }

        val senderPeer = PeerEndpoint(
            id = env.senderId,
            name = env.senderName,
            host = packet.remoteHost,
            port = env.senderPort.takeIf { it > 0 } ?: LanTransport.DEFAULT_PORT,
            lastSeenMs = System.currentTimeMillis(),
            isOnline = true
        )
        mergeKnownPeer(senderPeer)

        if (env.packetType == LanTransport.PACKET_HELLO) {
            _uiState.update { current ->
                val lanOnly = current.discoveredPeers.filterNot { isWebPeer(it) || it.id == senderPeer.id } + senderPeer
                current.copy(discoveredPeers = mergePeersWithWeb(lanOnly))
            }
            webServer.broadcastUpdate("peers")
            return "OK"
        }

        val chatId = if (env.chatKind == ChatKind.DIRECT) {
            directChatIdFor(state.profile.id, env.senderId)
        } else {
            env.chatId.ifBlank { "grp:${env.messageId}" }
        }

        when (env.packetType) {
            LanTransport.PACKET_TYPING -> {
                updateTypingState(chatId, env.senderId, env.senderName, env.text == "1")
                return "OK"
            }
            LanTransport.PACKET_REACT -> {
                toggleReaction(chatId, env.messageId, env.emoji, actorId = env.senderId)
                return "OK"
            }
            LanTransport.PACKET_DELETE_MSG -> {
                _uiState.update { current ->
                    val remaining = current.messagesByChat[chatId].orEmpty().filterNot { it.id == env.messageId }
                    current.copy(messagesByChat = current.messagesByChat + (chatId to remaining))
                }
                persistAndBroadcast()
                return "OK"
            }
        }

        val isChatOpen = appInForeground && (state.currentScreen as? AppScreen.ChatRoom)?.chatId == chatId
        val messageType = when (env.packetType) {
            LanTransport.PACKET_FILE -> MessageType.FILE
            LanTransport.PACKET_AUDIO -> MessageType.AUDIO
            LanTransport.PACKET_GROUP_INVITE, LanTransport.PACKET_GROUP_UPDATE -> MessageType.SYSTEM
            else -> MessageType.TEXT
        }

        val preview = when (messageType) {
            MessageType.FILE -> "File: ${packet.attachment?.fileName ?: env.fileName}"
            MessageType.AUDIO -> "Voice message"
            MessageType.SYSTEM -> env.text.ifBlank { "Group updated" }
            MessageType.TEXT -> env.text
        }

        val msg = ChatMessage(
            id = env.messageId.ifBlank { UUID.randomUUID().toString() },
            chatId = chatId,
            senderId = env.senderId,
            senderName = env.senderName,
            type = messageType,
            text = env.text,
            timestampMs = env.timestampMs,
            status = MessageStatus.RECEIVED,
            attachment = packet.attachment,
            replyToMessageId = env.replyToMessageId,
            replySenderName = env.replySenderName,
            replyPreviewText = env.replyPreviewText
        )

        var resolvedTitle = env.senderName
        _uiState.update { current ->
            val existingChat = current.chats.firstOrNull { it.id == chatId }
            val mergedMembers = if (env.chatKind == ChatKind.DIRECT) {
                listOf(current.profile.id, env.senderId)
            } else if (env.packetType == LanTransport.PACKET_GROUP_UPDATE) {
                (env.memberIds + current.profile.id).distinct()
            } else {
                (existingChat?.memberIds.orEmpty() + env.memberIds + env.senderId + current.profile.id).distinct()
            }
            val mergedNames = buildMap {
                putAll(existingChat?.memberNames.orEmpty())
                putAll(env.memberNames)
                put(env.senderId, env.senderName)
                put(current.profile.id, current.profile.name)
            }
            val chatTitle = if (env.chatKind == ChatKind.DIRECT) {
                env.senderName
            } else {
                env.chatTitle.ifBlank { existingChat?.title ?: "Group Chat" }
            }
            resolvedTitle = chatTitle

            val updatedChat = (existingChat ?: ChatThread(
                id = chatId,
                title = chatTitle,
                kind = env.chatKind,
                memberIds = mergedMembers,
                memberNames = mergedNames,
                createdAtMs = env.timestampMs
            )).copy(
                title = chatTitle,
                memberIds = mergedMembers,
                memberNames = mergedNames,
                updatedAtMs = env.timestampMs,
                lastMessagePreview = preview,
                unreadCount = if (isChatOpen) 0 else (existingChat?.unreadCount ?: 0) + 1
            )

            val otherChats = current.chats.filterNot { it.id == chatId }
            val existingMessages = current.messagesByChat[chatId].orEmpty()
            val updatedMessages = if (existingMessages.any { it.id == msg.id }) existingMessages else existingMessages + msg

            val lanOnly = current.discoveredPeers.filterNot { isWebPeer(it) || it.id == senderPeer.id } + senderPeer

            current.copy(
                discoveredPeers = mergePeersWithWeb(lanOnly),
                chats = (otherChats + updatedChat).sortedByDescending { it.updatedAtMs },
                messagesByChat = current.messagesByChat + (chatId to updatedMessages)
            )
        }
        persistAndBroadcast()
        maybeNotify(chatId, resolvedTitle, env.senderName, preview, env.chatKind == ChatKind.GROUP)
        return "OK"
    }

    private fun appendMessageAndUpdateChat(
        chatId: String,
        message: ChatMessage,
        preview: String,
        incrementUnreadForOthers: Boolean
    ) {
        _uiState.update { current ->
            val isOpen = appInForeground && (current.currentScreen as? AppScreen.ChatRoom)?.chatId == chatId
            val messages = current.messagesByChat[chatId].orEmpty() + message
            val chats = current.chats.map { chat ->
                if (chat.id == chatId) {
                    chat.copy(
                        updatedAtMs = message.timestampMs,
                        lastMessagePreview = preview,
                        unreadCount = if (incrementUnreadForOthers && !isOpen) chat.unreadCount + 1 else 0
                    )
                } else chat
            }.sortedByDescending { it.updatedAtMs }
            current.copy(
                chats = chats,
                messagesByChat = current.messagesByChat + (chatId to messages)
            )
        }
        persistAndBroadcast()
    }

    private fun updateMessageStatus(chatId: String, messageId: String, status: MessageStatus) {
        _uiState.update { current ->
            val messages = current.messagesByChat[chatId].orEmpty().map { msg ->
                if (msg.id == messageId) msg.copy(status = status) else msg
            }
            current.copy(messagesByChat = current.messagesByChat + (chatId to messages))
        }
        persistAndBroadcast()
    }

    private fun mergeKnownPeer(peer: PeerEndpoint) {
        _uiState.update { current ->
            val next = (current.knownPeers.filterNot { it.id == peer.id } + peer)
                .sortedByDescending { it.lastSeenMs }
            current.copy(knownPeers = next)
        }
        persistCurrentState()
    }

    private fun persistAndBroadcast() {
        persistCurrentState()
        webServer.broadcastUpdate("update")
    }

    private fun persistCurrentState() {
        val state = _uiState.value
        val snapshot = PersistedState(
            profile = state.profile,
            knownPeers = state.knownPeers,
            chats = state.chats,
            messagesByChat = state.messagesByChat,
            settings = state.settings,
            pairedIds = state.pairedIds
        )
        scope.launch { store.save(snapshot) }
    }

    private fun messagePreview(msg: ChatMessage): String = when (msg.type) {
        MessageType.AUDIO -> "Voice message"
        MessageType.FILE -> "File: ${msg.attachment?.fileName ?: msg.text}"
        else -> msg.text
    }

    private fun isWebPeer(peer: PeerEndpoint): Boolean =
        peer.host == WEB_HOST_MARKER || peer.id.startsWith("web:")

    companion object {
        private const val WEB_HOST_MARKER = "web"
        private const val WEB_ONLINE_WINDOW_MS = 12_000L
        private const val TYPING_TTL_MS = 4_000L

        @Volatile
        private var instance: LocalChatRuntime? = null

        fun get(context: Context): LocalChatRuntime {
            return instance ?: synchronized(this) {
                instance ?: LocalChatRuntime(context.applicationContext).also { instance = it }
            }
        }
    }
}
