package online.hamlog.mobile

import android.app.Activity
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.util.concurrent.Executors

class AgentActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var authHelp: TextView
    private lateinit var identity: TextView
    private lateinit var ip: TextView
    private lateinit var serverAddress: TextView
    private lateinit var copyAddressButton: Button
    private lateinit var port: EditText
    private lateinit var senderIp: EditText
    private lateinit var forwardEnabled: CheckBox
    private lateinit var forwardHost: EditText
    private lateinit var forwardPort: EditText
    private lateinit var authButton: Button
    private lateinit var startButton: Button
    private lateinit var log: TextView
    private lateinit var outboxButton: Button
    private var notificationsAsked = false
    private val executor = Executors.newSingleThreadExecutor()
    private val darkMode get() = getSharedPreferences(MainActivity.DISPLAY_PREFS, MODE_PRIVATE)
        .getBoolean(MainActivity.DARK_THEME_KEY, false)
    private val screenColor get() = if (darkMode) Color.rgb(12, 20, 26) else BG
    private val surfaceColor get() = if (darkMode) Color.rgb(25, 39, 47) else Color.WHITE
    private val primaryTextColor get() = if (darkMode) Color.rgb(235, 243, 247) else NAVY
    private val bodyTextColor get() = if (darkMode) Color.rgb(218, 230, 236) else TEXT
    private val mutedTextColor get() = if (darkMode) Color.rgb(165, 184, 196) else MUTED
    private val borderColor get() = if (darkMode) Color.rgb(65, 86, 97) else Color.rgb(205, 216, 223)
    private val updates = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refresh()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility = if (darkMode) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            window.statusBarColor = NAVY
        }
        if (Build.VERSION.SDK_INT in 26..34) {
            window.navigationBarColor = if (darkMode) screenColor else Color.WHITE
            window.decorView.systemUiVisibility = if (darkMode) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else if (Build.VERSION.SDK_INT < 26) {
            window.navigationBarColor = NAVY
        }
        val scroll = ScrollView(this).apply { isFocusableInTouchMode = true; setBackgroundColor(screenColor) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)); setBackgroundColor(screenColor) }
        scroll.addView(root)

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, 0, 0, dp(14)) }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 38f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = rounded(NAVY, 14); contentDescription = "Назад"; isFocusable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { rightMargin = dp(12) })
        header.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@AgentActivity).apply { text = "HAMLOG Agent"; textSize = 24f; setTextColor(primaryTextColor); setTypeface(null, Typeface.BOLD) })
            addView(TextView(this@AgentActivity).apply { text = "WSJT-X на компьютере → телефон → HAMLOG"; textSize = 13f; setTextColor(mutedTextColor) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)

        root.addView(TextView(this).apply {
            text = "HAMLOG Agent нужен, только если WSJT-X работает на отдельном компьютере. Он принимает из WSJT-X уже записанные QSO и отправляет их в ваш журнал HAMLOG.\n\nAgent не запускает WSJT-X, не декодирует FT8 и не управляет трансивером через CAT/PTT/CW."
            textSize = 14f; setTextColor(bodyTextColor); setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(4), dp(2), dp(4), dp(16))
        })

        val useHelpCard = card()
        useHelpCard.addView(sectionTitle("Какой режим вам нужен"))
        useHelpCard.addView(TextView(this).apply {
            text = "Есть компьютер с WSJT-X: подключите компьютер и телефон к одной Wi‑Fi сети, авторизуйте HAMLOG и запустите приём ниже. На телефоне нужен интернет для проверки ключа и отправки QSO в журнал.\n\nРаботаете без компьютера: этот приёмник запускать не нужно. Откройте «Новая QSO» и внесите связь прямо в приложении. Если интернета нет, нажмите «Сохранить на телефоне и отправить позже»: запись попадёт в зашифрованную очередь на этом устройстве. Когда сеть появится, откройте очередь и отправьте QSO вручную. Автоматическая отправка в фоне не включена.\n\nВ поле с компьютером надёжнее подключить оба устройства к одной сети портативного Wi‑Fi роутера. Режим, когда точку доступа раздаёт сам телефон, пока не проверен."
            textSize = 13f; setTextColor(bodyTextColor); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(8), 0, 0)
        })
        root.addView(useHelpCard)

        val stateCard = card()
        identity = TextView(this).apply { textSize = 16f; setTextColor(primaryTextColor); setTypeface(null, Typeface.BOLD) }
        status = TextView(this).apply { textSize = 14f; setTextColor(mutedTextColor); setPadding(0, dp(8), 0, dp(4)) }
        stateCard.addView(identity); stateCard.addView(status)
        authHelp = TextView(this).apply { textSize = 13f; setTextColor(mutedTextColor); setPadding(0, dp(4), 0, 0) }
        stateCard.addView(authHelp)
        authButton = button("Авторизовать HAMLOG") { handleAuthButton() }
        stateCard.addView(authButton, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(12) })
        val logoutButton = textButton("Отвязать ключ HAMLOG") { logout() }
        stateCard.addView(logoutButton, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(5) })
        root.addView(stateCard)

        val listenCard = card()
        listenCard.addView(sectionTitle("Приём завершённых QSO из WSJT-X"))
        listenCard.addView(TextView(this).apply {
            text = "Кнопка запускает фоновый UDP-приёмник на телефоне. WSJT-X отправляет QSO по локальной Wi‑Fi сети только после того, как вы нажали Log QSO на компьютере. Телефон передаёт эту запись в HAMLOG через интернет. Радиостанция напрямую к телефону не подключается."
            textSize = 13f; setTextColor(bodyTextColor); setLineSpacing(dp(2).toFloat(), 1f); setPadding(0, dp(7), 0, dp(4))
        })
        ip = TextView(this).apply { textSize = 15f; setTextColor(primaryTextColor); setPadding(0, dp(8), 0, dp(8)) }
        listenCard.addView(ip)
        listenCard.addView(TextView(this).apply {
            text = "Этот IP-адрес и порт задайте на компьютере в WSJT-X → Settings → Reporting → UDP Server. Телефон и компьютер должны быть в одной Wi‑Fi сети без изоляции устройств. Wi‑Fi нужен для передачи QSO между устройствами; интернет на телефоне — для связи с HAMLOG."
            textSize = 13f; setTextColor(mutedTextColor); setPadding(0, dp(2), 0, dp(2))
        })
        serverAddress = TextView(this).apply {
            textSize = 16f; setTextColor(primaryTextColor); typeface = Typeface.MONOSPACE
            setPadding(dp(12), dp(10), dp(12), dp(10)); background = rounded(surfaceColor, 12)
            setTextIsSelectable(true)
        }
        listenCard.addView(serverAddress, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        copyAddressButton = textButton("Скопировать адрес WSJT-X") {
            val address = wsjtAddress() ?: return@textButton
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("WSJT-X UDP Server", address))
            Toast.makeText(this, "Адрес $address скопирован", Toast.LENGTH_SHORT).show()
        }
        listenCard.addView(copyAddressButton, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(4) })
        val portRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        portRow.addView(TextView(this).apply { text = "Порт приёма на телефоне · обычно менять не нужно"; textSize = 15f; setTextColor(primaryTextColor); setPadding(0, dp(8), 0, dp(4)) })
        port = EditText(this).apply {
            setText(AgentState.prefs(this@AgentActivity).getInt("udp_port", AgentService.DEFAULT_PORT).toString())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true); setPadding(dp(12), 0, dp(12), 0); setTextColor(primaryTextColor); setHintTextColor(mutedTextColor); background = inputOutline()
            setOnFocusChangeListener { _, focused -> background = inputOutline(if (focused) BLUE else borderColor) }
        }
        port.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = updateServerAddress()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        portRow.addView(port, LinearLayout.LayoutParams(-1, dp(50)))
        portRow.addView(TextView(this).apply {
            text = "Порт уже включён в адрес выше. В WSJT-X вставьте весь адрес целиком: IP:порт."
            textSize = 12f; setTextColor(mutedTextColor); setPadding(0, dp(4), 0, 0)
        })
        listenCard.addView(portRow)
        senderIp = EditText(this).apply {
            hint = "IPv4 компьютера WSJT-X (необязательно)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true); setText(AgentState.prefs(this@AgentActivity).getString("wsjt_sender_ip", ""))
            setPadding(dp(12), 0, dp(12), 0); setTextColor(primaryTextColor); setHintTextColor(mutedTextColor); background = inputOutline()
            setOnFocusChangeListener { _, focused -> background = inputOutline(if (focused) BLUE else borderColor) }
        }
        listenCard.addView(senderIp, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(8) })
        listenCard.addView(TextView(this).apply {
            text = "Без IP приложение закрепит первый WSJT-X heartbeat в этой Wi‑Fi сети. Протокол UDP не подписывает пакеты; для защиты укажите IP доверенного компьютера."
            textSize = 12f; setTextColor(mutedTextColor); setPadding(0, dp(4), 0, 0)
        })
        startButton = button("Начать приём QSO из WSJT-X") { toggleListener() }
        listenCard.addView(startButton, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(14) })
        root.addView(listenCard)

        val forwardingCard = card()
        val forwardingTitle = sectionTitle("Дополнительно · пересылка UDP-пакетов")
        forwardingTitle.setPadding(0, 0, 0, dp(4))
        forwardingTitle.setOnClickListener {
            val details = forwardingTitle.getTag() as? View ?: return@setOnClickListener
            val show = details.visibility != View.VISIBLE
            details.visibility = if (show) View.VISIBLE else View.GONE
            forwardingTitle.text = if (show) "Дополнительно · пересылка UDP-пакетов ▲" else "Дополнительно · пересылка UDP-пакетов ▼"
        }
        forwardingCard.addView(forwardingTitle)
        val forwardingDetails = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        forwardEnabled = CheckBox(this).apply {
            text = "Пересылать UDP пакеты WSJT-X"
            textSize = 14f; setTextColor(primaryTextColor)
            isChecked = AgentState.prefs(this@AgentActivity).getBoolean("forward_enabled", false)
            setOnCheckedChangeListener { _, checked ->
                forwardHost.isEnabled = checked
                forwardPort.isEnabled = checked
            }
        }
        forwardingDetails.addView(forwardEnabled)
        forwardingDetails.addView(TextView(this).apply {
            text = "Не нужен для обычной работы Agent. Включайте только если другая программа на ПК отдельно принимает копию пакетов; 3373 — её порт, а не порт телефона."
            textSize = 13f; setTextColor(mutedTextColor)
        })
        val forwardRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        forwardHost = EditText(this).apply {
            hint = "IP компьютера"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_TEXT
            setText(AgentState.prefs(this@AgentActivity).getString("forward_host", ""))
            setPadding(dp(12), 0, dp(12), 0); setTextColor(primaryTextColor); setHintTextColor(mutedTextColor); background = inputOutline()
            setOnFocusChangeListener { _, focused -> background = inputOutline(if (focused) BLUE else borderColor) }
            isEnabled = forwardEnabled.isChecked
        }
        forwardRow.addView(forwardHost, LinearLayout.LayoutParams(-1, dp(50)))
        forwardPort = EditText(this).apply {
            hint = "Порт"; setSingleLine(true); inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(AgentState.prefs(this@AgentActivity).getInt("forward_port", 3373).toString())
            setPadding(dp(12), 0, dp(12), 0); setTextColor(primaryTextColor); setHintTextColor(mutedTextColor); background = inputOutline()
            setOnFocusChangeListener { _, focused -> background = inputOutline(if (focused) BLUE else borderColor) }
            isEnabled = forwardEnabled.isChecked
        }
        forwardRow.addView(forwardPort, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        forwardingDetails.addView(forwardRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        forwardingTitle.text = "Дополнительно · пересылка UDP-пакетов ▼"
        forwardingTitle.setTag(forwardingDetails)
        forwardingCard.addView(forwardingDetails)
        root.addView(forwardingCard)

        val guide = card()
        guide.addView(sectionTitle("Настройка WSJT-X на компьютере"))
        guide.addView(TextView(this).apply {
            text = "Настройка для WSJT-X на компьютере:\n1. Подключите телефон и компьютер к одной Wi‑Fi сети.\n2. В WSJT-X откройте Settings → Reporting.\n3. В поле UDP Server вставьте IP и порт телефона, показанные выше.\n4. Авторизуйте HAMLOG и включите приём этой кнопкой.\n5. После завершённой связи нажмите Log QSO в WSJT-X. Agent передаст сохранённую запись в журнал; результат появится в статусе ниже.\n\nЕсли вы работаете без компьютера, вернитесь в приложение и откройте «Новая QSO» — запускать Agent не нужно. Гостевая сеть с изоляцией устройств не пропустит UDP-пакеты. Если связи с компьютером нет, проверьте, что оба устройства в одной сети и что роутер не изолирует клиентов."
            textSize = 14f; setTextColor(bodyTextColor); setLineSpacing(dp(3).toFloat(), 1f); setPadding(0, dp(8), 0, dp(4))
        })
        root.addView(guide)

        val logCard = card()
        logCard.addView(sectionTitle("Последние связи и статус передачи"))
        log = TextView(this).apply { textSize = 14f; setTextColor(bodyTextColor); setPadding(0, dp(8), 0, 0) }
        logCard.addView(log)
        outboxButton = textButton("") { startActivity(Intent(this, QsoEntryActivity::class.java)) }
        logCard.addView(outboxButton, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        root.addView(logCard)

        setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            scroll.requestApplyInsets()
        }
        scroll.requestFocus()
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(updates, IntentFilter(AgentState.ACTION_STATUS), Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(updates, IntentFilter(AgentState.ACTION_STATUS))
        refresh()
    }

    private fun authorize() {
        startActivity(Intent(this, MainActivity::class.java).setAction(MainActivity.ACTION_AGENT_AUTH)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    private fun handleAuthButton() {
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) { authorize(); return }
        authButton.isEnabled = false
        status.text = "Проверяем ключ в HAMLOG…"
        executor.execute {
            val result = runCatching { HamlogAgentApi.checkKey(key) }
            runOnUiThread {
                authButton.isEnabled = true
                result.onSuccess { callsign ->
                    AgentState.prefs(this).edit().putBoolean("authorized", true).putString("callsign", callsign)
                        .putString("status", "Ключ действителен").apply()
                    refresh()
                    Toast.makeText(this, "Ключ подтверждён для $callsign", Toast.LENGTH_LONG).show()
                }.onFailure { e ->
                    status.text = "Проверка не прошла: ${e.message ?: "нет ответа"}"
                    Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun toggleListener() {
        val running = AgentService.active
        if (running) {
            startService(Intent(this, AgentService::class.java).setAction(AgentService.ACTION_STOP))
        } else {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                if (!notificationsAsked) {
                    notificationsAsked = true
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
                    return
                }
            }
            val portValue = port.text.toString().toIntOrNull()
            if (portValue == null || portValue !in 1024..65535) { port.error = "Введите порт 1024–65535"; return }
            val forwardPortValue = forwardPort.text.toString().toIntOrNull()
            val forwardIpValue = forwardHost.text.toString().trim()
            val senderIpValue = senderIp.text.toString().trim()
            val route = AgentNetwork.wifiRoute(this)
            if (route == null) { Toast.makeText(this, "Для WSJT-X подключите телефон и компьютер к одной Wi‑Fi сети", Toast.LENGTH_LONG).show(); return }
            if (senderIpValue.isNotBlank()) {
                val senderAddress = AgentNetwork.parseIpv4(senderIpValue)
                if (senderAddress == null || !AgentNetwork.isUsableHost(senderAddress, route)) {
                    senderIp.error = "Введите IPv4 адрес компьютера в этой Wi‑Fi сети"; return
                }
            }
            if (forwardEnabled.isChecked && (forwardPortValue == null || forwardPortValue !in 1024..65535)) {
                forwardPort.error = "Введите порт 1024–65535"; return
            }
            if (forwardEnabled.isChecked && forwardIpValue.isBlank()) { forwardHost.error = "Введите IP компьютера"; return }
            if (forwardEnabled.isChecked) {
                val forwardAddress = AgentNetwork.parseIpv4(forwardIpValue)
                if (forwardAddress == null || !AgentNetwork.isUsableHost(forwardAddress, route)) {
                    forwardHost.error = "Введите IPv4 адрес компьютера в этой Wi‑Fi сети"; return
                }
            }
            AgentState.prefs(this).edit().putInt("udp_port", portValue)
                .putString("wsjt_sender_ip", senderIpValue)
                .putBoolean("forward_enabled", forwardEnabled.isChecked)
                .putString("forward_host", forwardIpValue)
                .putInt("forward_port", forwardPortValue ?: 3373).apply()
            if (AgentKeyStore.read(this).isNullOrBlank()) { Toast.makeText(this, "Сначала авторизуйте HAMLOG", Toast.LENGTH_LONG).show(); return }
            try {
                val intent = Intent(this, AgentService::class.java).setAction(AgentService.ACTION_START)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
            } catch (e: Exception) { Toast.makeText(this, "Не удалось запустить приём: ${e.message}", Toast.LENGTH_LONG).show() }
        }
        refresh()
    }

    private fun logout() {
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) { Toast.makeText(this, "Ключ не сохранён", Toast.LENGTH_SHORT).show(); return }
        startService(Intent(this, AgentService::class.java).setAction(AgentService.ACTION_STOP))
        executor.execute {
            val result = runCatching { HamlogAgentApi.logout(key); null }.getOrElse { it.message ?: "Не удалось отвязать ключ" }
            runOnUiThread {
                if (result == null) {
                    AgentKeyStore.clear(this)
                    AgentState.prefs(this).edit().remove("callsign").remove("authorized").apply()
                    Toast.makeText(this, "Ключ отвязан", Toast.LENGTH_SHORT).show()
                }
                else Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    private fun refresh() {
        if (!::status.isInitialized) return
        val prefs = AgentState.prefs(this)
        val key = AgentKeyStore.read(this)
        val savedRunning = prefs.getBoolean("running", false)
        val running = AgentService.active
        if (savedRunning && !running) {
            prefs.edit().putBoolean("running", false)
                .putString("status", "Служба остановлена · запустите приём заново").apply()
        }
        val callsign = prefs.getString("callsign", null)
        identity.text = if (key.isNullOrBlank()) "Ключ HAMLOG не подключён" else if (!callsign.isNullOrBlank()) "Аккаунт: $callsign" else "Ключ HAMLOG сохранён"
        authHelp.text = if (key.isNullOrBlank()) "Нажмите «Авторизовать HAMLOG», войдите на сайте и подтвердите доступ для Agent."
            else "Ключ сохранён защищённо. Перед запуском можно проверить, что он ещё действителен."
        status.text = when {
            key.isNullOrBlank() -> "Сначала авторизуйте HAMLOG. После этого можно запустить приём QSO с компьютера."
            savedRunning && !running -> "Служба остановлена · запустите приём заново"
            else -> prefs.getString("status", "Готов к запуску")
        }
        authButton.text = if (key.isNullOrBlank()) "Авторизовать HAMLOG" else "Проверить ключ HAMLOG"
        startButton.isEnabled = !key.isNullOrBlank() || running
        startButton.text = when {
            running -> "Остановить приём QSO"
            key.isNullOrBlank() -> "Сначала авторизуйте HAMLOG"
            else -> "Начать приём QSO из WSJT-X"
        }
        startButton.alpha = if (startButton.isEnabled) 1f else 0.48f
        ip.text = "IP телефона в Wi‑Fi: ${wifiIp() ?: "не подключён к Wi‑Fi"}"
        updateServerAddress()
        val waiting = runCatching { QsoOutbox.list(this).size }.getOrDefault(0)
        outboxButton.visibility = if (waiting > 0) View.VISIBLE else View.GONE
        outboxButton.text = "Не отправлено: $waiting · открыть очередь"
        val entries = runCatching { JSONArray(prefs.getString("log", "[]")) }.getOrDefault(JSONArray())
        log.text = if (entries.length() == 0) "После первого завершённого QSO здесь появится результат передачи." else (0 until entries.length()).joinToString("\n") { i ->
            val item = entries.getJSONObject(i)
            "${item.optString("time")}  ${item.optString("call")}  ${item.optString("band")} ${item.optString("mode")}  ${item.optString("status")}"
        }
    }

    private fun wsjtAddress(): String? {
        val host = wifiIp() ?: return null
        val portNumber = port.text.toString().toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
        return "$host:$portNumber"
    }

    private fun updateServerAddress() {
        if (!::serverAddress.isInitialized) return
        val address = wsjtAddress()
        serverAddress.text = address ?: "Адрес появится при подключении к Wi‑Fi"
        if (::copyAddressButton.isInitialized) copyAddressButton.isEnabled = address != null
    }

    private fun wifiIp(): String? = AgentNetwork.wifiRoute(this)?.address?.hostAddress

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(18)); background = rounded(surfaceColor, 18)
        elevation = dp(2).toFloat(); layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) }
    }
    private fun sectionTitle(text: String) = TextView(this).apply { this.text = text; textSize = 18f; setTypeface(null, Typeface.BOLD); setTextColor(primaryTextColor) }
    private fun button(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 15f; setTextColor(Color.WHITE); background = rounded(BLUE, 14); setOnClickListener { action() }
    }
    private fun textButton(text: String, action: () -> Unit) = Button(this).apply {
        this.text = text; textSize = 14f; setTextColor(primaryTextColor); background = rounded(if (darkMode) Color.rgb(39, 57, 67) else Color.rgb(239, 244, 248), 14); setOnClickListener { action() }
    }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun inputOutline(strokeColor: Int = borderColor) = GradientDrawable().apply {
        setColor(surfaceColor); cornerRadius = dp(12).toFloat(); setStroke(dp(1), strokeColor)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    override fun onResume() { super.onResume(); if (::status.isInitialized) refresh() }
    @Deprecated("Deprecated in Android")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == NOTIFICATION_REQUEST) {
            // The receiver works without notifications, so a refusal must not block it.
            if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                Toast.makeText(this, "Уведомления выключены: состояние приёма будет видно только на этом экране", Toast.LENGTH_LONG).show()
            }
            if (!AgentService.active) toggleListener()
        }
    }
    override fun onDestroy() { runCatching { unregisterReceiver(updates) }; executor.shutdownNow(); super.onDestroy() }

    companion object {
        private const val NAVY = 0xFF091727.toInt()
        private const val BLUE = 0xFF1675A8.toInt()
        private const val MUTED = 0xFF667789.toInt()
        private const val TEXT = 0xFF27384A.toInt()
        private const val BG = 0xFFF2F6F9.toInt()
        private const val NOTIFICATION_REQUEST = 7101
    }
}
