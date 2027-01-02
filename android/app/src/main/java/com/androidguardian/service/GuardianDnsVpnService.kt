package com.androidguardian.service

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.util.Log
import android.util.LruCache
import com.androidguardian.alarm.data.MorningFocusLockManager
import com.androidguardian.data.GuardianRepository
import uniffi.guardian_bridge.expandBlockedDomains
import uniffi.guardian_bridge.isYtProxyHost
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local DNS-only VpnService (Layer 4):
 * - Captures DNS queries routed to 10.0.0.2/32 without tunneling general HTTP/media traffic.
 * - Sinkholes `YOUTUBE_PROXY_DOMAINS` + user `blockedDomains` (and `YOUTUBE_INFRA_DOMAINS` if user
 *   explicitly blocked `youtube.com`) with NXDOMAIN.
 * - Detects Private DNS (DoT port 853) and VPN revocation (`onRevoke`) so Accessibility/UI can escalate.
 */
class GuardianDnsVpnService : VpnService() {
    private var vpnInterface: ParcelFileDescriptor? = null
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }
        startVpnIfNeeded()
        return START_STICKY
    }

    override fun onRevoke() {
        Log.w(TAG, "VPN revoked by OS or another VPN app — escalating Accessibility protection")
        val repo = GuardianRepository.getInstance(applicationContext)
        repo.setVpnRevoked(true)
        repo.setVpnActive(false)
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    private fun startVpnIfNeeded() {
        if (running.get()) return
        val repo = GuardianRepository.getInstance(applicationContext)
        val pfd = runCatching {
            Builder()
                .setSession("Android Guardian DNS Filter")
                .addAddress("10.0.0.1", 32)
                .addDnsServer("10.0.0.2")
                .addRoute("10.0.0.2", 32)
                .setBlocking(true)
                .establish()
        }.onFailure {
            Log.w(TAG, "Failed to establish local DNS VPN", it)
        }.getOrNull() ?: return

        vpnInterface = pfd
        running.set(true)
        repo.setVpnRevoked(false)
        repo.setVpnActive(true)

        val thread = Thread({
            runDnsLoop(pfd, repo)
        }, "GuardianDnsVpnThread")
        thread.isDaemon = true
        workerThread = thread
        thread.start()
    }

    private fun runDnsLoop(pfd: ParcelFileDescriptor, repo: GuardianRepository) {
        val input = FileInputStream(pfd.fileDescriptor)
        val output = FileOutputStream(pfd.fileDescriptor)
        val buffer = ByteArray(4096)
        val upstreamAddr = runCatching { InetAddress.getByName(UPSTREAM_DNS_IP) }.getOrNull()
        // One slow upstream answer must not hold up every other lookup on the device
        val forwarders = ThreadPoolExecutor(
            MAX_PARALLEL_LOOKUPS,
            MAX_PARALLEL_LOOKUPS,
            10L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(MAX_QUEUED_LOOKUPS),
            { r -> Thread(r, "GuardianDnsForwarder").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardPolicy()
        ).apply { allowCoreThreadTimeOut(true) }

        fun respond(parsed: ParsedDnsPacket, responseDns: ByteArray) {
            val ipPacket = DnsPacketParser.buildIpv4UdpResponse(parsed, responseDns)
            synchronized(output) { runCatching { output.write(ipPacket) } }
        }

        while (running.get()) {
            val readLen = runCatching { input.read(buffer) }.getOrDefault(-1)
            if (readLen <= 0) {
                if (!running.get()) break
                // Reads normally block; if the tunnel keeps failing, do not spin a CPU core on it
                runCatching { Thread.sleep(READ_RETRY_DELAY_MS) }
                continue
            }
            val parsed = DnsPacketParser.parseIpv4UdpDns(buffer, readLen) ?: continue
            val nowSec = repo.effectiveNowEpochSec()
            val state = repo.state.value
            val paused = state.isPaused(nowSec)
            val morningLockActive = repo.morningFocusLockRemainingMs(nowSec * 1000L) > 0L
            val blocked = shouldSinkholeDomain(
                qname = parsed.qname,
                userDomains = state.blockedDomains,
                youtubeGuardEnabled = state.youtubeGuardEnabled && !paused,
                morningFocusLockActive = morningLockActive && !paused
            ) || AdultSiteBlocker.evaluateHost(parsed.qname, AdultSiteBlocker.index(this)) != null

            if (blocked) {
                respond(parsed, DnsPacketParser.buildNxdomainDnsPayload(parsed.dnsPayload))
            } else {
                forwarders.execute {
                    forwardUpstreamDns(parsed.dnsPayload, upstreamAddr)?.let { respond(parsed, it) }
                }
            }
        }
        forwarders.shutdownNow()
    }

    private fun forwardUpstreamDns(
        queryPayload: ByteArray,
        upstreamAddr: InetAddress?
    ): ByteArray? {
        val addr = upstreamAddr ?: return null
        val respBuf = ByteArray(1500)
        return runCatching {
            DatagramSocket().use { socket ->
                protect(socket)
                socket.soTimeout = 2_000
                val req = DatagramPacket(queryPayload, queryPayload.size, addr, 53)
                socket.send(req)
                val respPacket = DatagramPacket(respBuf, respBuf.size)
                socket.receive(respPacket)
                respBuf.copyOfRange(0, respPacket.length)
            }
        }.getOrNull()
    }

    private fun stopVpn() {
        running.set(false)
        runCatching { vpnInterface?.close() }
        vpnInterface = null
        workerThread?.interrupt()
        workerThread = null
        GuardianRepository.getInstance(applicationContext).setVpnActive(false)
    }

    companion object {
        private const val TAG = "GuardianDnsVpnService"
        private const val UPSTREAM_DNS_IP = "185.228.168.10" // CleanBrowsing Adult Filter IPv4
        private const val MAX_PARALLEL_LOOKUPS = 8
        private const val MAX_QUEUED_LOOKUPS = 256
        private const val READ_RETRY_DELAY_MS = 100L
        const val ACTION_START = "com.androidguardian.action.START_DNS_VPN"
        const val ACTION_STOP = "com.androidguardian.action.STOP_DNS_VPN"

        private val domainCacheLock = Any()
        private var cachedRuleKey: Triple<List<String>, Boolean, Boolean>? = null
        private var cachedExpandedSet: Set<String> = emptySet()
        private val hostDecisionCache = LruCache<String, Boolean>(256)

        private fun normalizeHostKey(rawHost: String): String {
            val trimmed = rawHost.trim().trimEnd('.').lowercase()
            if (!trimmed.startsWith("www.")) return trimmed
            val stripped = trimmed.removePrefix("www.")
            return if (stripped.contains('.')) stripped else trimmed
        }

        fun shouldSinkholeDomain(
            qname: String,
            userDomains: List<String>,
            youtubeGuardEnabled: Boolean,
            morningFocusLockActive: Boolean = false
        ): Boolean {
            val host = normalizeHostKey(qname)
            if (host.isEmpty() || !host.contains('.')) return false

            val ruleKey = Triple(userDomains, youtubeGuardEnabled, morningFocusLockActive)
            val expandedSet = synchronized(domainCacheLock) {
                if (cachedRuleKey != ruleKey) {
                    val effectiveInputs = if (morningFocusLockActive) {
                        userDomains + MorningFocusLockManager.MORNING_LOCK_DOMAINS
                    } else {
                        userDomains
                    }
                    val expanded = runCatching {
                        expandBlockedDomains(effectiveInputs, youtubeGuardEnabled)
                    }.getOrDefault(effectiveInputs)
                    cachedExpandedSet = expanded.mapNotNullTo(HashSet(expanded.size)) {
                        normalizeHostKey(it).takeIf { norm -> norm.contains('.') }
                    }
                    cachedRuleKey = ruleKey
                    hostDecisionCache.evictAll()
                }
                hostDecisionCache.get(host)?.let { return it }
                cachedExpandedSet
            }

            var blocked = false
            if (youtubeGuardEnabled && runCatching { isYtProxyHost(host) }.getOrDefault(false)) {
                blocked = true
            } else if (expandedSet.isNotEmpty()) {
                var cur: String? = host
                while (!cur.isNullOrEmpty()) {
                    if (cur in expandedSet) {
                        blocked = true
                        break
                    }
                    val dot = cur.indexOf('.')
                    cur = if (dot >= 0 && dot + 1 < cur.length) cur.substring(dot + 1) else null
                }
            }

            synchronized(domainCacheLock) {
                if (cachedRuleKey == ruleKey) {
                    hostDecisionCache.put(host, blocked)
                }
            }
            return blocked
        }

        fun isPrivateDnsActive(context: Context): Boolean =
            runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                val lp = cm?.getLinkProperties(cm.activeNetwork)
                lp?.isPrivateDnsActive == true
            }.getOrDefault(false)

        fun stopIfRunning(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, GuardianDnsVpnService::class.java).apply {
                        action = ACTION_STOP
                    }
                )
            }
        }
    }
}
