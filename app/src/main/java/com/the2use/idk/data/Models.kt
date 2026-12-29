package com.the2use.idk.data

import java.util.UUID

enum class ChatKind {
    DIRECT,
    GROUP
}

enum class MessageType {
    TEXT,
    FILE,
    AUDIO,
    SYSTEM
}

enum class MessageStatus {
    SENDING,
    SENT,
    FAILED,
    RECEIVED
}

enum class ShareCodeMode {
    /** Code is verified once per device/browser when first connecting */
    ONCE,
    /** Code must be provided every single time a message or file is shared */
    ALWAYS
}

data class SecuritySettings(
    val appPinEnabled: Boolean = false,
    val appPin: String = "",
    val requireShareCode: Boolean = false,
    val shareCode: String = "4829",
    val shareCodeMode: ShareCodeMode = ShareCodeMode.ONCE
)

data class DeviceProfile(
    val id: String,
    val name: String
)

data class PeerEndpoint(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isOnline: Boolean = true
)

data class AttachmentInfo(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localPath: String,
    val durationMs: Long = 0L
)

data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val chatId: String,
    val senderId: String,
    val senderName: String,
    val type: MessageType,
    val text: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val status: MessageStatus = MessageStatus.RECEIVED,
    val attachment: AttachmentInfo? = null,
    val replyToMessageId: String? = null,
    val replySenderName: String? = null,
    val replyPreviewText: String? = null,
    val reactions: Map<String, List<String>> = emptyMap()
)

data class ChatThread(
    val id: String,
    val title: String,
    val kind: ChatKind,
    val memberIds: List<String>,
    val memberNames: Map<String, String> = emptyMap(),
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val lastMessagePreview: String = "",
    val unreadCount: Int = 0
)

data class PersistedState(
    val profile: DeviceProfile,
    val knownPeers: List<PeerEndpoint> = emptyList(),
    val chats: List<ChatThread> = emptyList(),
    val messagesByChat: Map<String, List<ChatMessage>> = emptyMap(),
    val settings: SecuritySettings = SecuritySettings(),
    val pairedIds: Set<String> = emptySet()
)

sealed interface AppScreen {
    data object Chats : AppScreen
    data object Discover : AppScreen
    data object CreateGroup : AppScreen
    data object Settings : AppScreen
    data class ChatRoom(val chatId: String) : AppScreen
}

data class LocalChatUiState(
    val profile: DeviceProfile = DeviceProfile(id = "", name = "Android Device"),
    val localPort: Int = 0,
    val webPort: Int = 0,
    val localIp: String? = null,
    val isServerRunning: Boolean = false,
    val isDiscovering: Boolean = false,
    val discoveredPeers: List<PeerEndpoint> = emptyList(),
    val knownPeers: List<PeerEndpoint> = emptyList(),
    val chats: List<ChatThread> = emptyList(),
    val messagesByChat: Map<String, List<ChatMessage>> = emptyMap(),
    val typingByChat: Map<String, List<String>> = emptyMap(),
    val settings: SecuritySettings = SecuritySettings(),
    val pairedIds: Set<String> = emptySet(),
    val isAppLocked: Boolean = false,
    val currentScreen: AppScreen = AppScreen.Chats,
    val statusBanner: String? = null
) {
    fun onlinePeerIds(): Set<String> = discoveredPeers.filter { it.isOnline }.map { it.id }.toSet()

    fun peerById(id: String): PeerEndpoint? =
        discoveredPeers.firstOrNull { it.id == id } ?: knownPeers.firstOrNull { it.id == id }

    fun allSelectablePeers(): List<PeerEndpoint> {
        val online = discoveredPeers.associateBy { it.id }
        val known = knownPeers.associateBy { it.id }
        val merged = LinkedHashMap<String, PeerEndpoint>()
        online.forEach { (id, peer) -> merged[id] = peer.copy(isOnline = true) }
        known.forEach { (id, peer) ->
            if (!merged.containsKey(id)) {
                merged[id] = peer.copy(isOnline = false)
            }
        }
        return merged.values.sortedWith(
            compareByDescending<PeerEndpoint> { it.isOnline }.thenBy { it.name.lowercase() }
        )
    }
}

fun directChatIdFor(localId: String, peerId: String): String {
    val pair = listOf(localId, peerId).sorted()
    return "dm:${pair[0]}:${pair[1]}"
}

fun generateRandomPin(digits: Int = 4): String {
    val min = Math.pow(10.0, (digits - 1).toDouble()).toInt()
    val max = Math.pow(10.0, digits.toDouble()).toInt() - 1
    return (min..max).random().toString()
}
