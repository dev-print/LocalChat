package com.the2use.idk.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import com.the2use.idk.data.AppScreen
import com.the2use.idk.data.ChatMessage
import com.the2use.idk.data.LocalChatUiState
import com.the2use.idk.data.PeerEndpoint
import com.the2use.idk.data.SecuritySettings
import com.the2use.idk.service.LocalChatRuntime
import kotlinx.coroutines.flow.StateFlow
import java.io.File

class LocalChatViewModel(application: Application) : AndroidViewModel(application) {

    private val runtime = LocalChatRuntime.get(application.applicationContext)
    val uiState: StateFlow<LocalChatUiState> = runtime.uiState

    fun createVoiceOutputFile(messageId: String): File = runtime.store.createVoiceOutputFile(messageId)

    fun navigateTo(screen: AppScreen) = runtime.navigateTo(screen)
    fun navigateBack() = runtime.navigateBack()
    fun clearBanner() = runtime.clearBanner()
    fun refreshDiscovery() = runtime.refreshDiscovery()
    fun updateDeviceName(newName: String) = runtime.updateDeviceName(newName)
    fun updateSecuritySettings(transform: (SecuritySettings) -> SecuritySettings) =
        runtime.updateSecuritySettings(transform)
    fun regenerateShareCode() = runtime.regenerateShareCode()
    fun resetPairedDevices() = runtime.resetPairedDevices()
    fun unlockApp(pin: String): Boolean = runtime.unlockApp(pin)
    fun connectByManualAddress(rawHost: String, rawPort: String) =
        runtime.connectByManualAddress(rawHost, rawPort)
    fun openOrCreateDirectChat(peer: PeerEndpoint) = runtime.openOrCreateDirectChat(peer)
    fun createGroupChat(groupName: String, selectedPeers: List<PeerEndpoint>) =
        runtime.createGroupChat(groupName, selectedPeers)
    fun updateGroupChat(chatId: String, newTitle: String, memberIds: List<String>, actorName: String) =
        runtime.updateGroupChat(chatId, newTitle, memberIds, actorName)
    fun clearChatHistory(chatId: String) = runtime.clearChatHistory(chatId)
    fun deleteChatThread(chatId: String) = runtime.deleteChatThread(chatId)
    fun deleteMessage(chatId: String, messageId: String) = runtime.deleteMessage(chatId, messageId)
    fun toggleReaction(chatId: String, messageId: String, emoji: String) =
        runtime.toggleReaction(chatId, messageId, emoji)
    fun setLocalTyping(chatId: String, isTyping: Boolean) = runtime.setLocalTyping(chatId, isTyping)
    fun sendTextMessage(chatId: String, rawText: String, replyTo: ChatMessage? = null) =
        runtime.sendTextMessage(chatId, rawText, replyTo)
    fun sendFileMessage(chatId: String, uri: Uri, replyTo: ChatMessage? = null) =
        runtime.sendFileMessage(chatId, uri, replyTo)
    fun sendVoiceMessage(chatId: String, file: File, durationMs: Long, replyTo: ChatMessage? = null) =
        runtime.sendVoiceMessage(chatId, file, durationMs, replyTo)
    fun setAppInForeground(inForeground: Boolean) = runtime.setAppInForeground(inForeground)
    fun stopServers() = runtime.stopServers()
    fun restartServers() = runtime.ensureStarted()
}
