package online.hamlog.mobile

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.content.Context
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.widget.AdapterView
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors

class QsoEntryActivity : Activity() {
    private val executor = Executors.newSingleThreadExecutor()
    private var qsoDate = LocalDate.now()
    private var startTime = LocalTime.now().withSecond(0).withNano(0)
    private var endTime = startTime
    private lateinit var callsign: EditText
    private lateinit var frequency: EditText
    private lateinit var grid: EditText
    private lateinit var reportSent: EditText
    private lateinit var reportReceived: EditText
    private lateinit var comments: EditText
    private lateinit var mode: Spinner
    private lateinit var stationCallSelector: Spinner
    private lateinit var dateButton: Button
    private lateinit var startButton: Button
    private lateinit var endButton: Button
    private lateinit var submitButton: Button
    private lateinit var queueButton: Button
    private lateinit var queueContainer: LinearLayout
    private lateinit var authButton: Button
    private lateinit var stationCallLabel: TextView
    private lateinit var stationCallHelp: TextView
    private lateinit var status: TextView
    private lateinit var catStatus: TextView
    private lateinit var zoomOutButton: TextView
    private lateinit var zoomInButton: TextView
    private var textZoomPercent = 100
    private val baseTextSizes = linkedMapOf<TextView, Float>()
    private val uploadingOutboxIds = mutableSetOf<String>()
    private var catReceiverRegistered = false
    private var catConnected = false
    private var catFrequencyHz = 0L
    private var catRadioMode = ""
    private var modeUserSelected = false
    private val catUpdates = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != CatRadioService.ACTION_STATUS) return
            applyCatState(
                intent.getBooleanExtra(CatRadioService.EXTRA_CONNECTED, false),
                intent.getLongExtra(CatRadioService.EXTRA_FREQUENCY, 0L),
                intent.getStringExtra(CatRadioService.EXTRA_MODE).orEmpty(),
                intent.getStringExtra(CatRadioService.EXTRA_STATUS).orEmpty(),
            )
        }
    }
    private val darkMode get() = getSharedPreferences(MainActivity.DISPLAY_PREFS, MODE_PRIVATE)
        .getBoolean(MainActivity.DARK_THEME_KEY, false)
    private val screenColor get() = if (darkMode) Color.rgb(12, 20, 26) else BACKGROUND
    private val surfaceColor get() = if (darkMode) Color.rgb(25, 39, 47) else Color.WHITE
    private val primaryTextColor get() = if (darkMode) Color.rgb(235, 243, 247) else NAVY
    private val bodyTextColor get() = if (darkMode) Color.rgb(218, 230, 236) else TEXT
    private val mutedTextColor get() = if (darkMode) Color.rgb(165, 184, 196) else MUTED
    private val borderColor get() = if (darkMode) Color.rgb(65, 86, 97) else Color.rgb(205, 216, 223)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        textZoomPercent = getSharedPreferences(MainActivity.DISPLAY_PREFS, MODE_PRIVATE)
            .getInt(MainActivity.TEXT_ZOOM_KEY, 100).coerceIn(MainActivity.MIN_TEXT_ZOOM, MainActivity.MAX_TEXT_ZOOM)
        restoreDraft()
        if (Build.VERSION.SDK_INT >= 35) {
            window.setDecorFitsSystemWindows(false)
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT
            window.decorView.systemUiVisibility = if (darkMode) 0 else View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        } else {
            window.statusBarColor = NAVY
            window.navigationBarColor = if (darkMode) screenColor else Color.WHITE
            window.decorView.systemUiVisibility = if (darkMode || Build.VERSION.SDK_INT < 26) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(screenColor)
            isFocusableInTouchMode = true
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(16), dp(8)); setBackgroundColor(NAVY)
        }
        val back = TextView(this).apply {
            text = "‹"; textSize = 36f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            contentDescription = "Назад"; isFocusable = true
            setOnClickListener { finish() }
        }
        header.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(TextView(this).apply {
            text = "Новое QSO"; textSize = 18f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        zoomOutButton = zoomControl("A−", "Уменьшить размер текста") { adjustTextZoom(-10) }
        zoomInButton = zoomControl("A+", "Увеличить размер текста") { adjustTextZoom(10) }
        header.addView(zoomOutButton, LinearLayout.LayoutParams(dp(44), dp(48)).apply { leftMargin = dp(4) })
        header.addView(zoomInButton, LinearLayout.LayoutParams(dp(44), dp(48)).apply { leftMargin = dp(4) })
        outer.addView(header)

        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(24)) }
        scroll.addView(content)
        outer.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val identityCard = card()
        identityCard.addView(label("Позывной и данные станции берутся из аккаунта HAMLOG автоматически."))
        authButton = actionButton("Подключить HAMLOG Agent") {
            startActivity(Intent(this, AgentActivity::class.java))
        }
        identityCard.addView(authButton, fullWidth().apply { topMargin = dp(10) })
        content.addView(identityCard)

        val contactCard = card()
        contactCard.addView(sectionTitle("Корреспондент"))
        callsign = field("Позывной *", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            .apply { setText(draftValue(KEY_DRAFT_CALL, "")) }
        contactCard.addView(callsign, fullWidth())
        grid = field("Локатор, например KO85", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
            .apply { setText(draftValue(KEY_DRAFT_GRID, "")) }
        contactCard.addView(grid, fullWidth().apply { topMargin = dp(8) })
        content.addView(contactCard)

        val radioCard = card()
        radioCard.addView(sectionTitle("Параметры связи"))
        val savedQso = getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE)
        val availableModes = listOf("FT8", "FT4", "SSB", "USB", "LSB", "CW", "FM", "AM", "RTTY", "PSK31", "JS8", "MSK144", "FST4")
        val hasUnfinishedDraft = listOf(KEY_DRAFT_CALL, KEY_DRAFT_GRID, KEY_DRAFT_COMMENTS)
            .any { !savedQso.getString(it, null).isNullOrBlank() }
        val catPrefs = getSharedPreferences(CatRadioService.PREFS, MODE_PRIVATE)
        val catModeDefault = if (catPrefs.getBoolean("connected", false)) catPrefs.getString("radio_mode", "").orEmpty().uppercase(Locale.US) else ""
        val defaultFrequency = catPrefs.getLong("frequency_hz", 0L).takeIf { it > 0L }
            ?: savedQso.getString(KEY_FREQUENCY, "")?.replace(',', '.')?.toDoubleOrNull()?.let { (it * 1_000_000).toLong() }
            ?: 0L
        val defaultSideband = when {
            catModeDefault == "USB" || catModeDefault == "LSB" -> catModeDefault
            catModeDefault == "CW-R" -> "CW"
            catModeDefault == "CW" -> "CW"
            catModeDefault == "FM" || catModeDefault == "AM" -> catModeDefault
            defaultFrequency in 1_800_000L..4_000_000L || defaultFrequency in 7_000_000L..7_300_000L -> "LSB"
            else -> "USB"
        }
        mode = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@QsoEntryActivity, android.R.layout.simple_spinner_item, availableModes) {
                private fun modeText(position: Int, dropdown: Boolean) = TextView(this@QsoEntryActivity).apply {
                    text = getItem(position).orEmpty()
                    textSize = 16f
                    setTextColor(bodyTextColor)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    minimumHeight = dp(48)
                    if (dropdown && darkMode) setBackgroundColor(surfaceColor)
                }
                override fun getView(position: Int, convertView: View?, parent: ViewGroup) = modeText(position, false)
                override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup) = modeText(position, true)
            }
            backgroundTintList = ColorStateList.valueOf(if (darkMode) mutedTextColor else borderColor)
            contentDescription = "Режим работы"
            val savedMode = if (hasUnfinishedDraft) savedQso.getString(KEY_DRAFT_MODE, null) else null
            setSelection(availableModes.indexOf(savedMode?.uppercase(Locale.US) ?: defaultSideband).coerceAtLeast(0))
        }
        radioCard.addView(label("Режим"))
        radioCard.addView(mode, fullWidth())
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) { modeUserSelected = true }
        }
        frequency = field("Частота, МГц * (например, 14,074)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        frequency.setText(draftValue(KEY_DRAFT_FREQUENCY, savedQso.getString(KEY_FREQUENCY, "")))
        radioCard.addView(frequency, fullWidth().apply { topMargin = dp(8) })
        catStatus = label("CAT не подключён. При подключении частота из трансивера подставится сюда автоматически.")
        radioCard.addView(catStatus, fullWidth().apply { topMargin = dp(5) })
        frequency.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && catConnected) applyCatState(true, catFrequencyHz, catRadioMode, "Подключено")
        }
        val reportRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        reportSent = field("RST передан", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
            .apply { setText(draftValue(KEY_DRAFT_RST_SENT, savedQso.getString(KEY_RST_SENT, "59"))) }
        reportReceived = field("RST принят", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
            .apply { setText(draftValue(KEY_DRAFT_RST_RECEIVED, savedQso.getString(KEY_RST_RECEIVED, "59"))) }
        reportRow.addView(reportSent, fullWidth())
        reportRow.addView(reportReceived, fullWidth().apply { topMargin = dp(8) })
        radioCard.addView(reportRow, fullWidth().apply { topMargin = dp(8) })
        content.addView(radioCard)

        val timeCard = card()
        timeCard.addView(sectionTitle("Дата и время на телефоне"))
        timeCard.addView(label("Указывайте местное время начала и окончания связи."))
        dateButton = actionButton("") { chooseDate() }
        timeCard.addView(dateButton, fullWidth().apply { topMargin = dp(8) })
        val timeRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        startButton = actionButton("") { chooseTime(true) }
        endButton = actionButton("") { chooseTime(false) }
        timeRow.addView(startButton, fullWidth())
        timeRow.addView(endButton, fullWidth().apply { topMargin = dp(8) })
        timeCard.addView(timeRow, fullWidth().apply { topMargin = dp(6) })
        content.addView(timeCard)

        val stationCard = card()
        stationCard.addView(sectionTitle("Моя станция"))
        val savedCall = stationCallsign()
        stationCallLabel = TextView(this).apply {
            text = "Позывной станции для этой связи"
            textSize = 14f; setTextColor(mutedTextColor); setTypeface(null, Typeface.BOLD)
        }
        stationCard.addView(stationCallLabel)
        stationCallSelector = Spinner(this).apply {
            val options = stationCallOptions().ifEmpty { listOf("Сначала войдите в HAMLOG") }
            adapter = ArrayAdapter(this@QsoEntryActivity, android.R.layout.simple_spinner_item, options).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            minimumHeight = dp(52)
            val savedChoice = draftValue(KEY_DRAFT_STATION_CALL, savedCall)
            val selectedIndex = options.indexOf(savedChoice).takeIf { it >= 0 } ?: options.indexOf(savedCall).coerceAtLeast(0)
            if (options.isNotEmpty()) setSelection(selectedIndex)
            contentDescription = "Выбрать позывной станции для новой QSO"
        }
        stationCard.addView(stationCallSelector, fullWidth())
        stationCard.addView(label("Список берётся из HAMLOG. Если нужного позывного нет, добавьте его — он должен быть разрешён для вашего аккаунта или команды."))
        stationCallHelp = label("Войдите в HAMLOG, чтобы приложение запомнило вашу станцию.")
        stationCallHelp.visibility = if (savedCall.isBlank()) View.VISIBLE else View.GONE
        stationCard.addView(stationCallHelp)
        comments = field("Заметка (необязательно)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 2; maxLines = 4; gravity = Gravity.TOP or Gravity.START; setText(draftValue(KEY_DRAFT_COMMENTS, ""))
        }
        stationCard.addView(comments, fullWidth().apply { topMargin = dp(8) })
        content.addView(stationCard)

        status = TextView(this).apply {
            textSize = 14f; setTextColor(mutedTextColor); setPadding(dp(4), dp(10), dp(4), dp(4))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        content.addView(status)
        submitButton = actionButton("Записать QSO в HAMLOG") { submit() }
        content.addView(submitButton, fullWidth().apply { topMargin = dp(4) })
        queueButton = actionButton("Сохранить на телефоне и отправить позже") { saveToOutbox() }
        content.addView(queueButton, fullWidth().apply { topMargin = dp(8) })
        content.addView(label("Для работы в поле без интернета: сохраните завершённую связь в зашифрованную очередь. Когда интернет появится, откройте эту форму и отправьте записи вручную. При неопределённом ответе сервера сначала проверьте журнал HAMLOG, чтобы не создать дубль."), fullWidth().apply { topMargin = dp(4) })
        val outboxCard = card()
        outboxCard.addView(sectionTitle("Очередь отправки"))
        outboxCard.addView(label("Записи хранятся только на этом телефоне и не теряются при закрытии приложения."))
        queueContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outboxCard.addView(queueContainer, fullWidth())
        content.addView(outboxCard, fullWidth().apply { topMargin = dp(12) })
        setContentView(outer)
        if (Build.VERSION.SDK_INT >= 35) {
            outer.setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            outer.requestApplyInsets()
        }
        outer.requestFocus()
        collectBaseTextSizes(outer)
        applyTextZoom()
        refreshZoomButtons()
        addDraftListeners()
        updateTimeLabels()
        refreshAuthorization()
        refreshOutbox()
    }

    private fun addDraftListeners() {
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = saveDraft()
        }
        listOf(callsign, frequency, grid, reportSent, reportReceived, comments).forEach {
            it.addTextChangedListener(watcher)
        }
        mode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = saveDraft()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        stationCallSelector.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = parent?.getItemAtPosition(position)?.toString().orEmpty()
                if (selected == ADD_STATION_CALL_OPTION) {
                    val previousCall = selectedStationCall()
                    val previousIndex = stationCallOptions().indexOf(previousCall).coerceAtLeast(0)
                    stationCallSelector.setSelection(previousIndex)
                    showAddStationCallDialog()
                    return
                }
                if (HamlogSessionProfile.validCallsign(selected) == null) return
                saveDraft()
                refreshAuthorization()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun restoreDraft() {
        val draft = getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE)
        val hasUnfinishedContact = listOf(KEY_DRAFT_CALL, KEY_DRAFT_GRID, KEY_DRAFT_COMMENTS)
            .any { !draft.getString(it, null).isNullOrBlank() }
        if (!hasUnfinishedContact) {
            // Do not carry yesterday's timestamp into an empty "New QSO" form.
            val now = LocalDateTime.now().withSecond(0).withNano(0)
            qsoDate = now.toLocalDate()
            startTime = now.toLocalTime()
            endTime = startTime
            return
        }
        qsoDate = runCatching { LocalDate.parse(draft.getString(KEY_DRAFT_DATE, null)) }.getOrNull() ?: qsoDate
        startTime = runCatching { LocalTime.parse(draft.getString(KEY_DRAFT_START, null)) }.getOrNull() ?: startTime
        endTime = runCatching { LocalTime.parse(draft.getString(KEY_DRAFT_END, null)) }.getOrNull() ?: startTime
    }

    private fun draftValue(key: String, default: String?) =
        getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE).getString(key, null) ?: default.orEmpty()

    private fun saveDraft() {
        if (!::callsign.isInitialized || !::mode.isInitialized || !::comments.isInitialized) return
        getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_DRAFT_CALL, callsign.text.toString())
            .putString(KEY_DRAFT_GRID, grid.text.toString())
            .putString(KEY_DRAFT_FREQUENCY, frequency.text.toString())
            .putString(KEY_DRAFT_RST_SENT, reportSent.text.toString())
            .putString(KEY_DRAFT_RST_RECEIVED, reportReceived.text.toString())
            .putString(KEY_DRAFT_COMMENTS, comments.text.toString())
            .putString(KEY_DRAFT_MODE, mode.selectedItem?.toString() ?: "FT8")
            .putString(KEY_DRAFT_STATION_CALL, selectedStationCall())
            .putString(KEY_DRAFT_DATE, qsoDate.toString())
            .putString(KEY_DRAFT_START, startTime.toString())
            .putString(KEY_DRAFT_END, endTime.toString())
            .apply()
    }

    private fun chooseDate() {
        DatePickerDialog(this, { _, year, month, day ->
            qsoDate = LocalDate.of(year, month + 1, day)
            saveDraft()
            updateTimeLabels()
        }, qsoDate.year, qsoDate.monthValue - 1, qsoDate.dayOfMonth).show()
    }

    private fun chooseTime(isStart: Boolean) {
        val initial = if (isStart) startTime else endTime
        TimePickerDialog(this, { _, hour, minute ->
            if (isStart) startTime = LocalTime.of(hour, minute)
            else endTime = LocalTime.of(hour, minute)
            saveDraft()
            updateTimeLabels()
        }, initial.hour, initial.minute, true).show()
    }

    private fun updateTimeLabels() {
        dateButton.text = "Дата: ${qsoDate.format(DateTimeFormatter.ofPattern("dd.MM.yyyy", Locale("ru")))}"
        startButton.text = "Начало ${startTime.format(DateTimeFormatter.ofPattern("HH:mm"))}"
        endButton.text = "Окончание ${endTime.format(DateTimeFormatter.ofPattern("HH:mm"))}"
    }

    private fun refreshAuthorization() {
        val keyPresent = !AgentKeyStore.read(this).isNullOrBlank()
        val savedCall = selectedStationCall()
        if (::stationCallLabel.isInitialized) {
            stationCallHelp.visibility = if (savedCall.isBlank()) View.VISIBLE else View.GONE
        }
        authButton.visibility = if (keyPresent && savedCall.isNotBlank()) View.GONE else View.VISIBLE
        status.text = when {
            keyPresent && savedCall.isNotBlank() -> "Ключ HAMLOG подтверждён. Данные станции взяты из аккаунта; запуск приёмника WSJT-X не нужен."
            savedCall.isNotBlank() -> "Позывной взят из аккаунта. Подключите ключ HAMLOG для отправки QSO; компьютер не нужен."
            else -> "Для отправки нужен ключ HAMLOG. Войдите в аккаунт и подключите его в разделе «Ещё» → «HAMLOG Agent»."
        }
    }

    private fun submit() {
        val qso = buildQsoFromForm() ?: return
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) {
            status.text = "Сначала подключите ключ HAMLOG. Данные формы сохранены на экране."
            status.setTextColor(ERROR)
            authButton.visibility = View.VISIBLE
            return
        }
        submitButton.isEnabled = false
        submitButton.text = "Отправляю…"
        status.text = "Отправка QSO ${qso.call}…"
        status.setTextColor(mutedTextColor)
        executor.execute {
            val result = runCatching { HamlogAgentApi.reportAdif(key, qso.toAdif()) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                submitButton.isEnabled = true
                submitButton.text = "Записать QSO в HAMLOG"
                if (result.isSuccess) {
                    getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE).edit()
                        .putString(KEY_MODE, mode.selectedItem?.toString() ?: "FT8")
                        .putString(KEY_FREQUENCY, frequency.text.toString().trim())
                        .putString(KEY_RST_SENT, reportSent.text.toString().trim())
                        .putString(KEY_RST_RECEIVED, reportReceived.text.toString().trim())
                        .apply()
                    status.text = "QSO ${qso.call} передано в HAMLOG."
                    status.setTextColor(SUCCESS)
                    callsign.text.clear(); grid.text.clear(); comments.text.clear()
                    val now = LocalDateTime.now().withSecond(0).withNano(0)
                    qsoDate = now.toLocalDate(); startTime = now.toLocalTime(); endTime = startTime
                    saveDraft()
                    updateTimeLabels()
                } else {
                    saveDraft()
                    status.text = "QSO не подтверждено: ${result.exceptionOrNull()?.message ?: "ошибка сети"}. Черновик сохранён на телефоне. После восстановления интернета проверьте журнал и отправьте снова, если записи там нет."
                    status.setTextColor(ERROR)
                }
            }
        }
    }

    private fun buildQsoFromForm(): AgentQso? {
        val callValue = callsign.text.toString().trim()
        val myCallValue = selectedStationCall()
        if (callValue.isBlank()) { callsign.error = "Введите позывной"; callsign.requestFocus(); return null }
        if (myCallValue.isBlank()) {
            status.text = "Сначала войдите в HAMLOG и выберите позывной станции из аккаунта."
            status.setTextColor(ERROR)
            authButton.visibility = View.VISIBLE
            return null
        }
        return try {
            ManualQsoInput(
                call = callValue,
                mode = mode.selectedItem?.toString().orEmpty(),
                frequencyMhz = frequency.text.toString(),
                grid = grid.text.toString(),
                rstSent = reportSent.text.toString(),
                rstRcvd = reportReceived.text.toString(),
                dateTimeOn = LocalDateTime.of(qsoDate, startTime),
                dateTimeOff = LocalDateTime.of(if (endTime.isBefore(startTime)) qsoDate.plusDays(1) else qsoDate, endTime),
                myCall = myCallValue,
                myGrid = stationLocator(),
                comments = comments.text.toString(),
                operator = stationOperator()
            ).toAgentQso()
        } catch (e: IllegalArgumentException) {
            status.text = e.message ?: "Проверьте заполненные поля"
            status.setTextColor(ERROR)
            Toast.makeText(this, status.text, Toast.LENGTH_LONG).show()
            null
        }
    }

    private fun saveToOutbox() {
        val qso = buildQsoFromForm() ?: return
        runCatching { QsoOutbox.add(this, qso) }
            .onSuccess {
                resetQsoForm()
                status.text = "QSO ${it.call} сохранено на телефоне. Отправьте его из очереди, когда появится интернет."
                status.setTextColor(SUCCESS)
                refreshOutbox()
            }
            .onFailure {
                status.text = "Не удалось сохранить QSO: ${it.message ?: "ошибка хранилища"}"
                status.setTextColor(ERROR)
            }
    }

    private fun resetQsoForm() {
        getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_MODE, mode.selectedItem?.toString() ?: "FT8")
            .putString(KEY_FREQUENCY, frequency.text.toString().trim())
            .putString(KEY_RST_SENT, reportSent.text.toString().trim())
            .putString(KEY_RST_RECEIVED, reportReceived.text.toString().trim())
            .apply()
        callsign.text.clear(); grid.text.clear(); comments.text.clear()
        val now = LocalDateTime.now().withSecond(0).withNano(0)
        qsoDate = now.toLocalDate(); startTime = now.toLocalTime(); endTime = startTime
        saveDraft()
        updateTimeLabels()
    }

    private fun refreshOutbox() {
        if (!::queueContainer.isInitialized) return
        queueContainer.removeAllViews()
        val items = runCatching { QsoOutbox.list(this) }.getOrElse {
            queueContainer.addView(label("Не удалось прочитать зашифрованную очередь. Данные не удалены: ${it.message ?: "ошибка"}"))
            return
        }
        if (items.isEmpty()) {
            queueContainer.addView(label("Пока нет QSO, ожидающих отправки."))
            return
        }
        items.forEach { item ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(8), dp(10), dp(8)); background = fieldOutline() }
            val added = runCatching { java.time.Instant.parse(item.createdAt).atZone(java.time.ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")) }.getOrDefault("")
            row.addView(TextView(this).apply {
                text = "${item.call} • ${item.mode}\nМоя станция: ${item.myCall}\nСохранено: $added"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * textZoomPercent / 100f); setTextColor(bodyTextColor); setPadding(0, 0, 0, dp(6))
            })
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val send = actionButton("Отправить") { confirmOutboxUpload(item) }.apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textZoomPercent / 100f) }
                .apply { isEnabled = item.id !in uploadingOutboxIds }
            val remove = actionButton("Удалить") { confirmOutboxRemoval(item) }.apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f * textZoomPercent / 100f)
                background = rounded(if (darkMode) 0xFF5A3030.toInt() else 0xFF9E3030.toInt(), 12)
            }
            actions.addView(send, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
            actions.addView(remove, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(6) })
            row.addView(actions)
            queueContainer.addView(row, fullWidth().apply { bottomMargin = dp(8) })
        }
    }

    private fun confirmOutboxUpload(item: QueuedQso) {
        val key = AgentKeyStore.read(this)
        if (key.isNullOrBlank()) {
            status.text = "Чтобы отправить очередь, сначала подключите ключ HAMLOG. Сохранённые записи останутся на телефоне."
            status.setTextColor(ERROR); authButton.visibility = View.VISIBLE
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Отправить QSO ${item.call}?")
            .setMessage("Если связь оборвётся во время отправки, HAMLOG мог уже принять запись. При ошибке проверьте журнал сайта, прежде чем повторять отправку.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Отправить") { _, _ ->
                if (!uploadingOutboxIds.add(item.id)) return@setPositiveButton
                refreshOutbox()
                status.text = "Отправляю ${item.call}…"; status.setTextColor(mutedTextColor)
                executor.execute {
                    val result = runCatching { HamlogAgentApi.reportAdif(key, item.adif) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        if (result.isSuccess) {
                            val removed = runCatching { QsoOutbox.remove(this, item.id) }.isSuccess
                            status.text = if (removed) "QSO ${item.call} принято HAMLOG." else "HAMLOG подтвердил QSO, но очередь не обновилась. Не отправляйте эту запись снова; проверьте журнал и очередь."
                            status.setTextColor(if (removed) SUCCESS else ERROR)
                        } else {
                            status.text = "Ответ HAMLOG не подтверждён. Проверьте журнал: QSO могло уже загрузиться. Запись оставлена в очереди."
                            status.setTextColor(ERROR)
                        }
                        uploadingOutboxIds.remove(item.id)
                        refreshOutbox()
                    }
                }
            }.show()
    }

    private fun confirmOutboxRemoval(item: QueuedQso) {
        AlertDialog.Builder(this)
            .setTitle("Удалить QSO ${item.call} из очереди?")
            .setMessage("Удаление отменить нельзя. Если запись уже отправляли, сначала проверьте журнал HAMLOG.")
            .setNegativeButton("Оставить", null)
            .setPositiveButton("Удалить") { _, _ ->
                runCatching { QsoOutbox.remove(this, item.id) }
                    .onSuccess { refreshOutbox(); status.text = "QSO удалено из очереди."; status.setTextColor(mutedTextColor) }
                    .onFailure { status.text = "Не удалось удалить запись: ${it.message ?: "ошибка"}"; status.setTextColor(ERROR) }
            }.show()
    }

    private fun field(hintText: String, type: Int) = EditText(this).apply {
        hint = hintText; inputType = type; textSize = 16f; setTextColor(bodyTextColor); setHintTextColor(mutedTextColor)
        setSingleLine(type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0)
        minHeight = dp(52); setPadding(dp(14), dp(10), dp(14), dp(10)); background = fieldOutline()
        setOnFocusChangeListener { _, focused -> background = fieldOutline(if (focused) TEAL_DARK else borderColor) }
    }

    private fun stationCallsign(): String {
        val agentCall = if (!AgentKeyStore.read(this).isNullOrBlank())
            HamlogSessionProfile.validCallsign(AgentState.prefs(this).getString("callsign", "").orEmpty()).orEmpty() else ""
        val accountCall = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
            .getString(HamlogSessionProfile.STATION_CALLSIGN, "").orEmpty()
        val validAccountCall = HamlogSessionProfile.validCallsign(accountCall).orEmpty()
        return (agentCall.ifBlank { validAccountCall }).trim().uppercase(Locale.ROOT)
    }

    private fun stationCallOptions(): List<String> {
        val saved = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
            .getString(HamlogSessionProfile.STATION_CALLSIGNS, null)
        val profileCalls = runCatching {
            val array = org.json.JSONArray(saved ?: "[]")
            (0 until array.length()).mapNotNull { HamlogSessionProfile.validCallsign(array.optString(it)) }
        }.getOrDefault(emptyList())
        val customSaved = getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE)
            .getString(CUSTOM_STATION_CALLS, "[]")
        val customCalls = runCatching {
            val array = org.json.JSONArray(customSaved ?: "[]")
            (0 until array.length()).mapNotNull { HamlogSessionProfile.validCallsign(array.optString(it)) }
        }.getOrDefault(emptyList())
        val calls = (profileCalls + customCalls + stationCallsign() + draftValue(KEY_DRAFT_STATION_CALL, ""))
            .mapNotNull(HamlogSessionProfile::validCallsign).distinct()
        return if (calls.isEmpty()) listOf(MISSING_STATION_CALL_OPTION, ADD_STATION_CALL_OPTION)
            else calls + ADD_STATION_CALL_OPTION
    }

    private fun showAddStationCallDialog() {
        val input = EditText(this).apply {
            hint = "Позывной станции, например R8CWR"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine(true)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Добавить позывной станции")
            .setMessage("Укажите позывной, разрешённый для вашего аккаунта или команды HAMLOG.")
            .setView(input)
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Добавить", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val call = HamlogSessionProfile.validCallsign(input.text.toString())
                if (call == null) {
                    input.error = "Введите корректный радиолюбительский позывной"
                    return@setOnClickListener
                }
                val preferences = getSharedPreferences(MANUAL_QSO_PREFS, MODE_PRIVATE)
                val existing = runCatching {
                    val array = org.json.JSONArray(preferences.getString(CUSTOM_STATION_CALLS, "[]") ?: "[]")
                    (0 until array.length()).mapNotNull { HamlogSessionProfile.validCallsign(array.optString(it)) }
                }.getOrDefault(emptyList())
                preferences.edit().putString(CUSTOM_STATION_CALLS, org.json.JSONArray((existing + call).distinct()).toString()).apply()
                val options = stationCallOptions()
                stationCallSelector.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, options).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                stationCallSelector.setSelection(options.indexOf(call).coerceAtLeast(0))
                saveDraft()
                refreshAuthorization()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun selectedStationCall(): String {
        val selected = if (::stationCallSelector.isInitialized) stationCallSelector.selectedItem?.toString().orEmpty() else ""
        val draft = if (::stationCallSelector.isInitialized) "" else draftValue(KEY_DRAFT_STATION_CALL, "")
        return HamlogSessionProfile.validCallsign(selected.ifBlank { draft }.ifBlank { stationCallsign() }).orEmpty()
    }

    private fun stationOperator(): String {
        val agentOperator = if (!AgentKeyStore.read(this).isNullOrBlank())
            AgentState.prefs(this).getString("operator", "").orEmpty() else ""
        val accountOperator = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
            .getString(HamlogSessionProfile.STATION_OPERATOR, "").orEmpty()
        return (agentOperator.ifBlank { accountOperator }).trim().uppercase(Locale.ROOT)
            .takeIf { it.any(Char::isLetter) }.orEmpty()
    }

    private fun stationLocator(): String {
        val candidate = getSharedPreferences(HamlogSessionProfile.PREFS, MODE_PRIVATE)
            .getString(HamlogSessionProfile.STATION_LOCATOR, "").orEmpty()
            .trim().uppercase(Locale.ROOT)
        return candidate.takeIf { it.matches(Regex("[A-R]{2}[0-9]{2}(?:[A-X]{2}(?:[0-9]{2}(?:[A-X]{2})?)?)?")) }.orEmpty()
    }

    private fun stationSummary(call: String) = "Станция · ${call.uppercase(Locale.ROOT)}"

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(14))
        background = rounded(surfaceColor, 16)
        elevation = dp(2).toFloat()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text; textSize = 18f; setTextColor(primaryTextColor); setTypeface(null, Typeface.BOLD)
        setPadding(0, 0, 0, dp(8))
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text; textSize = 14f; setTextColor(mutedTextColor); setPadding(0, dp(2), 0, dp(4))
    }

    private fun actionButton(textValue: String, action: () -> Unit) = Button(this).apply {
        text = textValue; textSize = 15f; isAllCaps = false; minHeight = dp(48); setPadding(dp(12), dp(8), dp(12), dp(8)); setTextColor(Color.WHITE)
        background = rounded(TEAL_DARK, 12); setOnClickListener { action() }
    }

    private fun zoomControl(textValue: String, description: String, action: () -> Unit) = TextView(this).apply {
        text = textValue; textSize = 13f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        contentDescription = description; isFocusable = true
        background = rounded(0xFF152D41.toInt(), 12)
        setOnClickListener { action() }
    }

    private fun adjustTextZoom(delta: Int) {
        textZoomPercent = (textZoomPercent + delta).coerceIn(MainActivity.MIN_TEXT_ZOOM, MainActivity.MAX_TEXT_ZOOM)
        getSharedPreferences(MainActivity.DISPLAY_PREFS, MODE_PRIVATE).edit()
            .putInt(MainActivity.TEXT_ZOOM_KEY, textZoomPercent).apply()
        applyTextZoom()
        refreshZoomButtons()
        refreshOutbox()
        zoomInButton.announceForAccessibility("Размер текста $textZoomPercent процентов")
    }

    private fun collectBaseTextSizes(view: View) {
        if (view is TextView && view !== zoomOutButton && view !== zoomInButton) baseTextSizes[view] = view.textSize
        if (view is android.view.ViewGroup) for (index in 0 until view.childCount) collectBaseTextSizes(view.getChildAt(index))
    }

    private fun applyTextZoom() {
        val factor = textZoomPercent / 100f
        baseTextSizes.forEach { (view, sizePx) -> view.setTextSize(TypedValue.COMPLEX_UNIT_PX, sizePx * factor) }
    }

    private fun refreshZoomButtons() {
        if (!::zoomOutButton.isInitialized || !::zoomInButton.isInitialized) return
        zoomOutButton.contentDescription = "Уменьшить размер текста. Сейчас $textZoomPercent процентов"
        zoomInButton.contentDescription = "Увеличить размер текста. Сейчас $textZoomPercent процентов"
        zoomOutButton.isEnabled = textZoomPercent > MainActivity.MIN_TEXT_ZOOM
        zoomInButton.isEnabled = textZoomPercent < MainActivity.MAX_TEXT_ZOOM
    }

    private fun fullWidth(height: Int = -2) = LinearLayout.LayoutParams(-1, height)
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun fieldOutline(strokeColor: Int = borderColor) = GradientDrawable().apply {
        setColor(surfaceColor); cornerRadius = dp(12).toFloat(); setStroke(dp(1), strokeColor)
    }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onResume() {
        super.onResume()
        if (!catReceiverRegistered) {
            val filter = IntentFilter(CatRadioService.ACTION_STATUS)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(catUpdates, filter, Context.RECEIVER_NOT_EXPORTED)
            else @Suppress("DEPRECATION") registerReceiver(catUpdates, filter)
            catReceiverRegistered = true
        }
        val prefs = getSharedPreferences(CatRadioService.PREFS, MODE_PRIVATE)
        applyCatState(
            prefs.getBoolean("connected", false), prefs.getLong("frequency_hz", 0L),
            prefs.getString("radio_mode", "").orEmpty(), prefs.getString("status", "Трансивер не подключён").orEmpty(),
        )
        if (::authButton.isInitialized) refreshAuthorization()
        refreshOutbox()
    }

    override fun onPause() {
        if (catReceiverRegistered) {
            runCatching { unregisterReceiver(catUpdates) }
            catReceiverRegistered = false
        }
        super.onPause()
    }

    private fun applyCatState(connected: Boolean, frequencyHz: Long, radioMode: String, message: String) {
        catConnected = connected
        if (frequencyHz > 0L) catFrequencyHz = frequencyHz
        if (radioMode.isNotBlank()) catRadioMode = radioMode
        val displayedFrequency = catFrequencyHz.takeIf { it > 0L }
            ?.let { String.format(Locale.US, "%.6f", it / 1_000_000.0) }
        catStatus.text = if (!connected) {
            "CAT отключён${message.takeIf { it.startsWith("Не подключено") || it.startsWith("Связь с радио потеряна") }?.let { " · $it" } ?: displayedFrequency?.let { " · последняя частота $it МГц" }.orEmpty()}"
        } else {
            "CAT подключён${displayedFrequency?.let { " · $it МГц" } ?: " · считываю частоту"}" +
                catRadioMode.takeIf { it.isNotBlank() }?.let { " · радио: $it" }.orEmpty()
        }
        if (!connected) return
        if (displayedFrequency != null && !frequency.hasFocus() && frequency.text.toString() != displayedFrequency) {
            frequency.setText(displayedFrequency)
        }
        // CAT reports the rig's RF mode (often USB) while DIGI QSO records need the
        // actual mode selected by the decoder (FT8/FT4/JS8/etc.). Preserve those.
        val mappedMode = when (catRadioMode.uppercase(Locale.US)) {
            "USB", "LSB" -> catRadioMode.uppercase(Locale.US)
            "CW-R" -> "CW"
            "DATA" -> "USB"
            else -> catRadioMode.uppercase(Locale.US).takeIf { it in availableQsoModes }
        }
        val position = mappedMode?.let { availableQsoModes.indexOf(it) } ?: -1
        if (!modeUserSelected && position >= 0 && mode.selectedItemPosition != position) mode.setSelection(position)
    }

    companion object {
        private val availableQsoModes = listOf("FT8", "FT4", "SSB", "USB", "LSB", "CW", "FM", "AM", "RTTY", "PSK31", "JS8", "MSK144", "FST4")
        private const val MANUAL_QSO_PREFS = "manual_qso_preferences"
        private const val KEY_MODE = "last_mode"
        private const val KEY_FREQUENCY = "last_frequency_mhz"
        private const val KEY_RST_SENT = "last_rst_sent"
        private const val KEY_RST_RECEIVED = "last_rst_received"
        private const val KEY_DRAFT_CALL = "draft_call"
        private const val KEY_DRAFT_GRID = "draft_grid"
        private const val KEY_DRAFT_FREQUENCY = "draft_frequency"
        private const val KEY_DRAFT_RST_SENT = "draft_rst_sent"
        private const val KEY_DRAFT_RST_RECEIVED = "draft_rst_received"
        private const val KEY_DRAFT_COMMENTS = "draft_comments"
        private const val KEY_DRAFT_MODE = "draft_mode"
        private const val KEY_DRAFT_STATION_CALL = "draft_station_callsign"
        private const val CUSTOM_STATION_CALLS = "custom_station_callsigns"
        private const val ADD_STATION_CALL_OPTION = "＋ Добавить другой позывной…"
        private const val MISSING_STATION_CALL_OPTION = "Позывной не найден"
        private const val KEY_DRAFT_DATE = "draft_date"
        private const val KEY_DRAFT_START = "draft_start_time"
        private const val KEY_DRAFT_END = "draft_end_time"
        private const val NAVY = 0xFF091727.toInt()
        private const val BACKGROUND = 0xFFF1F6F8.toInt()
        private const val TEAL_DARK = 0xFF006B68.toInt()
        private const val TEXT = 0xFF253440.toInt()
        private const val MUTED = 0xFF657785.toInt()
        private const val ERROR = 0xFFB3261E.toInt()
        private const val SUCCESS = 0xFF24754B.toInt()
    }
}
