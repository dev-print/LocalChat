package com.the2use.idk.network

import android.content.Context
import android.util.Log
import com.the2use.idk.data.AttachmentInfo
import com.the2use.idk.data.LocalChatStore
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

data class WebActionResult(
    val ok: Boolean,
    val error: String? = null,
    val codeRequired: Boolean = false
)

interface WebBridgeHandler {
    fun getStateJson(clientId: String, clientName: String): String
    fun verifyAndPairWebClient(clientId: String, clientName: String, code: String): Boolean
    fun isWebClientAuthorizedForSend(clientId: String, providedCode: String): WebActionResult
    fun updateWebClientName(clientId: String, newName: String)
    fun openDirectChat(clientId: String, clientName: String, peerId: String): String
    fun createGroupChat(clientId: String, clientName: String, groupName: String, memberIds: List<String>): String
    fun updateGroupChat(chatId: String, newTitle: String, memberIds: List<String>, actorName: String): Boolean
    fun clearChatHistory(chatId: String): Boolean
    fun deleteChatThread(chatId: String): Boolean
    fun sendTextFromWeb(
        chatId: String,
        clientId: String,
        clientName: String,
        text: String,
        replyToMessageId: String?
    ): WebActionResult
    fun sendFileFromWeb(
        chatId: String,
        clientId: String,
        clientName: String,
        messageId: String,
        attachment: AttachmentInfo,
        isAudio: Boolean,
        replyToMessageId: String?
    ): WebActionResult
    fun toggleReactionFromWeb(chatId: String, messageId: String, clientId: String, emoji: String): Boolean
    fun deleteMessageFromWeb(chatId: String, messageId: String): Boolean
    fun setTypingFromWeb(chatId: String, clientId: String, clientName: String, isTyping: Boolean)
    fun findAttachmentByMessageId(messageId: String): AttachmentInfo?
}

class LanWebServer(
    context: Context,
    private val store: LocalChatStore,
    private val handler: WebBridgeHandler,
    private val onServerStarted: (port: Int) -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()
    private val sseClients = CopyOnWriteArrayList<SseClient>()

    private class SseClient(val socket: Socket, val out: OutputStream)

    var boundPort: Int = 0
        private set

    fun start() {
        if (running.getAndSet(true)) return
        executor.execute {
            val socket = runCatching { ServerSocket(DEFAULT_PORT) }.getOrElse {
                runCatching { ServerSocket(0) }.getOrNull()
            }
            if (socket == null) {
                running.set(false)
                return@execute
            }
            serverSocket = socket
            boundPort = socket.localPort
            onServerStarted(boundPort)
            Log.d(TAG, "LocalChat web server listening on port $boundPort")

            while (running.get()) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                executor.execute { handleClient(client) }
            }
        }
    }

    fun stop() {
        running.set(false)
        sseClients.forEach { runCatching { it.socket.close() } }
        sseClients.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
    }

    fun broadcastUpdate(eventName: String = "update") {
        if (sseClients.isEmpty()) return
        val payload = "event: $eventName\ndata: ${System.currentTimeMillis()}\n\n"
            .toByteArray(Charsets.UTF_8)
        executor.execute {
            val dead = mutableListOf<SseClient>()
            sseClients.forEach { client ->
                runCatching {
                    synchronized(client.out) {
                        client.out.write(payload)
                        client.out.flush()
                    }
                }.onFailure {
                    dead.add(client)
                }
            }
            dead.forEach {
                sseClients.remove(it)
                runCatching { it.socket.close() }
            }
        }
    }

    private fun handleClient(socket: Socket) {
        var keepOpenForSse = false
        try {
            socket.soTimeout = 30_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawTarget = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] =
                        line.substring(idx + 1).trim()
                }
            }

            val path = rawTarget.substringBefore('?')
            val query = parseQuery(rawTarget.substringAfter('?', ""))
            val contentLength = headers["content-length"]?.toLongOrNull() ?: 0L

            when {
                method == "OPTIONS" -> sendResponse(output, "204 No Content", "text/plain", ByteArray(0))

                method == "GET" && (path == "/" || path == "/index.html") -> {
                    val bytes = loadAsset("web/index.html")
                    sendResponse(output, "200 OK", "text/html; charset=utf-8", bytes)
                }

                method == "GET" && path == "/manifest.json" -> {
                    val manifest = JSONObject()
                        .put("name", "LocalChat")
                        .put("short_name", "LocalChat")
                        .put("start_url", "/")
                        .put("display", "standalone")
                        .put("background_color", "#4F46E5")
                        .put("theme_color", "#4F46E5")
                        .put(
                            "icons",
                            org.json.JSONArray().put(
                                JSONObject()
                                    .put("src", "/icon.svg")
                                    .put("sizes", "any")
                                    .put("type", "image/svg+xml")
                            )
                        )
                    sendResponse(output, "200 OK", "application/manifest+json; charset=utf-8", manifest.toString().toByteArray(Charsets.UTF_8))
                }

                method == "GET" && path == "/icon.svg" -> {
                    val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">
                        <defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
                        <stop offset="0%" stop-color="#4F46E5"/><stop offset="100%" stop-color="#7C3AED"/>
                        </linearGradient></defs>
                        <rect width="108" height="108" rx="24" fill="url(#g)"/>
                        <path fill="#fff" d="M30 31h48c5.52 0 10 4.48 10 10v24c0 5.52-4.48 10-10 10H46l-13 11c-1.2 1-3 .15-3-1.4V75c-5.52 0-10-4.48-10-10V41c0-5.52 4.48-10 10-10z"/>
                        <circle cx="54" cy="63" r="3" fill="#4F46E5"/>
                        <path d="M45.5 56.5c4.7-4.2 12.3-4.2 17 0" fill="none" stroke="#4F46E5" stroke-width="3.6" stroke-linecap="round"/>
                        <path d="M39 49.5c8.3-7.6 21.7-7.6 30 0" fill="none" stroke="#7C3AED" stroke-width="3.6" stroke-linecap="round"/>
                    </svg>""".trimIndent()
                    sendResponse(output, "200 OK", "image/svg+xml", svg.toByteArray(Charsets.UTF_8))
                }

                method == "GET" && path == "/api/events" -> {
                    keepOpenForSse = true
                    socket.soTimeout = 0
                    val header = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/event-stream; charset=utf-8\r\n" +
                        "Cache-Control: no-cache\r\n" +
                        "Connection: keep-alive\r\n" +
                        "X-Accel-Buffering: no\r\n\r\n" +
                        ": connected\n\n"
                    output.write(header.toByteArray(Charsets.UTF_8))
                    output.flush()
                    val sse = SseClient(socket, output)
                    sseClients.add(sse)
                    // Keep thread blocking mildly with heartbeat pings so closed sockets clean up
                    while (running.get() && !socket.isClosed) {
                        Thread.sleep(15_000)
                        val ok = runCatching {
                            synchronized(output) {
                                output.write(": ping\n\n".toByteArray(Charsets.UTF_8))
                                output.flush()
                            }
                        }.isSuccess
                        if (!ok) break
                    }
                    sseClients.remove(sse)
                    runCatching { socket.close() }
                }

                method == "GET" && path == "/api/state" -> {
                    val clientId = query["clientId"].orEmpty()
                    val name = query["name"].orEmpty().ifBlank { "Browser Device" }
                    val json = handler.getStateJson(clientId, name)
                    sendResponse(output, "200 OK", "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }

                method == "POST" && path == "/api/pair" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val ok = handler.verifyAndPairWebClient(
                        clientId = body.optString("clientId"),
                        clientName = body.optString("clientName", "Browser Device"),
                        code = body.optString("code")
                    )
                    sendJson(output, JSONObject().put("ok", ok), if (ok) "200 OK" else "403 Forbidden")
                }

                method == "POST" && path == "/api/profile" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    handler.updateWebClientName(
                        clientId = body.optString("clientId"),
                        newName = body.optString("name")
                    )
                    sendJson(output, JSONObject().put("ok", true))
                }

                method == "POST" && path == "/api/chat/direct" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val chatId = handler.openDirectChat(
                        clientId = body.optString("clientId"),
                        clientName = body.optString("clientName", "Browser Device"),
                        peerId = body.optString("peerId")
                    )
                    sendJson(output, JSONObject().put("chatId", chatId))
                }

                method == "POST" && path == "/api/group" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val arr = body.optJSONArray("memberIds")
                    val memberIds = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val id = arr.optString(i)
                                if (id.isNotBlank()) add(id)
                            }
                        }
                    }
                    val chatId = handler.createGroupChat(
                        clientId = body.optString("clientId"),
                        clientName = body.optString("clientName", "Browser Device"),
                        groupName = body.optString("groupName"),
                        memberIds = memberIds
                    )
                    sendJson(output, JSONObject().put("chatId", chatId))
                }

                method == "POST" && path == "/api/group/update" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val arr = body.optJSONArray("memberIds")
                    val memberIds = buildList {
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val id = arr.optString(i)
                                if (id.isNotBlank()) add(id)
                            }
                        }
                    }
                    val ok = handler.updateGroupChat(
                        chatId = body.optString("chatId"),
                        newTitle = body.optString("title"),
                        memberIds = memberIds,
                        actorName = body.optString("clientName", "Browser")
                    )
                    sendJson(output, JSONObject().put("ok", ok))
                }

                method == "POST" && path == "/api/message" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val clientId = body.optString("clientId")
                    val providedCode = body.optString("shareCode")
                    val auth = handler.isWebClientAuthorizedForSend(clientId, providedCode)
                    if (!auth.ok) {
                        sendJson(
                            output,
                            JSONObject()
                                .put("ok", false)
                                .put("codeRequired", auth.codeRequired)
                                .put("error", auth.error ?: "Invalid code"),
                            "403 Forbidden"
                        )
                    } else {
                        val res = handler.sendTextFromWeb(
                            chatId = body.optString("chatId"),
                            clientId = clientId,
                            clientName = body.optString("clientName", "Browser Device"),
                            text = body.optString("text"),
                            replyToMessageId = body.optString("replyToMessageId").takeIf { it.isNotBlank() }
                        )
                        sendJson(output, JSONObject().put("ok", res.ok).put("error", res.error ?: ""))
                    }
                }

                method == "POST" && path == "/api/upload" -> {
                    val chatId = query["chatId"].orEmpty()
                    val clientId = query["clientId"].orEmpty()
                    val clientName = query["name"].orEmpty().ifBlank { "Browser Device" }
                    val fileName = query["fileName"].orEmpty().ifBlank { "upload_file" }
                    val mimeType = query["mimeType"].orEmpty().ifBlank { "application/octet-stream" }
                    val durationMs = query["durationMs"]?.toLongOrNull() ?: 0L
                    val isAudio = query["isAudio"] == "1" || mimeType.startsWith("audio/")
                    val replyToId = query["replyToMessageId"]?.takeIf { it.isNotBlank() }
                    val providedCode = query["shareCode"].orEmpty()

                    val auth = handler.isWebClientAuthorizedForSend(clientId, providedCode)
                    if (!auth.ok) {
                        // Drain request body briefly so browser reads JSON cleanly
                        drainBytes(input, minOf(contentLength, 256 * 1024L))
                        sendJson(
                            output,
                            JSONObject()
                                .put("ok", false)
                                .put("codeRequired", auth.codeRequired)
                                .put("error", auth.error ?: "Invalid code"),
                            "403 Forbidden"
                        )
                    } else {
                        val messageId = UUID.randomUUID().toString()
                        val attachment = store.saveIncomingAttachment(
                            input = input,
                            expectedSize = contentLength,
                            messageId = messageId,
                            rawFileName = fileName,
                            mimeType = mimeType,
                            durationMs = durationMs
                        )
                        val res = handler.sendFileFromWeb(
                            chatId = chatId,
                            clientId = clientId,
                            clientName = clientName,
                            messageId = messageId,
                            attachment = attachment,
                            isAudio = isAudio,
                            replyToMessageId = replyToId
                        )
                        sendJson(output, JSONObject().put("ok", res.ok).put("messageId", messageId))
                    }
                }

                method == "POST" && path == "/api/react" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val ok = handler.toggleReactionFromWeb(
                        chatId = body.optString("chatId"),
                        messageId = body.optString("messageId"),
                        clientId = body.optString("clientId"),
                        emoji = body.optString("emoji")
                    )
                    sendJson(output, JSONObject().put("ok", ok))
                }

                method == "POST" && path == "/api/delete_message" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val ok = handler.deleteMessageFromWeb(
                        chatId = body.optString("chatId"),
                        messageId = body.optString("messageId")
                    )
                    sendJson(output, JSONObject().put("ok", ok))
                }

                method == "POST" && path == "/api/clear_chat" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val ok = handler.clearChatHistory(body.optString("chatId"))
                    sendJson(output, JSONObject().put("ok", ok))
                }

                method == "POST" && path == "/api/delete_chat" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    val ok = handler.deleteChatThread(body.optString("chatId"))
                    sendJson(output, JSONObject().put("ok", ok))
                }

                method == "POST" && path == "/api/typing" -> {
                    val body = JSONObject(readBodyText(input, contentLength))
                    handler.setTypingFromWeb(
                        chatId = body.optString("chatId"),
                        clientId = body.optString("clientId"),
                        clientName = body.optString("clientName", "Browser"),
                        isTyping = body.optBoolean("isTyping", true)
                    )
                    sendJson(output, JSONObject().put("ok", true))
                }

                method == "GET" && path.startsWith("/api/file/") -> {
                    val messageId = URLDecoder.decode(path.removePrefix("/api/file/"), "UTF-8")
                    val att = handler.findAttachmentByMessageId(messageId)
                    val file = att?.let { File(it.localPath) }
                    if (att == null || file == null || !file.exists()) {
                        sendResponse(output, "404 Not Found", "text/plain", "Not found".toByteArray())
                    } else {
                        sendFileResponse(output, file, att.mimeType, att.fileName)
                    }
                }

                else -> sendResponse(output, "404 Not Found", "text/plain", "Not found".toByteArray())
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Web request failed", t)
        } finally {
            if (!keepOpenForSse) {
                runCatching { socket.close() }
            }
        }
    }

    private fun drainBytes(input: BufferedInputStream, count: Long) {
        var remaining = count
        val buf = ByteArray(8 * 1024)
        while (remaining > 0) {
            val read = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (read <= 0) break
            remaining -= read
        }
    }

    private fun loadAsset(path: String): ByteArray = appContext.assets.open(path).use { it.readBytes() }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) return if (out.size() == 0) null else out.toString(Charsets.UTF_8.name())
            if (b == '\n'.code) {
                val str = out.toString(Charsets.UTF_8.name())
                return if (str.endsWith("\r")) str.dropLast(1) else str
            }
            out.write(b)
            if (out.size() > 16 * 1024) throw IllegalStateException("HTTP line too long")
        }
    }

    private fun readBodyText(input: BufferedInputStream, length: Long): String {
        if (length <= 0L) return "{}"
        val capped = minOf(length, 2L * 1024L * 1024L).toInt()
        val buffer = ByteArray(capped)
        var offset = 0
        while (offset < capped) {
            val read = input.read(buffer, offset, capped - offset)
            if (read == -1) break
            offset += read
        }
        return String(buffer, 0, offset, Charsets.UTF_8)
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return buildMap {
            query.split('&').forEach { pair ->
                val idx = pair.indexOf('=')
                if (idx > 0) {
                    val key = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                    val value = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    put(key, value)
                }
            }
        }
    }

    private fun sendJson(output: BufferedOutputStream, obj: JSONObject, status: String = "200 OK") {
        sendResponse(output, status, "application/json; charset=utf-8", obj.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendResponse(output: BufferedOutputStream, status: String, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun sendFileResponse(output: BufferedOutputStream, file: File, mimeType: String, fileName: String) {
        val safeName = fileName.replace("\"", "_")
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: ${mimeType.ifBlank { "application/octet-stream" }}\r\n")
            append("Content-Length: ${file.length()}\r\n")
            append("Content-Disposition: inline; filename=\"$safeName\"\r\n")
            append("Accept-Ranges: bytes\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
            }
        }
        output.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8080
        private const val TAG = "LanWebServer"
    }
}
