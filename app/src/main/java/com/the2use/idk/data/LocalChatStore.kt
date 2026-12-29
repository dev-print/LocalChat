package com.the2use.idk.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

class LocalChatStore(private val context: Context) {

    private val stateFile = File(context.filesDir, "localchat_state.json")
    private val tempStateFile = File(context.filesDir, "localchat_state.json.tmp")
    val attachmentsDir = File(context.filesDir, "attachments").apply { mkdirs() }

    @Synchronized
    fun load(): PersistedState {
        if (!stateFile.exists()) {
            val initial = PersistedState(
                profile = DeviceProfile(
                    id = UUID.randomUUID().toString(),
                    name = defaultDeviceName()
                ),
                settings = SecuritySettings(shareCode = generateRandomPin(4))
            )
            save(initial)
            return initial
        }

        return runCatching {
            val root = JSONObject(stateFile.readText(Charsets.UTF_8))
            val profileObj = root.optJSONObject("profile")
            val profile = DeviceProfile(
                id = profileObj?.optString("id").takeUnless { it.isNullOrBlank() }
                    ?: UUID.randomUUID().toString(),
                name = profileObj?.optString("name").takeUnless { it.isNullOrBlank() }
                    ?: defaultDeviceName()
            )

            val settingsObj = root.optJSONObject("settings")
            val settings = if (settingsObj != null) {
                SecuritySettings(
                    appPinEnabled = settingsObj.optBoolean("appPinEnabled", false),
                    appPin = settingsObj.optString("appPin", ""),
                    requireShareCode = settingsObj.optBoolean("requireShareCode", false),
                    shareCode = settingsObj.optString("shareCode").takeUnless { it.isNullOrBlank() }
                        ?: generateRandomPin(4),
                    shareCodeMode = runCatching {
                        ShareCodeMode.valueOf(settingsObj.optString("shareCodeMode", ShareCodeMode.ONCE.name))
                    }.getOrDefault(ShareCodeMode.ONCE)
                )
            } else {
                SecuritySettings(shareCode = generateRandomPin(4))
            }

            val pairedIds = root.optJSONArray("pairedIds")?.toStringList()?.toSet().orEmpty()

            val peersArray = root.optJSONArray("knownPeers") ?: JSONArray()
            val peers = buildList {
                for (i in 0 until peersArray.length()) {
                    val obj = peersArray.optJSONObject(i) ?: continue
                    add(
                        PeerEndpoint(
                            id = obj.optString("id"),
                            name = obj.optString("name"),
                            host = obj.optString("host"),
                            port = obj.optInt("port"),
                            lastSeenMs = obj.optLong("lastSeenMs", 0L),
                            isOnline = false
                        )
                    )
                }
            }.filter { it.id.isNotBlank() && it.host.isNotBlank() && it.port > 0 }

            val chatsArray = root.optJSONArray("chats") ?: JSONArray()
            val chats = buildList {
                for (i in 0 until chatsArray.length()) {
                    val obj = chatsArray.optJSONObject(i) ?: continue
                    val memberIds = obj.optJSONArray("memberIds")?.toStringList().orEmpty()
                    val memberNames = obj.optJSONObject("memberNames")?.toStringMap().orEmpty()
                    add(
                        ChatThread(
                            id = obj.optString("id"),
                            title = obj.optString("title"),
                            kind = runCatching { ChatKind.valueOf(obj.optString("kind")) }
                                .getOrDefault(ChatKind.DIRECT),
                            memberIds = memberIds,
                            memberNames = memberNames,
                            createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                            updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis()),
                            lastMessagePreview = obj.optString("lastMessagePreview", ""),
                            unreadCount = obj.optInt("unreadCount", 0)
                        )
                    )
                }
            }.filter { it.id.isNotBlank() }

            val messagesObj = root.optJSONObject("messagesByChat") ?: JSONObject()
            val messagesByChat = buildMap {
                val keys = messagesObj.keys()
                while (keys.hasNext()) {
                    val chatId = keys.next()
                    val arr = messagesObj.optJSONArray(chatId) ?: continue
                    val list = buildList {
                        for (i in 0 until arr.length()) {
                            val m = arr.optJSONObject(i) ?: continue
                            val attObj = m.optJSONObject("attachment")
                            val attachment = attObj?.let {
                                AttachmentInfo(
                                    fileName = it.optString("fileName"),
                                    mimeType = it.optString("mimeType", "application/octet-stream"),
                                    sizeBytes = it.optLong("sizeBytes", 0L),
                                    localPath = it.optString("localPath"),
                                    durationMs = it.optLong("durationMs", 0L)
                                )
                            }
                            val reactionsObj = m.optJSONObject("reactions")
                            val reactions = buildMap<String, List<String>> {
                                if (reactionsObj != null) {
                                    val rk = reactionsObj.keys()
                                    while (rk.hasNext()) {
                                        val emoji = rk.next()
                                        val users = reactionsObj.optJSONArray(emoji)?.toStringList().orEmpty()
                                        if (users.isNotEmpty()) put(emoji, users)
                                    }
                                }
                            }
                            add(
                                ChatMessage(
                                    id = m.optString("id", UUID.randomUUID().toString()),
                                    chatId = m.optString("chatId", chatId),
                                    senderId = m.optString("senderId"),
                                    senderName = m.optString("senderName"),
                                    type = runCatching { MessageType.valueOf(m.optString("type")) }
                                        .getOrDefault(MessageType.TEXT),
                                    text = m.optString("text", ""),
                                    timestampMs = m.optLong("timestampMs", 0L),
                                    status = runCatching { MessageStatus.valueOf(m.optString("status")) }
                                        .getOrDefault(MessageStatus.RECEIVED),
                                    attachment = attachment,
                                    replyToMessageId = m.optString("replyToMessageId").takeIf { it.isNotBlank() },
                                    replySenderName = m.optString("replySenderName").takeIf { it.isNotBlank() },
                                    replyPreviewText = m.optString("replyPreviewText").takeIf { it.isNotBlank() },
                                    reactions = reactions
                                )
                            )
                        }
                    }
                    put(chatId, list)
                }
            }

            PersistedState(
                profile = profile,
                knownPeers = peers,
                chats = chats,
                messagesByChat = messagesByChat,
                settings = settings,
                pairedIds = pairedIds
            )
        }.getOrElse {
            val fallback = PersistedState(
                profile = DeviceProfile(
                    id = UUID.randomUUID().toString(),
                    name = defaultDeviceName()
                ),
                settings = SecuritySettings(shareCode = generateRandomPin(4))
            )
            save(fallback)
            fallback
        }
    }

    @Synchronized
    fun save(state: PersistedState) {
        val root = JSONObject().apply {
            put(
                "profile",
                JSONObject()
                    .put("id", state.profile.id)
                    .put("name", state.profile.name)
            )
            put(
                "settings",
                JSONObject()
                    .put("appPinEnabled", state.settings.appPinEnabled)
                    .put("appPin", state.settings.appPin)
                    .put("requireShareCode", state.settings.requireShareCode)
                    .put("shareCode", state.settings.shareCode)
                    .put("shareCodeMode", state.settings.shareCodeMode.name)
            )
            put("pairedIds", JSONArray(state.pairedIds.toList()))
            put(
                "knownPeers",
                JSONArray().apply {
                    state.knownPeers.forEach { peer ->
                        put(
                            JSONObject()
                                .put("id", peer.id)
                                .put("name", peer.name)
                                .put("host", peer.host)
                                .put("port", peer.port)
                                .put("lastSeenMs", peer.lastSeenMs)
                        )
                    }
                }
            )
            put(
                "chats",
                JSONArray().apply {
                    state.chats.forEach { chat ->
                        put(
                            JSONObject()
                                .put("id", chat.id)
                                .put("title", chat.title)
                                .put("kind", chat.kind.name)
                                .put("memberIds", JSONArray(chat.memberIds))
                                .put("memberNames", JSONObject(chat.memberNames))
                                .put("createdAtMs", chat.createdAtMs)
                                .put("updatedAtMs", chat.updatedAtMs)
                                .put("lastMessagePreview", chat.lastMessagePreview)
                                .put("unreadCount", chat.unreadCount)
                        )
                    }
                }
            )
            put(
                "messagesByChat",
                JSONObject().apply {
                    state.messagesByChat.forEach { (chatId, list) ->
                        put(
                            chatId,
                            JSONArray().apply {
                                list.forEach { msg ->
                                    val obj = JSONObject()
                                        .put("id", msg.id)
                                        .put("chatId", msg.chatId)
                                        .put("senderId", msg.senderId)
                                        .put("senderName", msg.senderName)
                                        .put("type", msg.type.name)
                                        .put("text", msg.text)
                                        .put("timestampMs", msg.timestampMs)
                                        .put("status", msg.status.name)
                                    msg.replyToMessageId?.let { obj.put("replyToMessageId", it) }
                                    msg.replySenderName?.let { obj.put("replySenderName", it) }
                                    msg.replyPreviewText?.let { obj.put("replyPreviewText", it) }
                                    if (msg.reactions.isNotEmpty()) {
                                        val rObj = JSONObject()
                                        msg.reactions.forEach { (emoji, users) ->
                                            rObj.put(emoji, JSONArray(users))
                                        }
                                        obj.put("reactions", rObj)
                                    }
                                    msg.attachment?.let { att ->
                                        obj.put(
                                            "attachment",
                                            JSONObject()
                                                .put("fileName", att.fileName)
                                                .put("mimeType", att.mimeType)
                                                .put("sizeBytes", att.sizeBytes)
                                                .put("localPath", att.localPath)
                                                .put("durationMs", att.durationMs)
                                        )
                                    }
                                    put(obj)
                                }
                            }
                        )
                    }
                }
            )
        }

        tempStateFile.writeText(root.toString(), Charsets.UTF_8)
        if (!tempStateFile.renameTo(stateFile)) {
            stateFile.writeText(root.toString(), Charsets.UTF_8)
            tempStateFile.delete()
        }
    }

    fun copyUriToAttachments(uri: Uri, messageId: String): AttachmentInfo? {
        val resolver = context.contentResolver
        val (displayName, reportedSize) = queryFileMeta(uri)
        val safeName = sanitizeFileName(displayName ?: "file_${System.currentTimeMillis()}")
        val mimeType = resolver.getType(uri) ?: "application/octet-stream"
        val destFile = File(attachmentsDir, "${messageId}_$safeName")

        return runCatching {
            var totalBytes = 0L
            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        totalBytes += read
                    }
                }
            } ?: return null

            AttachmentInfo(
                fileName = safeName,
                mimeType = mimeType,
                sizeBytes = if (totalBytes > 0) totalBytes else reportedSize,
                localPath = destFile.absolutePath
            )
        }.getOrNull()
    }

    fun saveIncomingAttachment(
        input: InputStream,
        expectedSize: Long,
        messageId: String,
        rawFileName: String,
        mimeType: String,
        durationMs: Long = 0L
    ): AttachmentInfo {
        val safeName = sanitizeFileName(rawFileName.ifBlank { "received_file" })
        val destFile = File(attachmentsDir, "${messageId}_$safeName")
        var remaining = expectedSize
        var received = 0L
        FileOutputStream(destFile).use { output ->
            val buffer = ByteArray(16 * 1024)
            while (remaining > 0) {
                val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                val read = input.read(buffer, 0, toRead)
                if (read == -1) break
                output.write(buffer, 0, read)
                remaining -= read
                received += read
            }
        }
        return AttachmentInfo(
            fileName = safeName,
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            sizeBytes = received,
            localPath = destFile.absolutePath,
            durationMs = durationMs
        )
    }

    fun createVoiceOutputFile(messageId: String): File {
        return File(attachmentsDir, "${messageId}_voice.m4a")
    }

    fun deleteAttachmentFile(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
    }

    private fun queryFileMeta(uri: Uri): Pair<String?, Long> {
        var name: String? = null
        var size = 0L
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIndex >= 0) name = cursor.getString(nameIndex)
                if (sizeIndex >= 0) size = cursor.getLong(sizeIndex)
            }
        }
        return name to size
    }

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim()
        return cleaned.ifBlank { "file" }.take(80)
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotBlank()) model else "Android Device"
    }

    private fun JSONArray.toStringList(): List<String> = buildList {
        for (i in 0 until length()) {
            val v = optString(i)
            if (v.isNotBlank()) add(v)
        }
    }

    private fun JSONObject.toStringMap(): Map<String, String> = buildMap {
        val keys = keys()
        while (keys.hasNext()) {
            val k = keys.next()
            put(k, optString(k))
        }
    }
}
