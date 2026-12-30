package dev.tvicin.lazer.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

/** Bir servis türünü ağda arar; adresler değiştikçe [found] güncel kalır. Geri çağrılar ana iş parçacığındadır. */
class Finder(
    private val ctx: Context, private val type: String, private val found: MutableMap<String, NsdServiceInfo>,
    private val onFound: (String) -> Unit, private val onFail: (Int) -> Unit,
) : NsdManager.DiscoveryListener {
    private val nsd = ctx.getSystemService(NsdManager::class.java)
    private val watchers = HashMap<String, NsdManager.ServiceInfoCallback>()
    private var running = false

    fun start() { running = true; nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, this) }

    fun stop() {
        if (running) runCatching { nsd.stopServiceDiscovery(this) }
        running = false
        watchers.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        watchers.clear(); found.clear()
    }

    private fun ui(f: () -> Unit) = ctx.mainExecutor.execute(f)

    override fun onServiceFound(i: NsdServiceInfo) = ui {
        if (!running || watchers.containsKey(i.serviceName)) return@ui
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(e: Int) {}
            override fun onServiceUpdated(s: NsdServiceInfo) { if (running) { found[i.serviceName] = s; onFound(i.serviceName) } }
            override fun onServiceLost() { found.remove(i.serviceName) }
            override fun onServiceInfoCallbackUnregistered() {}
        }
        watchers[i.serviceName] = cb
        nsd.registerServiceInfoCallback(i, ctx.mainExecutor, cb)
    }
    override fun onServiceLost(i: NsdServiceInfo) = ui {
        watchers.remove(i.serviceName)?.let { runCatching { nsd.unregisterServiceInfoCallback(it) } }
        found.remove(i.serviceName)
    }
    override fun onDiscoveryStarted(t: String) {}
    override fun onDiscoveryStopped(t: String) {}
    override fun onStartDiscoveryFailed(t: String, e: Int) = ui { running = false; onFail(e) }
    override fun onStopDiscoveryFailed(t: String, e: Int) {}
}

fun NsdServiceInfo.address() = hostAddresses.firstOrNull { it is java.net.Inet4Address } ?: hostAddresses.firstOrNull()
