package com.the2use.idk.network

import android.util.Log
import com.the2use.idk.data.AttachmentInfo
import com.the2use.idk.data.ChatKind
import com.the2use.idk.data.DeviceProfile
import com.the2use.idk.data.LocalChatStore
import com.the2use.idk.data.PeerEndpoint
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class WireEnvelope(
    val packetType: String, // HELLO, TEXT, FILE, AUDIO, GROUP_INVITE, GROUP_UPDATE, REACT, DELETE_MSG, TYPING
    val messageId: String,
    val chatId: String,
    val chatKind: ChatKind,
    val chatTitle: String,
    val senderId: String,
    val senderName: String,
    val senderPort: Int,
    val memberIds: List<String>,
    val memberNames: Map<String, String>,
    val text: String,
    val timestampMs: Long,
    val fileName: String = "",
    val mimeType: String = "application/octet-stream",
    val payloadSize: Long = 0L,
    val durationMs: Long = 0L,
    val replyToMessageId: String? = null,
    val replySenderName: String? = null,
    val replyPreviewText: String? = null,
    val emoji: String = "",
    val shareCode: String = ""
)

data class IncomingPacket(
    val envelope: WireEnvelope,
    val remoteHost: String,
    val attachment: AttachmentInfo?
)

class LanTransport(
    private val store: LocalChatStore,
    private val onServerStarted: (port: Int, ip: String?) -> Unit,
    private val onPacketReceived: (IncomingPacket) -> String // returns "OK" or "ERR_CODE"
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val ioExecutor = Executors.newCachedThreadPool()

    var boundPort: Int = 0
        private set

    fun start() {
        if (running.getAndSet(true)) return
        ioExecutor.execute {
            val socket = bindServerSocket()
            if (socket == null) {
                running.set(false)
                return@execute
            }
            serverSocket = socket
            boundPort = socket.localPort
            onServerStarted(boundPort, findLocalIpv4Address())

            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                ioExecutor.execute { handleClient(client) }
            }
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
    }

    private fun bindServerSocket(): ServerSocket? {
        return runCatching { ServerSocket(DEFAULT_PORT) }.getOrElse {
            runCatching { ServerSocket(0) }.getOrNull()
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            runCatching {
                client.soTimeout = SOCKET_TIMEOUT_MS
                val remoteHost = client.inetAddress?.hostAddress.orEmpty()
                val input = BufferedInputStream(client.getInputStream())
                val output = BufferedOutputStream(client.getOutputStream())

                val headerLine = readUtf8Line(input) ?: return
                val envelope = parseEnvelope(JSONObject(headerLine))

                val isBinary = (envelope.packetType == PACKET_FILE || envelope.packetType == PACKET_AUDIO) &&
                    envelope.payloadSize > 0L

                val attachment = if (isBinary) {
                    store.saveIncomingAttachment(
                        input = input,
                        expectedSize = envelope.payloadSize,
                        messageId = envelope.messageId,
                        rawFileName = envelope.fileName,
                        mimeType = envelope.mimeType,
                        durationMs = envelope.durationMs
                    )
                } else {
                    null
                }

                val response = onPacketReceived(
                    IncomingPacket(
                        envelope = envelope,
                        remoteHost = remoteHost,
                        attachment = attachment
                    )
                )

                if (response != "OK" && attachment != null) {
                    store.deleteAttachmentFile(attachment.localPath)
                }

                output.write("$response\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }.onFailure {
                Log.w(TAG, "Error handling incoming socket", it)
            }
        }
    }

    fun sendHello(host: String, port: Int, profile: DeviceProfile, shareCode: String = ""): PeerEndpoint? {
        val envelope = WireEnvelope(
            packetType = PACKET_HELLO,
            messageId = "hello-${System.currentTimeMillis()}",
            chatId = "",
            chatKind = ChatKind.DIRECT,
            chatTitle = profile.name,
            senderId = profile.id,
            senderName = profile.name,
            senderPort = boundPort,
            memberIds = listOf(profile.id),
            memberNames = mapOf(profile.id to profile.name),
            text = "",
            timestampMs = System.currentTimeMillis(),
            shareCode = shareCode
        )
        return sendEnvelopeAndParseAck(host, port, envelope, null)
    }

    fun sendPacket(
        host: String,
        port: Int,
        envelope: WireEnvelope,
        attachmentFile: File? = null
    ): Boolean {
        return sendEnvelopeAndParseAck(host, port, envelope, attachmentFile) != null
    }

    private fun sendEnvelopeAndParseAck(
        host: String,
        port: Int,
        envelope: WireEnvelope,
        attachmentFile: File?
    ): PeerEndpoint? {
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                socket.soTimeout = SOCKET_TIMEOUT_MS
                val output = BufferedOutputStream(socket.getOutputStream())
                val input = BufferedInputStream(socket.getInputStream())

                val jsonLine = encodeEnvelope(envelope).toString() + "\n"
                output.write(jsonLine.toByteArray(Charsets.UTF_8))
                if (attachmentFile != null && attachmentFile.exists()) {
                    FileInputStream(attachmentFile).use { fileIn ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = fileIn.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
                output.flush()

                val ack = readUtf8Line(input)?.trim()
                if (ack == "OK") {
                    PeerEndpoint(
                        id = "",
                        name = "",
                        host = host,
                        port = port,
                        isOnline = true
                    )
                } else {
                    null
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed sending packet to $host:$port", it)
        }.getOrNull()
    }

    private fun readUtf8Line(input: BufferedInputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (bytes.size() == 0) null else bytes.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                return bytes.toString(Charsets.UTF_8.name())
            }
            bytes.write(b)
            if (bytes.size() > MAX_HEADER_BYTES) {
                throw IllegalStateException("Header exceeds max allowed bytes")
            }
        }
    }

    private fun encodeEnvelope(e: WireEnvelope): JSONObject = JSONObject().apply {
        put("packetType", e.packetType)
        put("messageId", e.messageId)
        put("chatId", e.chatId)
        put("chatKind", e.chatKind.name)
        put("chatTitle", e.chatTitle)
        put("senderId", e.senderId)
        put("senderName", e.senderName)
        put("senderPort", e.senderPort)
        put("memberIds", JSONArray(e.memberIds))
        put("memberNames", JSONObject(e.memberNames))
        put("text", e.text)
        put("timestampMs", e.timestampMs)
        put("fileName", e.fileName)
        put("mimeType", e.mimeType)
        put("payloadSize", e.payloadSize)
        put("durationMs", e.durationMs)
        e.replyToMessageId?.let { put("replyToMessageId", it) }
        e.replySenderName?.let { put("replySenderName", it) }
        e.replyPreviewText?.let { put("replyPreviewText", it) }
        if (e.emoji.isNotEmpty()) put("emoji", e.emoji)
        if (e.shareCode.isNotEmpty()) put("shareCode", e.shareCode)
    }

    private fun parseEnvelope(obj: JSONObject): WireEnvelope {
        val idsArr = obj.optJSONArray("memberIds") ?: JSONArray()
        val memberIds = buildList {
            for (i in 0 until idsArr.length()) {
                val id = idsArr.optString(i)
                if (id.isNotBlank()) add(id)
            }
        }
        val namesObj = obj.optJSONObject("memberNames") ?: JSONObject()
        val memberNames = buildMap {
            val keys = namesObj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                put(key, namesObj.optString(key))
            }
        }
        return WireEnvelope(
            packetType = obj.optString("packetType", PACKET_TEXT),
            messageId = obj.optString("messageId"),
            chatId = obj.optString("chatId"),
            chatKind = runCatching { ChatKind.valueOf(obj.optString("chatKind")) }
                .getOrDefault(ChatKind.DIRECT),
            chatTitle = obj.optString("chatTitle"),
            senderId = obj.optString("senderId"),
            senderName = obj.optString("senderName", "Peer"),
            senderPort = obj.optInt("senderPort", DEFAULT_PORT),
            memberIds = memberIds,
            memberNames = memberNames,
            text = obj.optString("text"),
            timestampMs = obj.optLong("timestampMs", System.currentTimeMillis()),
            fileName = obj.optString("fileName"),
            mimeType = obj.optString("mimeType", "application/octet-stream"),
            payloadSize = obj.optLong("payloadSize", 0L),
            durationMs = obj.optLong("durationMs", 0L),
            replyToMessageId = obj.optString("replyToMessageId").takeIf { it.isNotBlank() },
            replySenderName = obj.optString("replySenderName").takeIf { it.isNotBlank() },
            replyPreviewText = obj.optString("replyPreviewText").takeIf { it.isNotBlank() },
            emoji = obj.optString("emoji"),
            shareCode = obj.optString("shareCode")
        )
    }

    private fun findLocalIpv4Address(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addresses = iface.inetAddresses
                while (addresses.hasMoreElements()) {
                    val addr = addresses.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress
                    }
                }
            }
            null
        }.getOrNull()
    }

    companion object {
        const val DEFAULT_PORT = 45455
        const val PACKET_HELLO = "HELLO"
        const val PACKET_TEXT = "TEXT"
        const val PACKET_FILE = "FILE"
        const val PACKET_AUDIO = "AUDIO"
        const val PACKET_GROUP_INVITE = "GROUP_INVITE"
        const val PACKET_GROUP_UPDATE = "GROUP_UPDATE"
        const val PACKET_REACT = "REACT"
        const val PACKET_DELETE_MSG = "DELETE_MSG"
        const val PACKET_TYPING = "TYPING"

        private const val CONNECT_TIMEOUT_MS = 4_000
        private const val SOCKET_TIMEOUT_MS = 20_000
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val TAG = "LanTransport"
    }
}
