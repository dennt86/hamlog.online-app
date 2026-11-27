package online.hamlog.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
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
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) {
            running.set(false); active = false; stopSelf(); return START_NOT_STICKY
        }
        if (AgentNetwork.wifiRoute(this) == null) {
            running.set(false); active = false
            AgentState.prefs(this).edit().putBoolean("running", false).putString("status", "Подключите телефон к Wi‑Fi сети WSJT-X").apply()
            broadcastStatus(); stopSelf(); return START_NOT_STICKY
        }
        val port = AgentState.prefs(this).getInt("udp_port", DEFAULT_PORT)
        startForeground(NOTIFICATION_ID, notification("Ожидание WSJT-X · UDP $port"))
        AgentState.prefs(this).edit().putBoolean("running", true).putString("status", "Проверяем ключ HAMLOG…").apply()
        broadcastStatus()
        acquireWifiLock()
        apiExecutor.execute {
            try {
                val callsign = HamlogAgentApi.checkKey(key)
                if (!running.get()) return@execute
                AgentState.prefs(this).edit().putBoolean("authorized", true).putString("callsign", callsign).putString("status", "Ожидание WSJT-X · UDP $port").apply()
                broadcastStatus()
                Thread({
                    try { listen(port, key) }
                    catch (e: Exception) {
                        if (running.get()) {
                            Log.e(TAG, "Cannot bind WSJT-X UDP listener", e)
                            stopAgent("Ошибка UDP $port: ${e.message ?: "проверьте Wi‑Fi и порт"}"); stopSelf()
                        }
                    }
                }, "hamlog-udp-listener").start()
            } catch (e: Exception) {
                Log.e(TAG, "Agent listener stopped", e)
                stopAgent("Не удалось проверить ключ или подключиться к HAMLOG: ${e.message ?: "проверьте интернет"}"); stopSelf()
            }
        }
        return START_STICKY
    }

    private fun listen(port: Int, key: String) {
        val route = AgentNetwork.wifiRoute(this) ?: throw IOException("Подключите телефон к Wi‑Fi сети WSJT-X")
        val expectedPeerText = AgentState.prefs(this).getString("wsjt_sender_ip", "").orEmpty().trim()
        val expectedPeer = expectedPeerText.takeIf { it.isNotBlank() }?.let(AgentNetwork::parseIpv4)
        if (expectedPeerText.isNotBlank() && (expectedPeer == null || !AgentNetwork.isUsableHost(expectedPeer, route))) {
            throw IOException("IP компьютера WSJT-X должен быть IPv4 адресом в этой Wi‑Fi сети")
        }
        val udp = DatagramSocket(null)
        try {
            udp.reuseAddress = false
            route.network.bindSocket(udp)
            udp.bind(InetSocketAddress(port))
            udp.soTimeout = 0
            if (!running.get()) return
            socket = udp
            pinnedPeer = null
            val packetBuffer = ByteArray(2048)
            while (running.get()) {
                try {
                    val packet = DatagramPacket(packetBuffer, packetBuffer.size)
                    udp.receive(packet)
                    if (!AgentNetwork.isInSubnet(packet.address, route)) continue
                    if (expectedPeer != null && packet.address != expectedPeer) continue
                    val data = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                    if (WsjtxPacketParser.isHeartbeat(data)) {
                        val peer = pinnedPeer
                        if (peer != null && peer != packet.address) continue
                        pinnedPeer = packet.address
                        forwardPacket(udp, data, route)
                        AgentState.prefs(this).edit().putString("status", "WSJT-X на связи · ${packet.address.hostAddress}").apply()
                        broadcastStatus()
                        continue
                    }
                    if (pinnedPeer != packet.address) continue
                    forwardPacket(udp, data, route)
                    val qso = WsjtxPacketParser.parse(data) ?: continue
                    try {
                        apiExecutor.execute {
                            if (!running.get()) return@execute
                            val status = try { HamlogAgentApi.reportQso(key, qso); "Принято HAMLOG" }
                            catch (e: Exception) { "Не передано: ${e.message ?: "ошибка сети"}".take(140) }
                            AgentState.append(this, qso.call, qso.mode, qso.band(), status)
                            AgentState.prefs(this).edit().putString("status", "Последнее QSO: ${qso.call} · $status").apply()
                            broadcastStatus()
                        }
                    } catch (_: RejectedExecutionException) {
                        Log.w(TAG, "Dropped WSJT-X QSO packet: send queue is full")
                        AgentState.append(this, qso.call, qso.mode, qso.band(), "Не передано: очередь отправки заполнена")
                        AgentState.prefs(this).edit().putString("status", "QSO ${qso.call} не передано: очередь заполнена").apply()
                        broadcastStatus()
                    }
                } catch (e: Exception) {
                    if (running.get()) {
                        Log.e(TAG, "UDP receive failed", e)
                        throw e
                    }
                }
            }
        } finally {
            if (socket === udp) socket = null
            udp.close()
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
        running.set(false)
        active = false
        socket?.close(); socket = null
        pinnedPeer = null
        runCatching { wifiLock?.release() }; wifiLock = null
        runCatching { cpuLock?.release() }; cpuLock = null
        AgentState.prefs(this).edit().putBoolean("running", false).putString("status", finalStatus).apply()
        broadcastStatus()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(CHANNEL_ID, "HAMLOG Agent", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun notification(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else @Suppress("DEPRECATION") Notification.Builder(this)
        return builder.setSmallIcon(android.R.drawable.stat_sys_upload_done).setContentTitle("Приём QSO из WSJT-X включён")
            .setContentText(text).setOngoing(true).build()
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
    }
}
