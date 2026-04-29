package com.example.intercom

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import java.net.Inet6Address

/**
 * Browses the LAN via mDNS for `_intercom._tcp` services advertised by the
 * signaling server. When a service is resolved, fires the listener with a
 * `ws://<host>:<port>` URL ready to feed into SignalingClient.
 *
 * Some Wi-Fi chipsets drop multicast packets unless an app holds a
 * MulticastLock, so we acquire one for the lifetime of the discovery.
 */
class SignalingDiscovery(context: Context) {

    companion object {
        private const val TAG = "SignalingDiscovery"
        private const val SERVICE_TYPE = "_intercom._tcp."
    }

    fun interface OnServerFound {
        fun onServer(url: String, displayName: String)
    }

    private val appContext = context.applicationContext
    private val nsdManager: NsdManager =
        appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var listener: OnServerFound? = null

    fun start(listener: OnServerFound) {
        if (discoveryListener != null) return
        this.listener = listener

        try {
            val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("intercom-mdns").apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not acquire multicast lock: ${e.message}")
        }

        discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Start discovery failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Stop discovery failed: $errorCode")
            }
            override fun onDiscoveryStarted(serviceType: String) {
                Log.d(TAG, "Discovery started: $serviceType")
            }
            override fun onDiscoveryStopped(serviceType: String) {
                Log.d(TAG, "Discovery stopped: $serviceType")
            }
            override fun onServiceFound(info: NsdServiceInfo) {
                Log.d(TAG, "Found service: ${info.serviceName}")
                resolve(info)
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                Log.d(TAG, "Lost service: ${info.serviceName}")
            }
        }

        try {
            nsdManager.discoverServices(
                SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener
            )
        } catch (e: Exception) {
            Log.w(TAG, "discoverServices failed: ${e.message}")
        }
    }

    private fun resolve(info: NsdServiceInfo) {
        @Suppress("DEPRECATION")
        nsdManager.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Resolve failed for ${serviceInfo.serviceName}: $errorCode")
            }
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val addr = serviceInfo.host?.hostAddress ?: return
                // IPv6 hosts need brackets in URLs
                val host = if (serviceInfo.host is Inet6Address) "[$addr]" else addr
                val url = "ws://$host:${serviceInfo.port}"
                Log.d(TAG, "Resolved: ${serviceInfo.serviceName} -> $url")
                listener?.onServer(url, serviceInfo.serviceName)
            }
        })
    }

    fun stop() {
        discoveryListener?.let {
            try { nsdManager.stopServiceDiscovery(it) } catch (_: Exception) {}
        }
        discoveryListener = null
        try { multicastLock?.release() } catch (_: Exception) {}
        multicastLock = null
        listener = null
    }
}
