package online.hamlog.mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Native CAT transport for common Kenwood, Yaesu and Icom serial command sets. */
class CatRadioService : Service() {
    private val io = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var channel: CatChannel? = null
    @Volatile private var family = CatFamily.KENWOOD
    @Volatile private var rigProfile: OmniRigProfile? = null
    @Volatile private var pttMethod = PTT_CAT
    @Volatile private var civAddress = 0x94
    @Volatile private var civFrequencyBytes = 5
    @Volatile private var ptt = false
    @Volatile private var radioResponding = false
    private var poll: ScheduledFuture<*>? = null
    private var pollCount = 0

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "CAT трансивера", NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CONNECT -> connect(intent)
            ACTION_DISCONNECT -> io.execute { disconnect("Отключено") }
            ACTION_SET_FREQUENCY -> intent.getLongExtra(EXTRA_FREQUENCY, 0L).takeIf { it in MIN_HZ..MAX_HZ }?.let { hz ->
                io.execute { runCommand("Не удалось установить частоту") { setFrequency(hz) } }
            }
            ACTION_SET_MODE -> intent.getStringExtra(EXTRA_MODE)?.let { mode ->
                io.execute { runCommand("Не удалось установить режим") { setMode(mode) } }
            }
            ACTION_PTT -> {
                val enabled = intent.getBooleanExtra(EXTRA_ENABLED, false)
                io.execute { runCommand("Не удалось изменить передачу") { setPtt(enabled) } }
            }
        }
        return START_NOT_STICKY
    }

    private fun connect(intent: Intent) {
        val selectedFamily = CatFamily.fromId(intent.getStringExtra(EXTRA_FAMILY))
        val selectedRigProfile = intent.getStringExtra(EXTRA_RIG_PROFILE)?.let { OmniRigProfiles.get(this, it) }
        val selectedPttMethod = intent.getIntExtra(EXTRA_PTT_METHOD, PTT_CAT).coerceIn(PTT_CAT, PTT_DTR)
        val selectedCivAddress = intent.getIntExtra(EXTRA_CIV_ADDRESS, 0x94).coerceIn(0, 0xFF)
        val dataBits = intent.getIntExtra(EXTRA_DATA_BITS, UsbSerialPort.DATABITS_8).let { if (it == UsbSerialPort.DATABITS_7) it else UsbSerialPort.DATABITS_8 }
        val stopBits = intent.getIntExtra(EXTRA_STOP_BITS, UsbSerialPort.STOPBITS_1).let { if (it == UsbSerialPort.STOPBITS_2) it else UsbSerialPort.STOPBITS_1 }
        val parity = when (intent.getIntExtra(EXTRA_PARITY, 0)) {
            1 -> UsbSerialPort.PARITY_EVEN
            2 -> UsbSerialPort.PARITY_ODD
            else -> UsbSerialPort.PARITY_NONE
        }
        val deviceId = intent.getIntExtra(EXTRA_USB_DEVICE_ID, -1)
        val address = intent.getStringExtra(EXTRA_BT_ADDRESS)
        val baud = intent.getIntExtra(EXTRA_BAUD, 9600).coerceIn(1200, 115200)
        startForeground(NOTIFICATION_ID, notification("Подключение к трансиверу…"))
        status("Проверяю ответ трансивера…", connected = false)
        io.execute {
            try {
                poll?.cancel(true); poll = null
                if (ptt) runCatching { setPtt(false) }
                closeChannel()
                family = selectedFamily
                rigProfile = selectedRigProfile
                pttMethod = selectedPttMethod
                civAddress = selectedCivAddress
                if (intent.hasExtra(EXTRA_RIG_PROFILE) && selectedRigProfile == null) throw IOException("CAT-профиль не найден. Обновите приложение и выберите модель ещё раз.")
                channel = when {
                    deviceId >= 0 -> openUsb(deviceId, baud, dataBits, stopBits, parity)
                    !address.isNullOrBlank() -> openBluetooth(address)
                    else -> throw IOException("Выберите USB-устройство или Bluetooth-адаптер")
                }
                selectedRigProfile?.initialize()?.forEach { runRigCommand(it, RESPONSE_TIMEOUT_MS) }
                val frequency = try {
                    readFrequency()
                } catch (e: IOException) {
                    // Keep the USB port open for read-only retries, but do not mark the
                    // radio connected or enable controls until CI-V returns valid data.
                    if (channel !is UsbChannel) throw e
                    val modeProbe = runCatching { readMode() }.getOrNull()
                    if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                        Log.d(TAG, "CI-V mode probe after frequency timeout: ${modeProbe ?: "no valid reply"}")
                    }
                    radioResponding = false
                    status(noCatReplyStatus(), connected = false)
                    updateNotification("USB-CAT открыт · нет ответа CI-V")
                    schedulePoll()
                    return@execute
                }
                radioResponding = true
                val mode = runCatching { readMode() }.getOrNull()
                status("Трансивер отвечает · подключено", connected = true, frequencyHz = frequency, radioMode = mode)
                updateNotification("CAT подключён · ${formatFrequency(frequency)}")
                schedulePoll()
            } catch (e: Exception) {
                Log.e(TAG, "CAT connection failed", e)
                closeChannel()
                status("Не подключено: ${e.message ?: "проверьте порт и параметры радио"}", connected = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun openUsb(deviceId: Int, baud: Int, dataBits: Int, stopBits: Int, parity: Int): CatChannel {
        val manager = getSystemService(USB_SERVICE) as UsbManager
        val device = manager.deviceList.values.firstOrNull { it.deviceId == deviceId }
            ?: throw IOException("USB-устройство не найдено. Проверьте OTG-кабель или хаб.")
        if (!manager.hasPermission(device)) throw IOException("Разрешите приложению доступ к USB-устройству")
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(manager)
            .firstOrNull { it.device.deviceId == deviceId }
            ?: throw IOException("USB-Serial адаптер не поддерживается. Нужен FTDI, CP210x, CH340, PL2303 или CDC/ACM.")
        val connection = manager.openDevice(device) ?: throw IOException("Android не открыл USB-порт")
        val port = driver.ports.firstOrNull() ?: run { connection.close(); throw IOException("У адаптера нет последовательного порта") }
        try {
            port.open(connection)
            port.setParameters(baud, dataBits, stopBits, parity)
            // Match the working OmniRig profile: RTS idle Low (PTT is active High),
            // DTR idle High (CW key line stays inactive on this interface).
            runCatching { port.setRTS(false) }
            runCatching { port.setDTR(pttMethod != PTT_DTR) }
        } catch (e: Exception) {
            runCatching { port.close() }; connection.close(); throw e
        }
        return UsbChannel(port, manager, device.deviceId)
    }

    private fun openBluetooth(address: String): CatChannel {
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            throw IOException("Разрешите доступ к Bluetooth в настройках Android")
        }
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: throw IOException("На телефоне нет Bluetooth")
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        runCatching { adapter.cancelDiscovery() }
        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        socket.connect()
        return BluetoothChannel(socket)
    }

    private fun readFrequency(timeoutMs: Long = RESPONSE_TIMEOUT_MS): Long {
        rigProfile?.let { profile ->
            val query = profile.frequencyQuery()
            val response = exchangeRigCommand(query, timeoutMs, buildQueryFrame = true)
            return profile.decodeFrequency(response)
        }
        if (family == CatFamily.ICOM) {
            val attempts = if (timeoutMs >= RESPONSE_TIMEOUT_MS) ICOM_CONNECT_ATTEMPTS else 1
            var lastError: IOException? = null
            repeat(attempts) { attempt ->
                try {
                    val response = exchangeIcom(byteArrayOf(CMD_READ_FREQUENCY.toByte()), timeoutMs)
                    return parseIcomFrequency(response) ?: run {
                        Log.w(TAG, "Invalid CI-V frequency frame: ${response.joinToString("") { "%02X".format(it) }}")
                        throw IOException("Ответ CI-V пришёл, но данные частоты некорректны. Проверьте формат ответа трансивера.")
                    }
                } catch (e: IOException) {
                    lastError = e
                    if (attempt + 1 < attempts) SystemClock.sleep(ICOM_RETRY_DELAY_MS)
                }
            }
            throw lastError ?: IOException("Не удалось прочитать частоту по CI-V")
        }
        return parseAsciiFrequency(exchangeAscii("FA;", timeoutMs))
            ?: throw IOException("Радио не вернуло частоту по выбранному CAT-протоколу. Проверьте модель и скорость.")
    }

    private fun readMode(timeoutMs: Long = RESPONSE_TIMEOUT_MS): String? {
        rigProfile?.let { profile ->
            val query = profile.modeQuery() ?: return null
            val response = exchangeRigCommand(query, timeoutMs, buildQueryFrame = true)
            return profile.decodeMode(response)
        }
        return when (family) {
        CatFamily.ICOM -> parseIcomMode(exchangeIcom(byteArrayOf(CMD_READ_MODE.toByte()), timeoutMs))
        CatFamily.YAESU -> parseYaesuMode(exchangeAscii("MD0;", timeoutMs))
        CatFamily.KENWOOD -> parseAsciiMode(exchangeAscii("MD;", timeoutMs))
        }
    }

    private fun setFrequency(hz: Long) {
        if (!radioResponding) throw IOException("Трансивер не подтвердил CAT-связь; установка частоты заблокирована")
        rigProfile?.let { profile -> runRigCommand(profile.setFrequency(hz), RESPONSE_TIMEOUT_MS); return }
        when (family) {
            CatFamily.ICOM -> exchangeIcom(byteArrayOf(CMD_SET_FREQUENCY.toByte()) + encodeIcomFrequency(hz, civFrequencyBytes))
            CatFamily.KENWOOD -> exchangeAscii("FA${String.format(Locale.US, "%011d", hz)};")
            CatFamily.YAESU -> {
                if (hz !in YAESU_FT991_MIN_HZ..YAESU_FT991_MAX_HZ) throw IOException("FT-991A принимает CAT-частоты от 30 до 470 МГц")
                channel?.write("FA${String.format(Locale.US, "%09d", hz)};".toByteArray(Charsets.US_ASCII))
                    ?: throw IOException("CAT не подключён")
            }
        }
    }

    private fun setMode(mode: String) {
        if (!radioResponding) throw IOException("Трансивер не подтвердил CAT-связь; установка режима заблокирована")
        val code = mode.uppercase(Locale.US)
        val profile = rigProfile
        if (profile != null) {
            runRigCommand(profile.setMode(code), RESPONSE_TIMEOUT_MS)
        } else when (family) {
            CatFamily.ICOM -> {
                val civMode = ICOM_MODES[code] ?: throw IOException("Этот режим пока не поддержан для CI-V")
                exchangeIcom(byteArrayOf(CMD_SET_MODE.toByte(), civMode.toByte(), 0x01))
            }
            CatFamily.KENWOOD -> {
                val rigMode = KENWOOD_MODES[code] ?: throw IOException("Этот режим пока не поддержан для Kenwood CAT")
                exchangeAscii("MD$rigMode;")
            }
            CatFamily.YAESU -> {
                val rigMode = YAESU_MODES[code] ?: throw IOException("Этот режим пока не поддержан для Yaesu CAT")
                channel?.write("MD0${String.format(Locale.US, "%X", rigMode)};".toByteArray(Charsets.US_ASCII))
                    ?: throw IOException("CAT не подключён")
            }
        }
        // Query immediately after the write. Waiting for the periodic mode poll made
        // the UI appear to revert to the old mode and could silently mask rejected commands.
        val actual = readMode(RESPONSE_TIMEOUT_MS)
            ?: throw IOException("Команда $code отправлена, но профиль не умеет подтвердить режим радио")
        if (!modeMatches(code, actual)) throw IOException("Трансивер остался в режиме $actual вместо $code")
        status("Режим радио подтверждён: $actual", connected = true, radioMode = actual)
    }

    private fun modeMatches(requested: String, actual: String): Boolean {
        val target = requested.uppercase(Locale.US)
        val reported = actual.uppercase(Locale.US)
        return when (target) {
            "DATA", "RTTY" -> reported == target || reported == "DATA" || reported == "RTTY" || reported == "USB"
            "CW-R" -> reported == "CW-R" || reported == "CW"
            else -> target == reported
        }
    }

    private fun setPtt(enabled: Boolean) {
        if (ptt == enabled) return
        val active = channel ?: throw IOException("CAT не подключён")
        if (enabled && !radioResponding) throw IOException("Трансивер не подтвердил CAT-связь; PTT заблокирован")
        rigProfile?.let { profile ->
            when (pttMethod) {
                PTT_RTS -> (active as? UsbChannel)?.setPttLine(enabled)
                    ?: throw IOException("RTS доступен только для USB-Serial подключения")
                PTT_DTR -> (active as? UsbChannel)?.setDtrLine(enabled)
                    ?: throw IOException("DTR доступен только для USB-Serial подключения")
                else -> {
                    val command = profile.pttCommand(enabled)
                        ?: throw IOException("В профиле ${profile.displayName} нет CAT-команды PTT; выберите RTS/DTR или другой кабель")
                    runRigCommand(command, PTT_ACK_TIMEOUT_MS)
                }
            }
            ptt = enabled
            status(if (enabled) "Передача включена" else "Приём", connected = radioResponding)
            return
        }
        when (family) {
            CatFamily.ICOM -> {
                if (active is UsbChannel) {
                    // The homemade interface maps RTS to PTT and DTR to CW.
                    // DTR stays low; assert RTS only while the user holds PTT.
                    active.setPttLine(enabled)
                } else {
                    val payload = byteArrayOf(CMD_PTT.toByte(), 0x00, if (enabled) 0x01 else 0x00)
                    val packet = byteArrayOf(0xFE.toByte(), 0xFE.toByte(), civAddress.toByte(), 0xE0.toByte()) + payload + byteArrayOf(0xFD.toByte())
                    active.write(packet)
                    runCatching { active.readUntil(0xFD, PTT_ACK_TIMEOUT_MS) }
                }
            }
            CatFamily.KENWOOD -> {
                active.write((if (enabled) "TX;" else "RX;").toByteArray(Charsets.US_ASCII))
            }
            CatFamily.YAESU -> {
                // FT-991A CAT: TX2 keys the radio; TX0 releases it. TX1 only
                // selects CAT TX and does not put the radio on the air.
                active.write((if (enabled) "TX2;" else "TX0;").toByteArray(Charsets.US_ASCII))
            }
        }
        ptt = enabled
        status(
            when {
                enabled && radioResponding -> "Передача включена"
                enabled -> "PTT включён через RTS · CI-V не отвечает"
                radioResponding -> "Приём"
                else -> "Приём · CI-V не отвечает"
            },
            connected = radioResponding
        )
    }

    private fun runRigCommand(command: RigCommand, timeoutMs: Long) {
        val active = channel ?: throw IOException("CAT не подключён")
        if (command.bytes.isEmpty()) throw IOException("Пустая CAT-команда в профиле")
        active.write(command.bytes)
        if (command.replyLength == 0 && command.replyEnd.isNullOrBlank()) return
        exchangeRigReply(command, timeoutMs, buildQueryFrame = false)
    }

    private fun exchangeRigCommand(command: RigCommand, timeoutMs: Long, buildQueryFrame: Boolean): ByteArray {
        val active = channel ?: throw IOException("CAT не подключён")
        if (command.bytes.isEmpty()) throw IOException("Пустая CAT-команда в профиле")
        active.write(command.bytes)
        return exchangeRigReply(command, timeoutMs, buildQueryFrame)
    }

    private fun exchangeRigReply(command: RigCommand, timeoutMs: Long, buildQueryFrame: Boolean): ByteArray {
        val active = channel ?: throw IOException("CAT не подключён")
        val isCiV = command.bytes.size >= 6 && command.bytes[0] == 0xFE.toByte() && command.bytes.last() == 0xFD.toByte()
        val hasEchoedQueryInDefinition = profileValidateContainsQuery(command) || (isCiV && command.replyLength > command.bytes.size)
        val composite = buildQueryFrame && hasEchoedQueryInDefinition
        val end = command.replyEnd?.let { runCatching { OmniRigProfile.parseCommand(it).lastOrNull()?.toInt()?.and(0xFF) }.getOrNull() }
        val configuredLength = command.replyLength
        val expectedPayloadLength = if (hasEchoedQueryInDefinition && configuredLength > command.bytes.size) configuredLength - command.bytes.size else configuredLength
        var response: ByteArray
        if (end != null) {
            response = active.readUntil(end, timeoutMs)
            if (response.contentEquals(command.bytes)) response = active.readUntil(end, timeoutMs)
        } else if (expectedPayloadLength > 0) {
            if (isCiV) {
                response = active.readUntil(0xFD, timeoutMs)
                if (response.contentEquals(command.bytes)) response = active.readUntil(0xFD, timeoutMs)
                if (response.size != expectedPayloadLength) {
                    throw IOException("Ответ CAT ${response.size} байт, профиль ${command.bytes.size + expectedPayloadLength} байт; проверьте модель и скорость")
                }
            } else {
                response = active.readExactly(expectedPayloadLength, timeoutMs)
            }
        } else {
            return byteArrayOf()
        }
        val result = if (composite) command.bytes + response else response
        if (buildQueryFrame && !command.validate.isNullOrBlank() && !validateRigReply(result, command.validate)) {
            throw IOException("Ответ радио не соответствует профилю выбранной модели")
        }
        return result
    }

    private fun profileValidateContainsQuery(command: RigCommand): Boolean {
        val raw = command.validate ?: return false
        val bits = raw.substringAfter('|', raw).trim()
        val pattern = runCatching { OmniRigProfile.parsePattern(bits) }.getOrNull() ?: return false
        if (pattern.size < command.bytes.size) return false
        return command.bytes.indices.all { pattern[it] == command.bytes[it] }
    }

    private fun validateRigReply(reply: ByteArray, rawRule: String): Boolean {
        val rule = rawRule.trim()
        val parts = rule.split('|')
        if (parts.size >= 2) {
            val mask = OmniRigProfile.parsePattern(parts[0]) ?: return false
            val bits = OmniRigProfile.parsePattern(parts[1]) ?: return false
            if (mask.size != bits.size || reply.size < bits.size) return false
            return bits.indices.all { (reply[it].toInt() and mask[it].toInt()) == (bits[it].toInt() and mask[it].toInt()) }
        }
        val expected = OmniRigProfile.parsePattern(rule) ?: return false
        if (reply.size < expected.size) return false
        if (rule.startsWith('(')) {
            return expected.indices.all { index -> expected[index] == '.'.code.toByte() || expected[index] == reply[index] }
        }
        return expected.indices.all { expected[it] == reply[it] }
    }

    private fun exchangeAscii(command: String, timeoutMs: Long = RESPONSE_TIMEOUT_MS): String {
        val active = channel ?: throw IOException("CAT не подключён")
        active.write(command.toByteArray(Charsets.US_ASCII))
        return active.readUntil(0x3B, timeoutMs).toString(Charsets.US_ASCII).trim()
    }

    private fun exchangeIcom(payload: ByteArray, timeoutMs: Long = RESPONSE_TIMEOUT_MS): ByteArray {
        val active = channel ?: throw IOException("CAT не подключён")
        val packet = byteArrayOf(0xFE.toByte(), 0xFE.toByte(), civAddress.toByte(), 0xE0.toByte()) + payload + byteArrayOf(0xFD.toByte())
        active.write(packet)
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        var sawLocalEcho = false
        while (true) {
            val remaining = deadline - SystemClock.elapsedRealtime()
            if (remaining <= 0) throw noCiVResponse(sawLocalEcho)
            val response = try {
                active.readUntil(0xFD, remaining)
            } catch (e: IOException) {
                if (sawLocalEcho) throw noCiVResponse(true, e)
                throw e
            }
            if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
                Log.d(TAG, "CI-V RX: ${response.joinToString(" ") { "%02X".format(it) }}")
            }
            // Some USB-serial/CI-V interfaces echo the transmitted request first. It is not a radio reply.
            if (response.contentEquals(packet)) { sawLocalEcho = true; continue }
            if (response.size < 6 || response[0] != 0xFE.toByte() || response[1] != 0xFE.toByte()) continue
            if (response[2] != 0xE0.toByte() || (response[3].toInt() and 0xFF) != civAddress) continue
            val responseCommand = response[4].toInt() and 0xFF
            if (responseCommand == 0xFA) throw IOException("Трансивер отклонил CI-V-команду. Проверьте адрес трансивера.")
            if (responseCommand == (payload[0].toInt() and 0xFF)) return response
            // A few interfaces send an ACK before the requested read-data frame. Keep listening for the data.
            if (responseCommand == 0xFB && payload[0] !in setOf(CMD_READ_FREQUENCY.toByte(), CMD_READ_MODE.toByte())) return response
        }
    }

    private fun noCiVResponse(sawLocalEcho: Boolean, cause: IOException? = null) = IOException(
        if (sawLocalEcho) "USB-адаптер вернул только эхо запроса, ответа радио нет. Проверьте CI-V-кабель и подключение к разъёму трансивера."
        else "Трансивер не ответил на CI-V. Проверьте CI-V-кабель, адрес и скорость.",
        cause
    )

    private fun parseIcomFrequency(response: ByteArray): Long? {
        if (response[4] != CMD_READ_FREQUENCY.toByte()) return null
        // IC-7400 normally returns five BCD bytes. CI-V 731 compatibility mode
        // returns four, so accept both documented frame sizes.
        val dataBytes = when (response.size) {
            10 -> 4
            11 -> 5
            else -> return null
        }
        var hz = 0L
        var place = 1L
        for (i in 5 until 5 + dataBytes) {
            val value = response[i].toInt() and 0xFF
            val tens = (value ushr 4) and 0xF
            val ones = value and 0xF
            if (tens > 9 || ones > 9) return null
            hz += (tens * 10L + ones) * place
            place *= 100L
        }
        return hz.takeIf { it in MIN_HZ..MAX_HZ }?.also { civFrequencyBytes = dataBytes }
    }

    private fun parseIcomMode(response: ByteArray): String? {
        if (response.size < 7 || response[4] != CMD_READ_MODE.toByte()) return null
        val code = response[5].toInt() and 0xFF
        return ICOM_MODES.entries.firstOrNull { it.value == code }?.key
    }

    private fun parseAsciiFrequency(response: String): Long? = Regex("FA([0-9]{5,11})").find(response)?.groupValues?.get(1)?.toLongOrNull()
        ?.takeIf { it in MIN_HZ..MAX_HZ }

    private fun parseAsciiMode(response: String): String? {
        val value = Regex("MD([0-9])").find(response)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return KENWOOD_MODES.entries.firstOrNull { it.value == value }?.key
    }

    private fun parseYaesuMode(response: String): String? {
        val value = Regex("MD0([0-9A-E]);").find(response)?.groupValues?.get(1)?.toIntOrNull(16) ?: return null
        return YAESU_MODES.entries.firstOrNull { it.value == value }?.key
    }

    private fun encodeIcomFrequency(hz: Long, dataBytes: Int): ByteArray {
        val width = dataBytes * 2
        val digits = hz.toString().padStart(width, '0')
        if (digits.length > width) throw IOException("Частота не помещается в CI-V 731: трансивер настроен на 4 байта частоты")
        return ByteArray(dataBytes) { i ->
            val pairStart = digits.length - (i + 1) * 2
            val tens = digits[pairStart].digitToInt()
            val ones = digits[pairStart + 1].digitToInt()
            ((tens shl 4) or ones).toByte()
        }
    }

    private fun runCommand(errorPrefix: String, operation: () -> Unit) {
        try { operation() } catch (e: Exception) {
            Log.w(TAG, errorPrefix, e)
            status("$errorPrefix: ${e.message ?: "проверьте параметры трансивера"}", connected = radioResponding)
        }
    }

    private fun disconnect(message: String) {
        poll?.cancel(true); poll = null
        if (ptt) runCatching { setPtt(false) }
        closeChannel()
        radioResponding = false
        status(message, connected = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun closeChannel() {
        val active = channel
        if (active is UsbChannel) {
            runCatching { active.setPttLine(false) }
            runCatching { active.setDtrLine(pttMethod != PTT_DTR) }
        }
        runCatching { active?.close() }
        channel = null
        ptt = false
        radioResponding = false
    }

    private fun noCatReplyStatus(): String = if (rigProfile == null && family == CatFamily.ICOM) CI_V_NO_REPLY_STATUS
    else "CAT-адаптер открыт, но трансивер не ответил по выбранному профилю. Проверьте точную модель, скорость CAT и кабель."

    private fun isPttAvailable(): Boolean = when (pttMethod) {
        PTT_RTS, PTT_DTR -> channel is UsbChannel
        else -> rigProfile?.let { it.pttCommand(true) != null && it.pttCommand(false) != null } ?: true
    }

    private fun schedulePoll() {
        poll?.cancel(true)
        poll = io.scheduleWithFixedDelay({
            if (ptt) return@scheduleWithFixedDelay
            val usb = channel as? UsbChannel
            if (usb != null && !usb.isDeviceAttached()) {
                disconnect("USB CAT-интерфейс отключён")
                return@scheduleWithFixedDelay
            }
            try {
                val freq = readFrequency(POLL_TIMEOUT_MS)
                radioResponding = true
                // Keep the serial line free for prompt PTT switching: query mode less
                // often than frequency, and never let a silent mode query stall TX.
                val currentMode = if (++pollCount % MODE_POLL_EVERY == 0) {
                    runCatching { readMode(POLL_TIMEOUT_MS) }.getOrNull()
                } else null
                status("Трансивер отвечает · подключено", connected = true, frequencyHz = freq, radioMode = currentMode)
                updateNotification("CAT подключён · ${formatFrequency(freq)}")
            } catch (e: Exception) {
                Log.w(TAG, "CAT polling failed", e)
                val activeUsb = channel as? UsbChannel
                if (activeUsb != null && activeUsb.isUsable() && !e.message.orEmpty().contains("Error writing", ignoreCase = true)) {
                    radioResponding = false
                    status(noCatReplyStatus(), connected = false)
                    updateNotification("USB-CAT открыт · нет ответа CI-V")
                } else {
                    disconnect("Связь с USB CAT-интерфейсом потеряна: ${e.message ?: "проверьте кабель и подключение"}")
                }
            }
        }, 500, FREQUENCY_POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    private fun status(
        message: String,
        connected: Boolean,
        frequencyHz: Long? = null,
        radioMode: String? = null,
        pttAvailable: Boolean = connected && isPttAvailable()
    ) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val shownFrequency = if (connected) frequencyHz ?: prefs.getLong("frequency_hz", 0L) else 0L
        val shownMode = if (connected) radioMode ?: prefs.getString("radio_mode", "").orEmpty() else ""
        prefs.edit().putString("status", message).putBoolean("connected", connected).putBoolean("ptt", ptt)
            .putBoolean("ptt_available", pttAvailable)
            .putLong("frequency_hz", shownFrequency).putString("radio_mode", shownMode).apply()
        sendBroadcast(Intent(ACTION_STATUS).setPackage(packageName).putExtra(EXTRA_STATUS, message)
            .putExtra(EXTRA_CONNECTED, connected).putExtra(EXTRA_PTT, ptt).putExtra(EXTRA_PTT_AVAILABLE, pttAvailable)
            .putExtra(EXTRA_FREQUENCY, shownFrequency).putExtra(EXTRA_MODE, shownMode))
    }

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(this, 1, Intent(this, CatRadioService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("HAMLOG · CAT").setContentText(text).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build()).build()
    }

    private fun updateNotification(text: String) = getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))

    override fun onDestroy() {
        poll?.cancel(true)
        if (ptt) runCatching { setPtt(false) }
        closeChannel(); isRunning = false; io.shutdownNow(); super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private interface CatChannel {
        fun write(data: ByteArray)
        fun readUntil(end: Int, timeoutMs: Long): ByteArray
        fun readExactly(length: Int, timeoutMs: Long): ByteArray
        fun close()
    }

    private class UsbChannel(
        private val port: UsbSerialPort,
        private val manager: UsbManager,
        private val deviceId: Int
    ) : CatChannel {
        private val pendingBytes = java.util.ArrayDeque<Int>()
        fun setPttLine(enabled: Boolean) { port.setRTS(enabled) }
        fun setDtrLine(high: Boolean) { port.setDTR(high) }
        fun isDeviceAttached(): Boolean = manager.deviceList.values.any { it.deviceId == deviceId }
        fun isUsable(): Boolean = isDeviceAttached() && port.isOpen
        override fun write(data: ByteArray) { port.write(data, 700) }
        override fun readUntil(end: Int, timeoutMs: Long): ByteArray {
            val out = ByteArrayOutputStream(); val buffer = ByteArray(128); val until = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < until) {
                while (!pendingBytes.isEmpty()) {
                    val value = pendingBytes.removeFirst()
                    out.write(value)
                    if (value == end) return out.toByteArray()
                }
                val count = port.read(buffer, 100)
                if (count > 0) for (i in 0 until count) {
                    val value = buffer[i].toInt() and 0xFF
                    out.write(value)
                    if (value == end) {
                        for (pending in i + 1 until count) pendingBytes.addLast(buffer[pending].toInt() and 0xFF)
                        return out.toByteArray()
                    }
                }
            }
            if (out.size() > 0) return out.toByteArray()
            throw IOException("Трансивер не ответил. Проверьте модель, скорость и CI-V-адрес.")
        }
        override fun readExactly(length: Int, timeoutMs: Long): ByteArray {
            val out = ByteArrayOutputStream(); val buffer = ByteArray(128); val until = SystemClock.elapsedRealtime() + timeoutMs
            while (out.size() < length && SystemClock.elapsedRealtime() < until) {
                while (!pendingBytes.isEmpty() && out.size() < length) out.write(pendingBytes.removeFirst())
                if (out.size() >= length) break
                val count = port.read(buffer, 100)
                if (count > 0) for (i in 0 until count) {
                    if (out.size() < length) out.write(buffer[i].toInt() and 0xFF)
                    else pendingBytes.addLast(buffer[i].toInt() and 0xFF)
                }
            }
            if (out.size() != length) throw IOException("Трансивер вернул ${out.size()} из $length ожидаемых CAT-байт")
            return out.toByteArray()
        }
        override fun close() { port.close() }
    }

    private class BluetoothChannel(private val socket: BluetoothSocket) : CatChannel {
        private val input = socket.inputStream; private val output = socket.outputStream
        override fun write(data: ByteArray) { output.write(data); output.flush() }
        override fun readUntil(end: Int, timeoutMs: Long): ByteArray {
            val out = ByteArrayOutputStream(); val until = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < until) {
                while (input.available() > 0) { val value = input.read(); if (value < 0) throw IOException("Bluetooth-устройство отключено"); out.write(value); if (value == end) return out.toByteArray() }
                Thread.sleep(10)
            }
            if (out.size() > 0) return out.toByteArray()
            throw IOException("Трансивер не ответил по Bluetooth")
        }
        override fun readExactly(length: Int, timeoutMs: Long): ByteArray {
            val out = ByteArrayOutputStream(); val until = SystemClock.elapsedRealtime() + timeoutMs
            while (out.size() < length && SystemClock.elapsedRealtime() < until) {
                while (input.available() > 0 && out.size() < length) {
                    val value = input.read(); if (value < 0) throw IOException("Bluetooth-устройство отключено"); out.write(value)
                }
                if (out.size() < length) Thread.sleep(10)
            }
            if (out.size() != length) throw IOException("Трансивер вернул ${out.size()} из $length ожидаемых CAT-байт по Bluetooth")
            return out.toByteArray()
        }
        override fun close() { socket.close() }
    }

    private enum class CatFamily(val id: String) {
        KENWOOD("kenwood"), YAESU("yaesu"), ICOM("icom");
        companion object { fun fromId(value: String?) = entries.firstOrNull { it.id == value } ?: KENWOOD }
    }

    companion object {
        @Volatile var isRunning: Boolean = false
            private set
        const val ACTION_CONNECT = "online.hamlog.mobile.cat.CONNECT"
        const val ACTION_DISCONNECT = "online.hamlog.mobile.cat.DISCONNECT"
        const val ACTION_STATUS = "online.hamlog.mobile.cat.STATUS"
        const val ACTION_SET_FREQUENCY = "online.hamlog.mobile.cat.SET_FREQUENCY"
        const val ACTION_SET_MODE = "online.hamlog.mobile.cat.SET_MODE"
        const val ACTION_PTT = "online.hamlog.mobile.cat.PTT"
        const val EXTRA_USB_DEVICE_ID = "usb_device_id"
        const val EXTRA_BT_ADDRESS = "bt_address"
        const val EXTRA_FAMILY = "family"
        const val EXTRA_RIG_PROFILE = "rig_profile"
        const val EXTRA_PTT_METHOD = "ptt_method"
        const val EXTRA_DATA_BITS = "data_bits"
        const val EXTRA_PARITY = "parity"
        const val EXTRA_STOP_BITS = "stop_bits"
        const val EXTRA_BAUD = "baud"
        const val EXTRA_CIV_ADDRESS = "civ_address"
        const val EXTRA_FREQUENCY = "frequency_hz"
        const val EXTRA_MODE = "radio_mode"
        const val EXTRA_STATUS = "status"
        const val EXTRA_CONNECTED = "connected"
        const val EXTRA_PTT = "ptt"
        const val EXTRA_PTT_AVAILABLE = "ptt_available"
        const val EXTRA_ENABLED = "enabled"
        const val PREFS = "cat_radio_state"
        private const val CHANNEL = "cat_radio"
        private const val NOTIFICATION_ID = 8122
        private const val TAG = "HamlogCAT"
        private const val RESPONSE_TIMEOUT_MS = 650L
        private const val ICOM_CONNECT_ATTEMPTS = 3
        private const val ICOM_RETRY_DELAY_MS = 180L
        private const val POLL_TIMEOUT_MS = 100L
        private const val PTT_ACK_TIMEOUT_MS = 60L
        private const val PTT_CAT = 0
        private const val PTT_RTS = 1
        private const val PTT_DTR = 2
        private const val FREQUENCY_POLL_INTERVAL_MS = 1000L
        private const val MODE_POLL_EVERY = 5
        private const val CI_V_NO_REPLY_STATUS = "USB-адаптер открыт, но трансивер не ответил по CI-V. RTS/PTT — отдельная линия и не подтверждает CAT-связь. Проверьте штекер CI-V 3,5 мм в REMOTE, адрес 66h и скорость CI-V (можно Auto). Частота и PTT остаются заблокированы до ответа радио."
        private const val MIN_HZ = 1L
        private const val MAX_HZ = 100_000_000_000L
        private const val YAESU_FT991_MIN_HZ = 30_000_000L
        private const val YAESU_FT991_MAX_HZ = 470_000_000L
        private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val CMD_READ_FREQUENCY = 0x03
        private const val CMD_SET_FREQUENCY = 0x05
        private const val CMD_READ_MODE = 0x04
        private const val CMD_SET_MODE = 0x06
        private const val CMD_PTT = 0x1C
        private val KENWOOD_MODES = mapOf("LSB" to 1, "USB" to 2, "CW" to 3, "FM" to 4, "AM" to 5, "DATA" to 6, "CW-R" to 7, "RTTY" to 9)
        private val YAESU_MODES = mapOf("LSB" to 1, "USB" to 2, "CW" to 3, "FM" to 4, "AM" to 5, "DATA" to 12, "CW-R" to 7, "RTTY" to 6, "RTTY-R" to 9)
        private val ICOM_MODES = mapOf("LSB" to 0, "USB" to 1, "AM" to 2, "CW" to 3, "RTTY" to 4, "FM" to 5, "CW-R" to 7, "RTTY-R" to 8, "DATA" to 1)
        private fun formatFrequency(hz: Long) = String.format(Locale.US, "%.6f MHz", hz / 1_000_000.0)
    }
}
