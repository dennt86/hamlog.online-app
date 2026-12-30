package online.hamlog.mobile

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

class CatActivity : Activity() {
    private lateinit var transportSpinner: Spinner
    private lateinit var deviceSpinner: Spinner
    private lateinit var familySpinner: Spinner
    private lateinit var baudSpinner: Spinner
    private lateinit var pttMethodSpinner: Spinner
    private lateinit var dataBitsSpinner: Spinner
    private lateinit var paritySpinner: Spinner
    private lateinit var stopBitsSpinner: Spinner
    private lateinit var usbSerialOptions: LinearLayout
    private lateinit var frequency: EditText
    private lateinit var modeSpinner: Spinner
    private lateinit var status: TextView
    private lateinit var pttButton: Button
    private var pttAvailable = false
    private var pttHeld = false
    private var usbDevices: List<UsbDevice> = emptyList()
    private var bluetoothDevices: List<android.bluetooth.BluetoothDevice> = emptyList()
    private var awaitingUsb: UsbDevice? = null
    private var awaitingPermissionConnect = false
    private var restoringSettings = true
    private var refreshingDevices = false
    private var suppressModeSpinnerListener = false
    private var modeSelectionDirty = false
    private var pendingModeRequest: String? = null
    private var pendingModeRequestAt = 0L
    private var lastModeSpinnerValue = ""
    private var radioProfiles: List<OmniRigProfile> = emptyList()
    private val catPrefs get() = getSharedPreferences(CatRadioService.PREFS, MODE_PRIVATE)
    private val dark get() = getSharedPreferences(MainActivity.DISPLAY_PREFS, MODE_PRIVATE).getBoolean(MainActivity.DARK_THEME_KEY, false)
    private val screenBackground get() = if (dark) Color.rgb(12, 20, 26) else Color.rgb(242, 247, 249)
    private val cardColor get() = if (dark) Color.rgb(25, 39, 47) else Color.WHITE
    private val primary get() = if (dark) Color.rgb(235, 243, 247) else NAVY
    private val secondary get() = if (dark) Color.rgb(165, 184, 196) else Color.rgb(91, 108, 120)
    private val border get() = if (dark) Color.rgb(65, 86, 97) else Color.rgb(202, 215, 222)

    private val updates = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == CatRadioService.ACTION_STATUS) {
                val text = intent.getStringExtra(CatRadioService.EXTRA_STATUS).orEmpty()
                val connected = intent.getBooleanExtra(CatRadioService.EXTRA_CONNECTED, false)
                val ptt = intent.getBooleanExtra(CatRadioService.EXTRA_PTT, false)
                val canPtt = intent.getBooleanExtra(CatRadioService.EXTRA_PTT_AVAILABLE, connected)
                val hz = intent.getLongExtra(CatRadioService.EXTRA_FREQUENCY, 0L)
                val radioMode = intent.getStringExtra(CatRadioService.EXTRA_MODE).orEmpty()
                renderStatus(text, connected, ptt, canPtt, hz, radioMode)
            }
        }
    }
    private val usbPermission = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_USB_PERMISSION) return
            val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                else @Suppress("DEPRECATION") (intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) as? UsbDevice)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (granted && device != null && awaitingPermissionConnect) startConnection(device)
            else status.text = "USB-доступ не разрешён. Разрешите доступ и нажмите «Подключить» ещё раз."
            awaitingPermissionConnect = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = if (Build.VERSION.SDK_INT >= 35) Color.TRANSPARENT else NAVY
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            window.navigationBarColor = if (dark) screenBackground else Color.WHITE
            window.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        buildUi()
        restoreCatSettings()
        installModeSpinnerTracking()
        restoringSettings = false
        refreshDevices()
    }

    override fun onResume() {
        super.onResume()
        val statusFilter = IntentFilter(CatRadioService.ACTION_STATUS)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updates, statusFilter, RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") registerReceiver(updates, statusFilter)
        val usbFilter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbPermission, usbFilter, RECEIVER_NOT_EXPORTED) else @Suppress("DEPRECATION") registerReceiver(usbPermission, usbFilter)
        val prefs = catPrefs
        if (!CatRadioService.isRunning) {
            prefs.edit().putBoolean("connected", false).putBoolean("ptt", false)
                .putBoolean("ptt_available", false)
                .putLong("frequency_hz", 0L).putString("radio_mode", "")
                .putString("status", "Трансивер не подключён").apply()
        }
        val connected = prefs.getBoolean("connected", false)
        renderStatus(
            prefs.getString("status", "Трансивер не подключён").orEmpty(),
            connected,
            prefs.getBoolean("ptt", false),
            prefs.getBoolean("ptt_available", connected),
            prefs.getLong("frequency_hz", 0L),
            prefs.getString("radio_mode", "").orEmpty()
        )
    }

    override fun onPause() {
        saveCatSettings()
        if (pttHeld) {
            pttHeld = false
            sendService(CatRadioService.ACTION_PTT) { putExtra(CatRadioService.EXTRA_ENABLED, false) }
        }
        runCatching { unregisterReceiver(updates) }; runCatching { unregisterReceiver(usbPermission) }
        super.onPause()
    }

    private fun buildUi() {
        val scroll = ScrollView(this).apply { setBackgroundColor(screenBackground); clipToPadding = false }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(10), dp(16), dp(28)); setBackgroundColor(screenBackground) }
        scroll.addView(root)
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        heading.addView(TextView(this).apply {
            text = "‹"; textSize = 36f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = rounded(TEAL, 14); contentDescription = "Назад"
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        heading.addView(TextView(this).apply { text = "CAT · трансивер"; textSize = 21f; setTextColor(primary); setTypeface(null, Typeface.BOLD); setPadding(dp(12), 0, 0, 0) })
        root.addView(heading)
        root.addView(TextView(this).apply {
            text = "Подключите радио к телефону USB-OTG/хабом или Bluetooth SPP. CAT читает частоту и режим, заполняет диапазон в журналах и может управлять PTT в DIGI. Для FT8/FT4 звук выбирается отдельно; цифровой режим QSO остаётся FT8/FT4, а не USB."
            textSize = 14f; setTextColor(secondary); setPadding(dp(2), dp(12), dp(2), dp(14))
        })

        val connection = card(root, "Подключение")
        label(connection, "Способ подключения")
        transportSpinner = spinner(connection, listOf("USB OTG / хаб", "Bluetooth SPP"))
        label(connection, "Устройство")
        deviceSpinner = spinner(connection, emptyList())
        val reload = button("Обновить список устройств") { refreshDevices() }
        connection.addView(reload, fullWidth())
        radioProfiles = OmniRigProfiles.list(this)
        label(connection, "Модель трансивера · профиль OmniRig (${radioProfiles.size} моделей с CAT-частотой)")
        familySpinner = spinner(connection, radioProfiles.map { it.displayName })
        if (radioProfiles.isEmpty()) throw IllegalStateException("В приложении отсутствуют CAT-профили OmniRig")
        label(connection, "Скорость CAT (бод)")
        baudSpinner = spinner(connection, BAUD_RATES.map(Int::toString))
        baudSpinner.setSelection(BAUD_RATES.indexOf(9600))
        usbSerialOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        label(usbSerialOptions, "Параметры USB-Serial")
        label(usbSerialOptions, "Биты данных")
        dataBitsSpinner = spinner(usbSerialOptions, listOf("8", "7"))
        label(usbSerialOptions, "Чётность")
        paritySpinner = spinner(usbSerialOptions, listOf("Нет", "Чётная", "Нечётная"))
        label(usbSerialOptions, "Стоп-биты")
        stopBitsSpinner = spinner(usbSerialOptions, listOf("1", "2"))
        connection.addView(usbSerialOptions)
        label(connection, "Управление передачей PTT")
        pttMethodSpinner = spinner(connection, listOf("Команда CAT из профиля", "Аппаратная линия RTS", "Аппаратная линия DTR"))
        pttMethodSpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        val pttHelp = TextView(this).apply {
            text = "CAT использует команду из профиля. RTS/DTR переключают линии USB-переходника и доступны только при USB-подключении; отпустите PTT сразу после проверки."
            textSize = 12f; setTextColor(secondary); setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        connection.addView(pttHelp)
        val profileCapabilities = TextView(this).apply {
            textSize = 12f; setTextColor(secondary); setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        connection.addView(profileCapabilities)
        fun showProfileCapabilities(position: Int) {
            val profile = radioProfiles.getOrNull(position)
            profileCapabilities.text = if (profile == null) "CAT-профиль не выбран" else buildString {
                append("В профиле: частота чтение/запись")
                append(if (profile.hasModeCommands) " · команды режимов есть" else " · команды режимов не заданы")
                append(if (profile.hasCatPtt) " · CAT PTT есть" else " · CAT PTT нет; выберите RTS/DTR при аппаратной линии")
            }
        }
        showProfileCapabilities(familySpinner.selectedItemPosition)
        val profileHelp = TextView(this).apply {
            text = "Библиотека содержит профили OmniRig. USB-драйвер переходника — отдельный уровень; совместимость зависит от чипа и его ревизии."
            textSize = 12f; setTextColor(secondary); setPadding(dp(2), dp(4), dp(2), dp(2))
        }
        connection.addView(profileHelp)
        transportSpinner.onItemSelectedListener = SimpleSelection { position, _ ->
            usbSerialOptions.visibility = if (position == 0) View.VISIBLE else View.GONE
            refreshDevices(); saveCatSettings()
        }
        familySpinner.onItemSelectedListener = SimpleSelection { position, _ -> showProfileCapabilities(position); saveCatSettings() }
        baudSpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        dataBitsSpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        paritySpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        stopBitsSpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        deviceSpinner.onItemSelectedListener = SimpleSelection { _, _ -> saveCatSettings() }
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(button("Подключить") { connectClicked() }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { rightMargin = dp(5); topMargin = dp(10) })
        buttons.addView(button("Отключить") { sendService(CatRadioService.ACTION_DISCONNECT) }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { leftMargin = dp(5); topMargin = dp(10) })
        connection.addView(buttons)
        status = TextView(this).apply { text = "Трансивер не подключён"; textSize = 14f; setTextColor(secondary); setPadding(dp(2), dp(12), dp(2), 0) }
        connection.addView(status)

        val controls = card(root, "Частота и режим")
        label(controls, "Частота, МГц")
        frequency = editField(""); frequency.inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
        controls.addView(frequency, fullWidth())
        controls.addView(button("Установить частоту на радио") {
            val hz = frequency.text.toString().trim().replace(',', '.').toDoubleOrNull()?.let { (it * 1_000_000.0).toLong() }
            if (hz == null || hz !in 1L..100_000_000_000L) toast("Введите корректную частоту в МГц")
            else sendService(CatRadioService.ACTION_SET_FREQUENCY) { putExtra(CatRadioService.EXTRA_FREQUENCY, hz) }
        }, fullWidth())
        label(controls, "Режим трансивера")
        modeSpinner = spinner(controls, listOf("USB", "LSB", "CW", "FM", "AM", "DATA", "CW-R", "RTTY"))
        controls.addView(button("Установить режим на радио") {
            val requested = modeSpinner.selectedItem?.toString().orEmpty().uppercase(Locale.US)
            if (requested.isBlank()) return@button
            pendingModeRequest = requested
            pendingModeRequestAt = android.os.SystemClock.elapsedRealtime()
            modeSelectionDirty = true
            status.text = "Отправляю команду режима $requested…"
            sendService(CatRadioService.ACTION_SET_MODE) { putExtra(CatRadioService.EXTRA_MODE, requested) }
        }, fullWidth())
        pttButton = button("Удерживайте для передачи (PTT)") {}
        pttButton.isEnabled = false
        pttButton.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (!pttAvailable) { toast("Сначала подключите USB-CAT интерфейс"); return@setOnTouchListener true }
                    pttHeld = true; view.isPressed = true
                    sendService(CatRadioService.ACTION_PTT) { putExtra(CatRadioService.EXTRA_ENABLED, true) }; true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    if (pttHeld) sendService(CatRadioService.ACTION_PTT) { putExtra(CatRadioService.EXTRA_ENABLED, false) }
                    pttHeld = false; true
                }
                else -> true
            }
        }
        controls.addView(pttButton, fullWidth())
        controls.addView(TextView(this).apply {
            text = "USB-линии как в OmniRig: RTS Low в покое, PTT активен при High; DTR удерживается High для неактивной линии CW. PTT станет доступен только после ответа CI‑V и включается, пока кнопка удерживается."
            textSize = 12f; setTextColor(secondary); setPadding(dp(2), dp(5), dp(2), 0)
        })

        root.addView(TextView(this).apply {
            text = "Для USB нужен телефон с USB-host и OTG-кабель/хаб; при нехватке питания используйте хаб с внешним питанием. Встроенный Android USB-Serial слой знает FTDI, PL2303, CP210x, CH340/CH341 и CDC/ACM; точная ревизия переходника и поддержка RTS/DTR могут отличаться. Bluetooth должен быть сопряжён и поддерживать последовательный профиль SPP."
            textSize = 12f; setTextColor(secondary); setPadding(dp(4), dp(10), dp(4), 0)
        })
        setContentView(scroll)
    }

    private fun restoreCatSettings() {
        val prefs = catPrefs
        transportSpinner.setSelection(prefs.getInt(KEY_TRANSPORT, 0).coerceIn(0, 1))
        val legacyFamily = prefs.getInt(KEY_FAMILY, 0).coerceIn(0, 2)
        val legacyAddress = prefs.getString(KEY_CIV_ADDRESS, "66")
        val oldProfileIndex = runCatching { prefs.getInt(KEY_RADIO_PROFILE, -1) }.getOrDefault(-1)
        val desiredProfile = prefs.getString(KEY_RADIO_PROFILE_FILE, null) ?: when {
            oldProfileIndex == 1 || legacyFamily == 1 -> "FT-991.ini"
            oldProfileIndex == 2 || (legacyFamily == 2 && legacyAddress == "66") -> "IC-746 Pro.ini"
            oldProfileIndex == 3 && legacyAddress == "94" -> "IC-7300.ini"
            oldProfileIndex == 3 -> "IC-746 Pro.ini"
            legacyFamily == 2 && legacyAddress == "94" -> "IC-7300.ini"
            legacyFamily == 2 -> "IC-746 Pro.ini"
            else -> "Kenwood.ini"
        }
        val profileIndex = radioProfiles.indexOfFirst { it.fileName.equals(desiredProfile, true) }.takeIf { it >= 0 } ?: 0
        familySpinner.setSelection(profileIndex)
        val legacyBaud = listOf(4800, 9600, 19200, 38400, 57600, 115200).getOrNull(prefs.getInt(KEY_BAUD_INDEX, 1))
        val baud = prefs.getInt(KEY_BAUD_RATE, legacyBaud ?: 9600)
        baudSpinner.setSelection(BAUD_RATES.indexOf(baud).takeIf { it >= 0 } ?: BAUD_RATES.indexOf(9600))
        dataBitsSpinner.setSelection(if (prefs.getInt(KEY_DATA_BITS, 8) == 7) 1 else 0)
        paritySpinner.setSelection(prefs.getInt(KEY_PARITY, 0).coerceIn(0, 2))
        stopBitsSpinner.setSelection(if (prefs.getInt(KEY_STOP_BITS, 1) == 2) 1 else 0)
        val migratedPtt = if (!prefs.contains(KEY_RADIO_PROFILE_FILE) && legacyFamily == 2) 1 else 0
        pttMethodSpinner.setSelection(prefs.getInt(KEY_PTT_METHOD, migratedPtt).coerceIn(0, 2))
    }

    private fun saveCatSettings() {
        if (restoringSettings || refreshingDevices || !::transportSpinner.isInitialized || !::deviceSpinner.isInitialized || !::familySpinner.isInitialized || !::baudSpinner.isInitialized) return
        val editor = catPrefs.edit()
            .putInt(KEY_TRANSPORT, transportSpinner.selectedItemPosition.coerceAtLeast(0))
            .putInt(KEY_FAMILY, legacyFamilyFor(radioProfiles.getOrNull(familySpinner.selectedItemPosition)?.fileName))
            .putString(KEY_RADIO_PROFILE_FILE, radioProfiles.getOrNull(familySpinner.selectedItemPosition)?.fileName ?: "Kenwood.ini")
            .putInt(KEY_BAUD_RATE, baudSpinner.selectedItem.toString().toIntOrNull() ?: 9600)
            .putInt(KEY_DATA_BITS, dataBitsSpinner.selectedItem.toString().toIntOrNull() ?: 8)
            .putInt(KEY_PARITY, paritySpinner.selectedItemPosition.coerceIn(0, 2))
            .putInt(KEY_STOP_BITS, stopBitsSpinner.selectedItem.toString().toIntOrNull() ?: 1)
            .putInt(KEY_PTT_METHOD, pttMethodSpinner.selectedItemPosition.coerceIn(0, 2))
        if (transportSpinner.selectedItemPosition == 0) {
            usbDevices.getOrNull(deviceSpinner.selectedItemPosition)?.let {
                editor.putInt(KEY_USB_VENDOR, it.vendorId).putInt(KEY_USB_PRODUCT, it.productId)
            }
        } else bluetoothDevices.getOrNull(deviceSpinner.selectedItemPosition)?.let {
            editor.putString(KEY_BT_ADDRESS, it.address)
        }
        editor.apply()
    }

    private fun selectSavedDevice() {
        val prefs = catPrefs
        val index = if (transportSpinner.selectedItemPosition == 0) {
            usbDevices.indexOfFirst { it.vendorId == prefs.getInt(KEY_USB_VENDOR, -1) && it.productId == prefs.getInt(KEY_USB_PRODUCT, -1) }
        } else bluetoothDevices.indexOfFirst { it.address == prefs.getString(KEY_BT_ADDRESS, null) }
        if (index >= 0) deviceSpinner.setSelection(index)
    }

    private fun refreshDevices() {
        if (!::deviceSpinner.isInitialized || !::transportSpinner.isInitialized) return
        refreshingDevices = true
        if (transportSpinner.selectedItemPosition == 0) {
            val manager = getSystemService(USB_SERVICE) as UsbManager
            usbDevices = manager.deviceList.values.toList()
            setSpinnerItems(deviceSpinner, usbDevices.map { "${it.manufacturerName ?: "USB"} ${it.productName ?: "Serial"} · ${it.deviceName} (${it.vendorId.toString(16)}:${it.productId.toString(16)})" }.ifEmpty { listOf("Подключите радио через OTG-кабель или USB-хаб") })
            selectSavedDevice()
        } else {
            if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                bluetoothDevices = emptyList(); setSpinnerItems(deviceSpinner, listOf("Нужно разрешить доступ к Bluetooth")); refreshingDevices = false; return
            }
            val adapter = BluetoothAdapter.getDefaultAdapter()
            bluetoothDevices = runCatching { adapter?.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())
            setSpinnerItems(deviceSpinner, bluetoothDevices.map { "${it.name ?: "Bluetooth CAT"} · ${it.address}" }.ifEmpty { listOf("Сначала сопрягите Bluetooth SPP в настройках Android") })
            selectSavedDevice()
        }
        refreshingDevices = false
        saveCatSettings()
    }

    private fun connectClicked() {
        saveCatSettings()
        if (transportSpinner.selectedItemPosition == 0) {
            val device = usbDevices.getOrNull(deviceSpinner.selectedItemPosition) ?: run { toast("Сначала подключите USB-радио"); return }
            val manager = getSystemService(USB_SERVICE) as UsbManager
            if (manager.hasPermission(device)) startConnection(device) else {
                awaitingUsb = device; awaitingPermissionConnect = true
                val intent = PendingIntent.getBroadcast(this, device.deviceId, Intent(ACTION_USB_PERMISSION).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                manager.requestPermission(device, intent)
            }
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), REQUEST_BLUETOOTH); return
        }
        val device = bluetoothDevices.getOrNull(deviceSpinner.selectedItemPosition) ?: run {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)); toast("Сопрягите Bluetooth CAT и вернитесь сюда"); return
        }
        startConnection(device.address)
    }

    private fun startConnection(device: UsbDevice) {
        saveCatSettings()
        val intent = connectionIntent().putExtra(CatRadioService.EXTRA_USB_DEVICE_ID, device.deviceId)
        startService(intent)
    }

    private fun startConnection(address: String) {
        saveCatSettings()
        startService(connectionIntent().putExtra(CatRadioService.EXTRA_BT_ADDRESS, address))
    }

    private fun connectionIntent() = Intent(this, CatRadioService::class.java).setAction(CatRadioService.ACTION_CONNECT)
        .putExtra(CatRadioService.EXTRA_RIG_PROFILE, radioProfiles.getOrNull(familySpinner.selectedItemPosition)?.fileName ?: "Kenwood.ini")
        .putExtra(CatRadioService.EXTRA_BAUD, baudSpinner.selectedItem.toString().toIntOrNull() ?: 9600)
        .putExtra(CatRadioService.EXTRA_DATA_BITS, dataBitsSpinner.selectedItem.toString().toIntOrNull() ?: 8)
        .putExtra(CatRadioService.EXTRA_PARITY, paritySpinner.selectedItemPosition)
        .putExtra(CatRadioService.EXTRA_STOP_BITS, stopBitsSpinner.selectedItem.toString().toIntOrNull() ?: 1)
        .putExtra(CatRadioService.EXTRA_PTT_METHOD, pttMethodSpinner.selectedItemPosition)

    private fun sendService(action: String, configure: Intent.() -> Unit = {}) {
        val intent = Intent(this, CatRadioService::class.java).setAction(action).apply(configure)
        startService(intent)
    }

    private fun installModeSpinnerTracking() {
        lastModeSpinnerValue = modeSpinner.selectedItem?.toString().orEmpty()
        modeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = parent?.getItemAtPosition(position)?.toString().orEmpty()
                if (suppressModeSpinnerListener) {
                    lastModeSpinnerValue = selected
                    return
                }
                if (selected != lastModeSpinnerValue) modeSelectionDirty = true
                lastModeSpinnerValue = selected
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }
    }

    private fun modeMatches(requested: String, actual: String): Boolean = when (requested.uppercase(Locale.US)) {
        "DATA" -> actual in setOf("DATA", "USB", "RTTY")
        "CW-R" -> actual in setOf("CW-R", "CW")
        "RTTY" -> actual in setOf("RTTY", "DATA")
        else -> requested.equals(actual, ignoreCase = true)
    }

    private fun renderStatus(message: String, connected: Boolean, transmitting: Boolean, canPtt: Boolean, hz: Long, currentMode: String) {
        if (!::status.isInitialized) return
        pttAvailable = canPtt
        pttButton.isEnabled = canPtt
        status.text = buildString {
            append(if (connected) "●  " else "○  "); append(message)
            if (hz > 0) append("\nЧастота: ${String.format(Locale.US, "%.6f", hz / 1_000_000.0)} МГц")
            if (currentMode.isNotBlank()) append(" · Режим: $currentMode")
        }
        status.setTextColor(if (transmitting) Color.rgb(204, 44, 56) else if (connected) TEAL else secondary)
        if (hz > 0 && !frequency.hasFocus()) frequency.setText(String.format(Locale.US, "%.6f", hz / 1_000_000.0))
        val pos = (0 until modeSpinner.adapter.count).firstOrNull { modeSpinner.getItemAtPosition(it).toString() == currentMode }
        val requestedMode = pendingModeRequest
        val actualMode = currentMode.uppercase(Locale.US)
        val requestConfirmed = requestedMode != null && modeMatches(requestedMode, actualMode)
        val requestFailed = requestedMode != null && message.startsWith("Не удалось установить режим")
        val requestTimedOut = requestedMode != null && !requestConfirmed && !requestFailed &&
            android.os.SystemClock.elapsedRealtime() - pendingModeRequestAt >= MODE_REQUEST_TIMEOUT_MS
        if (requestConfirmed || requestFailed || requestTimedOut) {
            if (requestFailed || requestTimedOut) {
                val attempted = pendingModeRequest
                Toast.makeText(this, if (requestFailed) message else "Трансивер не подтвердил режим $attempted; сейчас $currentMode", Toast.LENGTH_LONG).show()
            }
            pendingModeRequest = null
            modeSelectionDirty = false
        }
        if (pendingModeRequest != null) {
            status.text = "●  Ожидаю подтверждение режима $pendingModeRequest…\nРадио сообщает: $currentMode"
        }
        if (pos != null && !modeSelectionDirty && pendingModeRequest == null && modeSpinner.selectedItemPosition != pos) {
            suppressModeSpinnerListener = true
            modeSpinner.setSelection(pos, false)
            lastModeSpinnerValue = modeSpinner.getItemAtPosition(pos).toString()
            modeSpinner.post { suppressModeSpinnerListener = false }
        }
        pttButton.text = if (transmitting) "Передача · отпустите для приёма" else "Удерживайте для передачи (PTT)"
    }

    private fun card(parent: LinearLayout, title: String): LinearLayout {
        val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(15), dp(13), dp(15), dp(15)); background = rounded(cardColor, 16) }
        card.addView(TextView(this).apply { text = title; textSize = 17f; setTextColor(primary); setTypeface(null, Typeface.BOLD); setPadding(0, 0, 0, dp(5)) })
        parent.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        return card
    }

    private fun label(parent: LinearLayout, text: String) { parent.addView(labelView(parent, text)) }
    private fun labelView(parent: LinearLayout, text: String) = TextView(this).apply {
        this.text = text; textSize = 13f; setTextColor(secondary); setPadding(dp(1), dp(7), 0, dp(4))
    }
    private fun spinner(parent: LinearLayout, values: List<String>): Spinner {
        val value = Spinner(this).also { setSpinnerItems(it, values) }
        parent.addView(value, LinearLayout.LayoutParams(-1, dp(48)))
        return value
    }
    private fun setSpinnerItems(spinner: Spinner, values: List<String>) {
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    }
    private fun editField(value: String) = EditText(this).apply {
        setText(value); textSize = 15f; setTextColor(primary); setHintTextColor(secondary); setPadding(dp(12), 0, dp(12), 0); setSingleLine(true)
        background = android.graphics.drawable.GradientDrawable().apply { setColor(cardColor); setStroke(dp(1), border); cornerRadius = dp(10).toFloat() }
    }
    private fun button(text: String, action: () -> Unit) = Button(this).apply { this.text = text; isAllCaps = false; textSize = 14f; setTextColor(Color.WHITE); backgroundTintList = android.content.res.ColorStateList.valueOf(if (text.contains("Отключить")) Color.rgb(85, 105, 117) else TEAL); setOnClickListener { action() } }
    private fun fullWidth() = LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) }
    private fun rounded(color: Int, radius: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(value: String) = Toast.makeText(this, value, Toast.LENGTH_LONG).show()

    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_BLUETOOTH) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) { refreshDevices(); connectClicked() }
            else toast("Bluetooth нужен для доступа к сопряжённым радиоустройствам")
        }
    }

    private class SimpleSelection(private val changed: (Int, Int) -> Unit) : android.widget.AdapterView.OnItemSelectedListener {
        override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { changed(position, id.toInt()) }
    }

    companion object {
        private const val MODE_REQUEST_TIMEOUT_MS = 4_000L
        private const val KEY_RADIO_PROFILE = "cat_radio_profile"
        private const val KEY_RADIO_PROFILE_FILE = "cat_radio_profile_file"
        private const val KEY_PTT_METHOD = "cat_ptt_method"
        private const val KEY_DATA_BITS = "cat_data_bits"
        private const val KEY_PARITY = "cat_parity"
        private const val KEY_STOP_BITS = "cat_stop_bits"
        private fun legacyFamilyFor(fileName: String?) = when {
            fileName == null -> 0
            fileName.startsWith("IC-", true) -> 2
            fileName.startsWith("FT-", true) || fileName.startsWith("FTX-", true) -> 1
            else -> 0
        }
        private const val NAVY = 0xFF091727.toInt()
        private const val TEAL = 0xFF087C78.toInt()
        private const val ACTION_USB_PERMISSION = "online.hamlog.mobile.cat.USB_PERMISSION"
        private const val REQUEST_BLUETOOTH = 8801
        private const val KEY_TRANSPORT = "cat_transport"
        private const val KEY_FAMILY = "cat_family"
        private const val KEY_BAUD_INDEX = "cat_baud_index"
        private const val KEY_BAUD_RATE = "cat_baud_rate"
        private const val KEY_CIV_ADDRESS = "cat_civ_address"
        private const val KEY_USB_VENDOR = "cat_usb_vendor"
        private const val KEY_USB_PRODUCT = "cat_usb_product"
        private const val KEY_BT_ADDRESS = "cat_bt_address"
        private val BAUD_RATES = listOf(300, 1200, 4800, 9600, 19200, 38400, 57600, 115200)
    }
}
