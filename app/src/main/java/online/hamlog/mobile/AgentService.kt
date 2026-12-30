package online.hamlog.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object AgentState {
    const val PREFS = "hamlog_agent_state"
    const val ACTION_STATUS = "online.hamlog.mobile.AGENT_STATUS"
    fun prefs(context: android.content.Context) = context.getSharedPreferences(PREFS, 0)
    @Synchronized
    fun append(context: android.content.Context, call: String, mode: String, band: String, status: String) {
        val prefs = prefs(context)
        val old = runCatching { JSONArray(prefs.getString("log", "[]")) }.getOrDefault(JSONArray())
        val next = JSONArray().put(JSONObject().put("call", call).put("mode", mode).put("band", band).put("status", status)
            .put("time", java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())))
        for (i in 0 until minOf(old.length(), 49)) next.put(old.getJSONObject(i))
        prefs.edit().putString("log", next.toString()).apply()
    }
}

class AgentService : Service() {
    private val running = AtomicBoolean(false)
    private val apiExecutor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(32))
    @Volatile private var socket: DatagramSocket? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var cpuLock: PowerManager.WakeLock? = null
    @Volatile private var pinnedPeer: InetAddress? = null
    @Volatile private var pinnedPeerSeenAt = 0L
    private var notificationText = ""

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopAgent(); stopSelf(); return START_NOT_STICKY
        }
        if (!running.compareAndSet(false, true)) return START_STICKY
        active = true
        val port = AgentState.prefs(this).getInt("udp_port", DEFAULT_PORT)
        // Android kills the app if a service launched with startForegroundService() stops
        // before calling startForeground(), so this must precede every early exit below.
        try {
            notificationText = "Ожидание WSJT-X · UDP $port"
            startForeground(NOTIFICATION_ID, notification(notificationText))
        } catch (e: Exception) {
            Log.e(TAG, "Foreground start was refused", e)
            stopAgent("Android не разрешил фоновый запуск · запустите приём заново"); stopSelf(); return START_NOT_STICKY
        }
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) {
            stopAgent("Сначала авторизуйте HAMLOG"); stopSelf(); return START_NOT_STICKY
        }
        if (AgentNetwork.wifiRoute(this) == null) {
            stopAgent("Подключите телефон к Wi‑Fi сети WSJT-X"); stopSelf(); return START_NOT_STICKY
        }
        AgentState.prefs(this).edit().putBoolean("running", true).apply()
        publishStatus("Проверяем ключ HAMLOG…")
        acquireWifiLock()
        apiExecutor.execute {
            var offline = false
            try {
                val callsign = HamlogAgentApi.checkKey(key)
                AgentState.prefs(this).edit().putBoolean("authorized", true).putString("callsign", callsign).apply()
            } catch (e: Exception) {
                Log.w(TAG, "Key check failed", e)
                // Without internet a previously confirmed key is enough: QSOs wait in the encrypted outbox.
                offline = e is IOException && AgentState.prefs(this).getBoolean("authorized", false)
                if (!offline) {
                    if (running.get()) {
                        stopAgent("Не удалось проверить ключ или подключиться к HAMLOG: ${e.message ?: "проверьте интернет"}"); stopSelf()
                    }
                    return@execute
                }
            }
            if (!running.get()) return@execute
            Thread({
                try { listenWhileRunning(port, key, offline) }
                catch (e: Exception) {
                    if (running.get()) {
                        Log.e(TAG, "WSJT-X UDP listener stopped", e)
                        stopAgent("Ошибка UDP $port: ${e.message ?: "проверьте Wi‑Fi и порт"}"); stopSelf()
                    }
                }
            }, "hamlog-udp-listener").start()
        }
        return START_STICKY
    }

    /** Re-binds the listener after the phone loses Wi-Fi or receives another address. */
    private fun listenWhileRunning(port: Int, key: String, offline: Boolean) {
        while (running.get()) {
            val route = AgentNetwork.wifiRoute(this)
            if (route == null) {
                publishStatus("Wi‑Fi отключён · жду подключения")
                try { Thread.sleep(WIFI_RETRY_MS) } catch (_: InterruptedException) { return }
                continue
            }
            val suffix = if (offline) " · нет связи с HAMLOG, QSO сохраняются в очередь" else ""
            publishStatus("Ожидание WSJT-X · ${route.address.hostAddress}:$port$suffix")
            listen(port, key, route)
        }
    }

    /** Returns when the agent stops or the Wi-Fi route changes. */
    private fun listen(port: Int, key: String, route: WifiRoute) {
        val expectedPeerText = AgentState.prefs(this).getString("wsjt_sender_ip", "").orEmpty().trim()
        val expectedPeer = expectedPeerText.takeIf { it.isNotBlank() }?.let(AgentNetwork::parseIpv4)
        if (expectedPeerText.isNotBlank() && (expectedPeer == null || !AgentNetwork.isUsableHost(expectedPeer, route))) {
            throw IOException("IP компьютера WSJT-X должен быть IPv4 адресом в этой Wi‑Fi сети")
        }
        val udp = DatagramSocket(null)
        try {
            udp.reuseAddress = false
            try {
                route.network.bindSocket(udp)
                udp.bind(InetSocketAddress(port))
            } catch (e: IOException) {
                if (routeChanged(route)) return
                throw e
            }
            udp.soTimeout = ROUTE_CHECK_MS
            socket = udp
            if (!running.get()) return
            // An address entered by the user is already the pin; no need to wait for a heartbeat.
            pinnedPeer = expectedPeer
            val packetBuffer = ByteArray(2048)
            while (running.get()) {
                val packet = DatagramPacket(packetBuffer, packetBuffer.size)
                try {
                    udp.receive(packet)
                } catch (_: SocketTimeoutException) {
                    if (routeChanged(route)) return
                    continue
                } catch (e: IOException) {
                    if (!running.get() || routeChanged(route)) return
                    throw e
                }
                handlePacket(udp, packet, route, expectedPeer, key)
            }
        } finally {
            if (socket === udp) socket = null
            udp.close()
        }
    }

    private fun routeChanged(route: WifiRoute): Boolean = AgentNetwork.wifiRoute(this) != route

    private fun handlePacket(udp: DatagramSocket, packet: DatagramPacket, route: WifiRoute, expectedPeer: InetAddress?, key: String) {
        val sender = packet.address
        if (!AgentNetwork.isInSubnet(sender, route)) return
        if (expectedPeer != null && sender != expectedPeer) return
        val data = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
        val now = SystemClock.elapsedRealtime()
        if (WsjtxPacketParser.isHeartbeat(data)) {
            val peer = pinnedPeer
            // A silent peer is released: the computer may have received a new DHCP address.
            if (peer != null && peer != sender && now - pinnedPeerSeenAt < PEER_TIMEOUT_MS) return
            pinnedPeer = sender
            pinnedPeerSeenAt = now
            forwardPacket(udp, data, route)
            publishStatus("WSJT-X на связи · ${sender.hostAddress}")
            return
        }
        if (pinnedPeer != sender) return
        pinnedPeerSeenAt = now
        forwardPacket(udp, data, route)
        WsjtxPacketParser.parse(data)?.let { handleQso(it, key) }
    }

    /** Stores the QSO before sending it, so a lost connection or a stopped service cannot lose it. */
    private fun handleQso(qso: AgentQso, key: String) {
        val queued = runCatching { QsoOutbox.add(this, qso) }
            .onFailure { Log.e(TAG, "Could not store QSO in the outbox", it) }.getOrNull()
        try {
            apiExecutor.execute { upload(qso, queued, key) }
        } catch (_: RejectedExecutionException) {
            Log.w(TAG, "Send queue is full")
            reportResult(qso, if (queued != null) "Сохранено на телефоне: очередь отправки занята" else "Не передано: очередь отправки заполнена")
        }
    }

    private fun upload(qso: AgentQso, queued: QueuedQso?, key: String) {
        if (queued != null && !QsoOutbox.beginUpload(queued.id)) return
        try {
            // The user may have already sent or deleted this record from the form.
            if (queued != null && !QsoOutbox.contains(this, queued.id)) return
            HamlogAgentApi.reportAdif(key, queued?.adif ?: qso.toAdif())
            val removed = queued == null || runCatching { QsoOutbox.remove(this, queued.id) }.isSuccess
            reportResult(qso, if (removed) "Принято HAMLOG" else "Принято HAMLOG, но осталось в очереди: не отправляйте повторно")
        } catch (e: Exception) {
            val reason = (e.message ?: "ошибка сети").take(140)
            reportResult(qso, when {
                queued == null -> "Не передано: $reason"
                e is HamlogRejectedException -> "HAMLOG отклонил: $reason · осталось в очереди"
                else -> "Нет подтверждения, сохранено в очередь: $reason"
            })
        } finally {
            if (queued != null) QsoOutbox.endUpload(queued.id)
        }
    }

    private fun reportResult(qso: AgentQso, result: String) {
        AgentState.append(this, qso.call, qso.mode, qso.band(), result)
        if (running.get()) publishStatus("Последнее QSO: ${qso.call} · $result") else broadcastStatus()
    }

    private fun publishStatus(text: String) {
        AgentState.prefs(this).edit().putString("status", text).apply()
        broadcastStatus()
        synchronized(this) {
            if (!running.get() || text == notificationText) return
            notificationText = text
            runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text)) }
        }
    }

    private fun forwardPacket(socket: DatagramSocket, data: ByteArray, route: WifiRoute) {
        val prefs = AgentState.prefs(this)
        if (!prefs.getBoolean("forward_enabled", false)) return
        val host = prefs.getString("forward_host", "").orEmpty().trim()
        val port = prefs.getInt("forward_port", 3373)
        val address = AgentNetwork.parseIpv4(host) ?: return
        if (port !in 1024..65535 || !AgentNetwork.isUsableHost(address, route)) return
        runCatching { socket.send(DatagramPacket(data, data.size, InetSocketAddress(address, port))) }
            .onFailure { Log.w(TAG, "Could not forward WSJT-X packet to $host:$port", it) }
    }

    private fun acquireWifiLock() {
        runCatching {
            val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
            wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "HAMLOGAgent:UdpListener").apply { setReferenceCounted(false); acquire() }
        }
        runCatching {
            val power = getSystemService(POWER_SERVICE) as PowerManager
            cpuLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HAMLOGAgent:UdpListener").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun stopAgent(finalStatus: String = "Остановлен") {
        val wasRunning = running.getAndSet(false)
        active = false
        socket?.close(); socket = null
        pinnedPeer = null
        runCatching { wifiLock?.release() }; wifiLock = null
        runCatching { cpuLock?.release() }; cpuLock = null
        // onDestroy() stops again after an error; keep the first, meaningful reason.
        if (wasRunning) {
            AgentState.prefs(this).edit().putBoolean("running", false).putString("status", finalStatus).apply()
            broadcastStatus()
        }
        synchronized(this) { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "HAMLOG Agent", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, AgentActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_upload_done).setContentTitle("Приём QSO из WSJT-X включён")
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Остановить", stop).build()).build()
    }

    private fun broadcastStatus() { sendBroadcast(Intent(AgentState.ACTION_STATUS).setPackage(packageName)) }
    override fun onDestroy() { stopAgent(); apiExecutor.shutdownNow(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "online.hamlog.mobile.agent.START"
        const val ACTION_STOP = "online.hamlog.mobile.agent.STOP"
        const val DEFAULT_PORT = 2237
        @Volatile var active: Boolean = false
            private set
        private const val TAG = "HamlogAgent"
        private const val CHANNEL_ID = "hamlog_agent_service"
        private const val NOTIFICATION_ID = 2237
        private const val ROUTE_CHECK_MS = 15_000
        private const val WIFI_RETRY_MS = 5_000L
        private const val PEER_TIMEOUT_MS = 90_000L
    }
}
