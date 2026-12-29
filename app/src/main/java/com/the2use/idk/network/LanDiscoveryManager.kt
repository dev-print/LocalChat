package com.the2use.idk.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import com.the2use.idk.data.DeviceProfile
import com.the2use.idk.data.PeerEndpoint
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap

class LanDiscoveryManager(
    context: Context,
    private val onPeersChanged: (List<PeerEndpoint>) -> Unit,
    private val onDiscoveryStateChanged: (Boolean) -> Unit
) {
    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    private var registeredServiceName: String? = null
    private var localProfileId: String = ""
    private var localPort: Int = 0

    private val discoveredById = ConcurrentHashMap<String, PeerEndpoint>()
    private val serviceNameToPeerId = ConcurrentHashMap<String, String>()
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var isResolving = false

    fun start(profile: DeviceProfile, port: Int) {
        stop()
        localProfileId = profile.id
        localPort = port
        acquireMulticastLock()
        registerService(profile, port)
        startDiscovery()
    }

    fun updateProfile(profile: DeviceProfile) {
        localProfileId = profile.id
        if (localPort > 0) {
            unregisterService()
            registerService(profile, localPort)
        }
    }

    fun refresh() {
        val currentId = localProfileId
        val currentPort = localPort
        if (currentId.isBlank() || currentPort <= 0) return
        stopDiscovery()
        startDiscovery()
    }

    fun stop() {
        stopDiscovery()
        unregisterService()
        releaseMulticastLock()
        synchronized(resolveQueue) {
            resolveQueue.clear()
            isResolving = false
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager.createMulticastLock("LocalChatNsdLock").apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    private fun registerService(profile: DeviceProfile, port: Int) {
        val shortId = profile.id.replace("-", "").take(6)
        val cleanName = profile.name.replace(Regex("[^a-zA-Z0-9 _-]"), "").trim().ifBlank { "Device" }
        val serviceInfo = NsdServiceInfo().apply {
            serviceName = "LocalChat-$cleanName-$shortId".take(55)
            serviceType = SERVICE_TYPE
            this.port = port
            setAttribute("id", profile.id)
            setAttribute("name", profile.name.take(40))
        }

        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                registeredServiceName = info.serviceName
                Log.d(TAG, "Registered NSD service: ${info.serviceName}")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }

            override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                Log.d(TAG, "NSD service unregistered")
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD unregistration failed: $errorCode")
            }
        }
        registrationListener = listener
        runCatching {
            nsdManager.registerService(serviceInfo, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            Log.w(TAG, "Failed to start NSD registration", it)
        }
    }

    private fun unregisterService() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching { nsdManager.unregisterService(listener) }
    }

    private fun startDiscovery() {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                onDiscoveryStateChanged(true)
            }

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("_localchat")) return
                if (service.serviceName == registeredServiceName) return
                enqueueResolve(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                val peerId = serviceNameToPeerId.remove(service.serviceName) ?: return
                discoveredById[peerId]?.let { existing ->
                    discoveredById[peerId] = existing.copy(isOnline = false)
                    emitPeers()
                }
            }

            override fun onDiscoveryStopped(serviceType: String) {
                onDiscoveryStateChanged(false)
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD start discovery failed: $errorCode")
                onDiscoveryStateChanged(false)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD stop discovery failed: $errorCode")
                onDiscoveryStateChanged(false)
            }
        }

        discoveryListener = listener
        runCatching {
            nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            Log.w(TAG, "Failed to discover NSD services", it)
            onDiscoveryStateChanged(false)
        }
    }

    private fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        runCatching { nsdManager.stopServiceDiscovery(listener) }
        onDiscoveryStateChanged(false)
    }

    private fun enqueueResolve(service: NsdServiceInfo) {
        synchronized(resolveQueue) {
            resolveQueue.addLast(service)
            if (!isResolving) {
                resolveNextLocked()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNextLocked() {
        val next = resolveQueue.pollFirst()
        if (next == null) {
            isResolving = false
            return
        }
        isResolving = true
        runCatching {
            nsdManager.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        Log.w(TAG, "Resolve failed for ${serviceInfo.serviceName}: $errorCode")
                        synchronized(resolveQueue) { resolveNextLocked() }
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        handleResolvedService(serviceInfo)
                        synchronized(resolveQueue) { resolveNextLocked() }
                    }
                }
            )
        }.onFailure {
            Log.w(TAG, "resolveService threw", it)
            resolveNextLocked()
        }
    }

    private fun handleResolvedService(info: NsdServiceInfo) {
        val host = resolveHostAddress(info) ?: return
        val port = info.port
        if (port <= 0) return

        val attrs = info.attributes
        val peerId = attrs["id"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
            ?: info.serviceName
        if (peerId == localProfileId) return

        val displayName = attrs["name"]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
            ?: info.serviceName.removePrefix("LocalChat-").substringBeforeLast("-")

        serviceNameToPeerId[info.serviceName] = peerId
        discoveredById[peerId] = PeerEndpoint(
            id = peerId,
            name = displayName,
            host = host,
            port = port,
            lastSeenMs = System.currentTimeMillis(),
            isOnline = true
        )
        emitPeers()
    }

    @Suppress("DEPRECATION")
    private fun resolveHostAddress(info: NsdServiceInfo): String? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.firstOrNull { !it.isLoopbackAddress && it.hostAddress?.contains(':') == false }
                ?.hostAddress
                ?: info.hostAddresses.firstOrNull { !it.isLoopbackAddress }?.hostAddress
        } else {
            info.host?.hostAddress
        }
    }

    private fun emitPeers() {
        val list = discoveredById.values
            .sortedWith(compareByDescending<PeerEndpoint> { it.isOnline }.thenBy { it.name.lowercase() })
        onPeersChanged(list)
    }

    companion object {
        const val SERVICE_TYPE = "_localchat._tcp."
        private const val TAG = "LanDiscovery"
    }
}
