package com.alonushka.translator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.SharedPreferences
import android.app.AlertDialog
import android.speech.tts.UtteranceProgressListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.*
import android.media.AudioRecord
import android.media.AudioFormat
import android.media.MediaRecorder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.*
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var recognizer: SpeechRecognizer
    private lateinit var whisperEngine: WhisperAutoEngine
    private lateinit var tts: TextToSpeech
    private lateinit var translatorUkHu: Translator
    private lateinit var translatorHuUk: Translator
    private lateinit var translatorUkIt: Translator
    private lateinit var translatorItUk: Translator
    private lateinit var translatorUkEn: Translator
    private lateinit var translatorEnUk: Translator
    private val languageIdentifier by lazy { LanguageIdentification.getClient() }
    private lateinit var foreignLanguage: Spinner
    private lateinit var directionLabel: TextView
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var translation: TextView
    private lateinit var startUk: Button
    private lateinit var startHu: Button
    private lateinit var typedText: EditText
    private lateinit var historyView: TextView
    private lateinit var autoButton: Button
    private lateinit var prefs: SharedPreferences
    private var autoDialog = false
    private val autoHandler = Handler(Looper.getMainLooper())
    private var autoGeneration = 0
    private var lastTranslation = ""
    private var lastSpeechLocale = Locale("uk", "UA")
    private var speechRate = 1.0f
    private var speechPitch = 1.0f
    private val historyItems = mutableListOf<String>()
    private val favoriteItems = linkedSetOf<String>()
    private enum class AutoPhase { IDLE, LISTEN_UK, LISTEN_FOREIGN, SPEAK_UK, SPEAK_FOREIGN }
    private var autoPhase = AutoPhase.IDLE
    private var listenSource = TranslateLanguage.UKRAINIAN
    private var listenTarget = TranslateLanguage.HUNGARIAN
    private var listenLocale = "uk-UA"
    private var recognitionActive = false
    private var lastDetectedSpeechLanguage: String? = null
    private var bestPartialTranscript: String = ""
    private var autoLanguageDetection = false
    private var currentSource = TranslateLanguage.UKRAINIAN
    private var currentTarget = TranslateLanguage.HUNGARIAN
    private var selectedForeign = TranslateLanguage.HUNGARIAN
    private var currentLocale = "uk-UA"
    private var translationRequestId = 0
    private var pendingMicTestWav: ByteArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("alonushka_settings", MODE_PRIVATE)
        whisperEngine = WhisperAutoEngine(filesDir, { message -> runOnUiThread { status.text = message } }, { spoken, lang ->
            runOnUiThread {
                if (autoDialog) {
                    transcript.text = spoken
                    // Якщо акустичне визначення Whisper помилилося, перевіряємо сам текст.
                    val source = when (lang) {
                        "uk" -> TranslateLanguage.UKRAINIAN
                        "hu" -> TranslateLanguage.HUNGARIAN
                        else -> guessAutoLanguage(spoken)
                    }
                    if (source == null) {
                        status.text = "Whisper почув: $spoken. Мову не визначено — повтори фразу."
                        autoHandler.postDelayed({ if (autoDialog) whisperEngine.resume() }, 900)
                    } else {
                        val target = if (source == TranslateLanguage.UKRAINIAN)
                            TranslateLanguage.HUNGARIAN else TranslateLanguage.UKRAINIAN
                        status.text = if (source == TranslateLanguage.UKRAINIAN)
                            "Whisper розпізнав українську. Перекладаю угорською…"
                        else "Whisper розпізнав угорську. Перекладаю українською…"
                        translate(spoken, source, target)
                    }
                }
            }
        })
        speechRate = prefs.getFloat("speech_rate", 1.0f)
        speechPitch = prefs.getFloat("speech_pitch", 1.0f)
        historyItems.addAll(prefs.getStringSet("history", emptySet()) ?: emptySet())
        favoriteItems.addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet())
        translatorUkHu = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.UKRAINIAN)
                .setTargetLanguage(TranslateLanguage.HUNGARIAN).build())
        translatorHuUk = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.HUNGARIAN)
                .setTargetLanguage(TranslateLanguage.UKRAINIAN).build())
        translatorUkIt = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.UKRAINIAN)
                .setTargetLanguage(TranslateLanguage.ITALIAN).build())
        translatorItUk = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.ITALIAN)
                .setTargetLanguage(TranslateLanguage.UKRAINIAN).build())
        translatorUkEn = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.UKRAINIAN)
                .setTargetLanguage(TranslateLanguage.ENGLISH).build())
        translatorEnUk = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.ENGLISH)
                .setTargetLanguage(TranslateLanguage.UKRAINIAN).build())
        tts = TextToSpeech(this, this)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                if (utteranceId == "translation") runOnUiThread { status.text = "Озвучую переклад…" }
            }
            override fun onError(utteranceId: String?) {
                if (utteranceId == "translation") runOnUiThread {
                    if (autoDialog) continueAutoWithNextSpeaker()
                }
            }
            override fun onError(utteranceId: String?, errorCode: Int) {
                onError(utteranceId)
            }
            override fun onDone(utteranceId: String?) {
                if (utteranceId == "translation") runOnUiThread {
                    if (autoDialog) continueAutoWithNextSpeaker()
                }
            }
        })
        buildUi()
        initializeSpeechRecognizer()
        requestMic()
    }


    private fun runMicrophoneTest() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMic()
            status.text = "Дозволь доступ до мікрофона й натисни тест ще раз."
            return
        }
        if (autoDialog) stopAutoDialogue()
        if (::recognizer.isInitialized) recognizer.cancel()
        if (::tts.isInitialized) tts.stop()
        status.text = "Тест мікрофона: говори звичайним голосом протягом 5 секунд…"
        Thread {
            var recorder: AudioRecord? = null
            try {
                val rate = 16000
                val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) error("Android не зміг створити аудіобуфер ($minBuffer)")
                recorder = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, rate * 2))
                if (recorder.state != AudioRecord.STATE_INITIALIZED) error("AudioRecord не ініціалізовано")
                val data = ByteArrayOutputStream(rate * 10)
                val buffer = ShortArray(1600)
                var peak = 0
                var sumSquares = 0.0
                var count = 0L
                recorder.startRecording()
                val until = System.currentTimeMillis() + 5000
                while (System.currentTimeMillis() < until) {
                    val n = recorder.read(buffer, 0, buffer.size)
                    if (n > 0) {
                        for (i in 0 until n) {
                            val v = buffer[i].toInt()
                            peak = maxOf(peak, kotlin.math.abs(v))
                            sumSquares += v.toDouble() * v.toDouble()
                            count++
                            data.write(v and 0xff)
                            data.write((v shr 8) and 0xff)
                        }
                    }
                }
                recorder.stop()
                val pcm = data.toByteArray()
                val wav = makeWav(pcm, rate, 1, 16)
                val rms = if (count > 0) kotlin.math.sqrt(sumSquares / count).toInt() else 0
                runOnUiThread {
                    pendingMicTestWav = wav
                    status.text = "Тест записано: 5 с, пік $peak, середній рівень $rms. Збережи WAV і надішли його мені для перевірки."
                    AlertDialog.Builder(this)
                        .setTitle("Тест мікрофона готовий")
                        .setMessage("Тривалість: 5 секунд\nПік сигналу: $peak / 32767\nСередній рівень: $rms\n\nЗбережи WAV-файл і прикріпи його сюди.")
                        .setPositiveButton("Зберегти WAV") { _, _ ->
                            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                                addCategory(Intent.CATEGORY_OPENABLE)
                                type = "audio/wav"
                                putExtra(Intent.EXTRA_TITLE, "alonushka_mic_test.wav")
                            }
                            startActivityForResult(intent, 44)
                        }
                        .setNegativeButton("Закрити", null)
                        .show()
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Помилка тесту мікрофона: ${e.message ?: "невідома помилка"}" }
            } finally {
                try { recorder?.release() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun makeWav(pcm: ByteArray, sampleRate: Int, channels: Int, bits: Int): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        val header = DataOutputStream(out)
        fun ascii(s: String) { s.forEach { header.writeByte(it.code) } }
        fun le16(v: Int) { header.writeByte(v and 0xff); header.writeByte((v shr 8) and 0xff) }
        fun le32(v: Int) { le16(v and 0xffff); le16((v ushr 16) and 0xffff) }
        ascii("RIFF"); le32(36 + pcm.size); ascii("WAVE"); ascii("fmt "); le32(16)
        le16(1); le16(channels); le32(sampleRate); le32(sampleRate * channels * bits / 8)
        le16(channels * bits / 8); le16(bits); ascii("data"); le32(pcm.size)
        header.flush()
        out.write(pcm)
        return out.toByteArray()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 44 && resultCode == RESULT_OK) {
            val uri: Uri? = data?.data
            val bytes = pendingMicTestWav
            if (uri != null && bytes != null) {
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    status.text = "WAV збережено. Прикріпи alonushka_mic_test.wav у чат."
                } catch (e: Exception) {
                    status.text = "Не вдалося зберегти WAV: ${e.message ?: "помилка"}"
                }
            }
        }
        pendingMicTestWav = null
    }

    private fun initializeSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Не знайдено службу розпізнавання. Установи або увімкни Google Speech Services."
            return
        }
        try {
            if (::recognizer.isInitialized) recognizer.destroy()
            // Використовуємо системну службу розпізнавання — вона надійніше
            // працює з мовними пакетами, встановленими на телефоні.
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    recognitionActive = true
                    status.text = if (autoDialog && autoLanguageDetection)
                        "МІКРОФОН ГОТОВИЙ — МОЖНА ГОВОРИТИ УКРАЇНСЬКОЮ АБО УГОРСЬКОЮ"
                    else if (autoDialog) listeningStatus(listenSource) else {
                        status.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                        "МІКРОФОН ГОТОВИЙ — ТЕПЕР ПОЧИНАЙ ГОВОРИТИ"
                    }
                }
                override fun onBeginningOfSpeech() { status.text = "Чую голос, розпізнаю…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    recognitionActive = false
                    status.text = "Обробляю почуте…"
                }
                override fun onError(error: Int) {
                    recognitionActive = false
                    status.text = recognitionErrorMessage(error)
                    setButtons(true)
                    if (autoDialog) {
                        val wait = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT) 900L else 500L
                        scheduleAutoListen(listenSource, listenTarget, listenLocale, wait,
                            recreateRecognizer = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                                error == SpeechRecognizer.ERROR_CLIENT)
                    }
                }
                override fun onResults(results: Bundle?) {
                    recognitionActive = false
                    val finalSpoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty().trim()
                    // Іноді системна служба повертає фінальний текст коротшим за частковий.
                    // Зберігаємо найдовший повний варіант, щоб не губити початок фрази.
                    val spoken = if (bestPartialTranscript.split(Regex("\\s+")).size >
                        finalSpoken.split(Regex("\\s+")).size) bestPartialTranscript else finalSpoken
                    bestPartialTranscript = ""
                    if (spoken.isBlank()) {
                        status.text = "Не розчула слова. Слухаю ще раз…"
                        setButtons(true)
                        if (autoDialog) scheduleAutoListen(listenSource, listenTarget, listenLocale, 500)
                        return
                    }
                    transcript.text = spoken
                    if (autoDialog && autoLanguageDetection) {
                        status.text = "Визначаю мову фрази…"
                        val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.map { it.trim() }?.filter { it.isNotBlank() }?.distinct().orEmpty()
                        languageIdentifier.identifyPossibleLanguages(spoken)
                            .addOnSuccessListener { detected ->
                                if (!autoDialog) return@addOnSuccessListener
                                val best = detected
                                    .filter { it.languageTag == "uk" || it.languageTag == "hu" }
                                    .maxByOrNull { it.confidence }
                                // Пріоритет має визначення мови безпосередньо з аудіо.
                                val systemSource = when {
                                    lastDetectedSpeechLanguage?.startsWith("uk", true) == true ->
                                        TranslateLanguage.UKRAINIAN
                                    lastDetectedSpeechLanguage?.startsWith("hu", true) == true ->
                                        TranslateLanguage.HUNGARIAN
                                    else -> null
                                }
                                // Спочатку беремо мову, яку визначила служба розпізнавання аудіо.
                                // Якщо її немає, використовуємо ML Kit, але лише за достатньої впевненості.
                                // Останній резерв — аналіз уже розпізнаного тексту.
                                val textSource = guessAutoLanguage(spoken)
                                val mlKitSource = when (best?.languageTag) {
                                    "uk" -> TranslateLanguage.UKRAINIAN
                                    "hu" -> TranslateLanguage.HUNGARIAN
                                    else -> null
                                }
                                val confidence = best?.confidence ?: 0f
                                // Порядок пріоритетів: мова з аудіо, ознаки мови в тексті,
                                // потім ML Kit як резервний варіант.
                                val actualSource = systemSource
                                    ?: textSource
                                    ?: (if (confidence >= 0.55f) mlKitSource else null)
                                val chosenText = if (actualSource == null) null else
                                    alternatives.firstOrNull { guessAutoLanguage(it) == actualSource } ?: spoken
                                if (actualSource == null || chosenText == null) {
                                    status.text = "Не впевнена у визначенні мови. Повтори фразу трохи довше."
                                    setButtons(true)
                                    scheduleAutoListen(TranslateLanguage.UKRAINIAN, TranslateLanguage.HUNGARIAN, "uk-UA", 700)
                                    return@addOnSuccessListener
                                }
                                val actualTarget = if (actualSource == TranslateLanguage.UKRAINIAN)
                                    TranslateLanguage.HUNGARIAN else TranslateLanguage.UKRAINIAN
                                // Коротка стабілізація перед зміною напрямку перекладу.
                                val generation = autoGeneration
                                status.text = "Перевіряю визначення мови…"
                                autoHandler.postDelayed({
                                    if (!autoDialog || generation != autoGeneration) return@postDelayed
                                    autoPhase = AutoPhase.LISTEN_UK
                                    status.text = if (actualSource == TranslateLanguage.UKRAINIAN)
                                        "Визначено українську. Перекладаю угорською…" else
                                        "Визначено угорську. Перекладаю українською…"
                                    if (chosenText != spoken) status.text = "Уточнила фразу за альтернативним варіантом розпізнавання…"
                                    translate(chosenText, actualSource, actualTarget)
                                }, 150L)
                            }
                            .addOnFailureListener {
                                if (!autoDialog) return@addOnFailureListener
                                val fallback = guessAutoLanguage(spoken)
                                if (fallback != null) {
                                    val target = if (fallback == TranslateLanguage.UKRAINIAN)
                                        TranslateLanguage.HUNGARIAN else TranslateLanguage.UKRAINIAN
                                    val generation = autoGeneration
                                    status.text = "Перевіряю мову фрази…"
                                    autoHandler.postDelayed({
                                        if (autoDialog && generation == autoGeneration)
                                            translate(spoken, fallback, target)
                                    }, 150L)
                                } else {
                                    status.text = "Не вдалося визначити мову. Повтори фразу трохи довше."
                                    setButtons(true)
                                    scheduleAutoListen(TranslateLanguage.UKRAINIAN, TranslateLanguage.HUNGARIAN, "uk-UA", 700)
                                }
                            }
                    } else {
                        translate(spoken, listenSource, listenTarget)
                    }
                }
                override fun onLanguageDetection(results: Bundle) {
                    if (Build.VERSION.SDK_INT >= 34) {
                        val tag = results.getString(SpeechRecognizer.DETECTED_LANGUAGE)
                        val confidence = results.getInt(
                            SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL,
                            SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN
                        )
                        if (!tag.isNullOrBlank() &&
                            (tag.startsWith("uk", true) || tag.startsWith("hu", true)) &&
                            confidence >= SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT) {
                            lastDetectedSpeechLanguage = tag
                        }
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val candidate = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty().trim()
                    if (candidate.split(Regex("\\s+")).size >
                        bestPartialTranscript.split(Regex("\\s+")).size) {
                        bestPartialTranscript = candidate
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } catch (e: Exception) {
            status.text = "Не вдалося запустити службу мікрофона: ${e.message ?: "невідома помилка"}"
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                status.text = "Дозвіл на мікрофон надано. Можна говорити."
                initializeSpeechRecognizer()
                if (autoDialog && autoLanguageDetection) beginAutoListen(500)
            } else {
                status.text = "Доступ до мікрофона заборонено. Дозволь його в налаштуваннях Android."
                if (autoDialog) stopAutoDialogue()
            }
        }
    }

    private fun buildUi() {
        val scroll = ScrollView(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        scroll.addView(column)
        val title = TextView(this).apply {
            text = "Альонушка Перекладач"
            textSize = 25f; gravity = Gravity.CENTER; setTextColor(0xFF174B35.toInt())
        }
        column.addView(title, matchWrap())
        column.addView(TextView(this).apply {
            text = "Українська та угорська — рівноправні мови. Автовизначення."
            textSize = 17f; gravity = Gravity.CENTER; setPadding(0, 10, 0, 8)
        }, matchWrap())
        column.addView(TextView(this).apply {
            text = "Мова співрозмовника:"
            textSize = 16f; gravity = Gravity.CENTER
        }, matchWrap())
        foreignLanguage = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Угорська", "Італійська"))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    selectedForeign = if (position == 1) TranslateLanguage.ITALIAN else TranslateLanguage.HUNGARIAN
                    updateDirectionButtons()
                }
            }
        }
        column.addView(foreignLanguage, matchWrap())
        status = TextView(this).apply {
            text = "Готово. Обери мову та натисни кнопку."
            textSize = 15f; gravity = Gravity.CENTER; setPadding(12, 12, 12, 18)
        }
        column.addView(status, matchWrap())
        directionLabel = TextView(this).apply {
            textSize = 14f; gravity = Gravity.CENTER; setPadding(0, 8, 0, 8)
        }
        column.addView(directionLabel, matchWrap())
        startUk = Button(this).apply {
            setOnClickListener { begin(TranslateLanguage.UKRAINIAN, selectedForeign, "uk-UA") }
        }
        startHu = Button(this).apply {
            setOnClickListener { begin(selectedForeign, TranslateLanguage.UKRAINIAN,
                when (selectedForeign) {
                    TranslateLanguage.HUNGARIAN -> "hu-HU"
                    TranslateLanguage.ITALIAN -> "it-IT"
                    else -> "en-US"
                }) }
        }
        updateDirectionButtons()
        column.addView(startUk, matchWrap())
        column.addView(startHu, matchWrap())
        autoButton = Button(this).apply {
            text = "▶ Автопереклад українська ⇄ угорська"
            setOnClickListener {
                if (!autoDialog) {
                    if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                        status.text = "Надай доступ до мікрофона."
                        requestMic()
                        return@setOnClickListener
                    }
                    autoDialog = true
                    autoGeneration++
                    autoHandler.removeCallbacksAndMessages(null)
                    if (::tts.isInitialized) tts.stop()
                    if (::recognizer.isInitialized) recognizer.cancel()
                    recognitionActive = false
                    text = "■ Зупинити автоматичний діалог"
                    autoLanguageDetection = true
                    selectedForeign = TranslateLanguage.HUNGARIAN
                    if (!whisperEngine.isModelReady()) {
                        status.text = "Модель Whisper не знайдена. Завантаж її перед запуском."
                        autoDialog = false
                        text = "▶ Почати автоматичний діалог"
                        return@setOnClickListener
                    }
                    status.text = "Запускаю Whisper: українська ⇄ угорська…"
                    whisperEngine.start()
                } else {
                    stopAutoDialogue()
                }
            }
        }
        column.addView(autoButton, matchWrap())
        column.addView(Button(this).apply {
            text = "↻ Повторити останній переклад"
            setOnClickListener {
                if (lastTranslation.isNotBlank()) {
                    tts.language = lastSpeechLocale
                    tts.setSpeechRate(speechRate); tts.setPitch(speechPitch)
                    tts.speak(lastTranslation, TextToSpeech.QUEUE_FLUSH, null, "repeat")
                }
            }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "🎙 Тест мікрофона (5 секунд)"
            setOnClickListener { runMicrophoneTest() }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "Завантажити модель Whisper (~150 МБ)"
            setOnClickListener { whisperEngine.downloadModel() }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "Завантажити офлайн-мову перекладу"
            setOnClickListener { downloadSelectedModels() }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "Мої улюблені фрази"
            setOnClickListener {
                val items = favoriteItems.toList()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Улюблені фрази")
                    .setItems(if (items.isEmpty()) arrayOf("Поки немає збережених фраз") else items.toTypedArray()) { _, which ->
                        if (items.isNotEmpty()) {
                            typedText.setText(items[which].substringBefore(" → "))
                        }
                    }.setPositiveButton("Закрити", null).show()
            }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "☆ Зберегти останню фразу"
            setOnClickListener {
                if (lastTranslation.isNotBlank()) {
                    favoriteItems.add(transcript.text.toString() + " → " + lastTranslation)
                    prefs.edit().putStringSet("favorites", favoriteItems).apply()
                    status.text = "Фразу збережено в улюблені."
                } else status.text = "Спочатку зроби переклад."
            }
        }, matchWrap())
        column.addView(Button(this).apply {
            text = "Налаштування голосу"
            setOnClickListener { showVoiceSettings() }
        }, matchWrap())

        column.addView(section("Або введи текст вручну"))
        typedText = EditText(this).apply {
            hint = "Напиши фразу для перекладу…"
            textSize = 18f
            minLines = 2
            maxLines = 5
            gravity = Gravity.TOP
            setPadding(16, 14, 16, 14)
            setBackgroundColor(0xFFF0F4F1.toInt())
        }
        column.addView(typedText, matchWrap())
        val typedUkToForeign = Button(this).apply {
            text = "Перекласти українською → іноземною"
            setOnClickListener {
                val value = typedText.text.toString().trim()
                if (value.isNotEmpty()) {
                    currentSource = TranslateLanguage.UKRAINIAN
                    currentTarget = selectedForeign
                    transcript.text = value
                    translate(value)
                } else status.text = "Спочатку введи текст."
            }
        }
        column.addView(typedUkToForeign, matchWrap())
        val typedForeignToUk = Button(this).apply {
            text = "Перекласти іноземною → українською"
            setOnClickListener {
                val value = typedText.text.toString().trim()
                if (value.isNotEmpty()) {
                    currentSource = selectedForeign
                    currentTarget = TranslateLanguage.UKRAINIAN
                    transcript.text = value
                    translate(value)
                } else status.text = "Спочатку введи текст."
            }
        }
        column.addView(typedForeignToUk, matchWrap())
        column.addView(section("Розпізнаний текст"))
        transcript = bodyText("Тут з’явиться почута фраза.")
        column.addView(transcript, matchWrap())
        column.addView(section("Переклад"))
        translation = bodyText("Тут з’явиться переклад.")
        column.addView(translation, matchWrap())
        column.addView(section("Історія розмови"))
        historyView = bodyText("")
        column.addView(historyView, matchWrap())
        refreshHistory()
        column.addView(Button(this).apply {
            text = "Очистити історію"
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Очистити історію перекладів?")
                    .setMessage("Усі записи історії буде видалено. Улюблені фрази залишаться.")
                    .setNegativeButton("Скасувати", null)
                    .setPositiveButton("Очистити") { _, _ ->
                        historyItems.clear()
                        prefs.edit().remove("history").apply()
                        refreshHistory()
                        status.text = "Історію перекладів очищено."
                    }
                    .show()
            }
        }, matchWrap())
        val stop = Button(this).apply {
            text = "Зупинити озвучення"
            setOnClickListener {
                stopAutoDialogue()
                if (::recognizer.isInitialized) recognizer.cancel()
                if (::tts.isInitialized) tts.stop()
                if (::autoButton.isInitialized) autoButton.text = "▶ Автопереклад українська ⇄ угорська"
                status.text = "Озвучення та автоматичний діалог зупинено."
                setButtons(true)
            }
        }
        column.addView(stop, matchWrap())
        setContentView(scroll)
    }

    private fun section(s: String) = TextView(this).apply {
        text = s; textSize = 18f; setTextColor(0xFF174B35.toInt())
        setPadding(0, 22, 0, 8)
    }
    private fun bodyText(s: String) = TextView(this).apply {
        text = s; textSize = 19f; setTextColor(0xFF202020.toInt())
        setPadding(16, 16, 16, 16); setBackgroundColor(0xFFF0F4F1.toInt())
    }
    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = 10 }

    private fun begin(source: String, target: String, locale: String) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            status.text = "Надай дозвіл на використання мікрофона."
            requestMic()
            return
        }
        if (!::recognizer.isInitialized) { status.text = "Розпізнавання мовлення недоступне."; return }
        if (recognitionActive) {
            status.text = "Попереднє прослуховування ще завершується…"
            return
        }
        val autoListening = autoDialog && autoLanguageDetection
        val sessionSource = if (autoListening) TranslateLanguage.UKRAINIAN else source
        val sessionTarget = if (autoListening) TranslateLanguage.HUNGARIAN else target
        val sessionLocale = if (autoListening) "" else locale
        listenSource = sessionSource
        listenTarget = sessionTarget
        listenLocale = sessionLocale
        currentSource = sessionSource; currentTarget = sessionTarget; currentLocale = sessionLocale
        setButtons(false)
        lastDetectedSpeechLanguage = null
        bestPartialTranscript = ""
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            if (autoListening) {
                // Не встановлюємо EXTRA_LANGUAGE: жодна мова не є головною.
                if (Build.VERSION.SDK_INT >= 34) {
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
                    putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                    if (Build.VERSION.SDK_INT >= 35) {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_INITIAL_ACTIVE_DURATION_TIME_MILLIS, 10000)
                    }
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                        arrayListOf("uk-UA", "hu-HU"))
                    putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                        arrayListOf("uk-UA", "hu-HU"))
                }
            } else {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, sessionLocale)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, sessionLocale)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
            }
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            // Даємо розпізнавачу більше часу на повну фразу, не завершуючи її на короткій паузі.
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2600L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500L)
            // Не примушуємо офлайн: на Xiaomi офлайн-пакет може бути відсутній.
            // Системна служба сама вибере доступний спосіб розпізнавання.
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        try {
            recognizer.startListening(intent)
            recognitionActive = true
        } catch (e: Exception) {
            status.text = "Не вдалося запустити мікрофон."
            setButtons(true)
            if (autoDialog) scheduleAutoListen(source, target, locale, 1000, recreateRecognizer = true)
        }
    }

    // Резервне визначення для випадків, коли ML Kit повертає "und".
    // Кирилиця однозначно відділяє українську; угорська визначається за характерними літерами та словами.
    private fun guessAutoLanguage(value: String): String? {
        val text = value.lowercase(Locale.ROOT)
        val cyrillic = text.count { it in 'а'..'я' || it in "іїєґ" }
        val latin = text.count { it in 'a'..'z' || it in "áéíóöőúüű" }
        if (cyrillic >= 2 && cyrillic >= latin) return TranslateLanguage.UKRAINIAN
        val hungarianMarks = text.count { it in "áéíóöőúüű" }
        val hungarianWords = setOf("és", "hogy", "nem", "igen", "van", "vagyok", "kérem", "köszönöm",
            "szia", "jó", "napot", "ezt", "azt", "mert", "meg", "hol", "mit", "miért",
            "kérek", "tudom", "vagy", "lesz", "volt", "haza", "munka", "rendben")
        val hasHungarianWord = text.split(Regex("[^\\p{L}]+")).any { it in hungarianWords }
        // Не вважаємо будь-який латинський текст угорським: це давало хибні переклади.
        if (hungarianMarks > 0 || hasHungarianWord) return TranslateLanguage.HUNGARIAN
        return null
    }

    private fun stopAutoDialogue() {
        autoDialog = false
        autoLanguageDetection = false
        autoPhase = AutoPhase.IDLE
        recognitionActive = false
        autoGeneration++
        autoHandler.removeCallbacksAndMessages(null)
        if (::whisperEngine.isInitialized) whisperEngine.stop()
        if (::recognizer.isInitialized) recognizer.cancel()
        if (::autoButton.isInitialized) autoButton.text = "▶ Почати автоматичний діалог"
        setButtons(true)
        status.text = "Автоматичний діалог зупинено."
    }

    private fun listeningStatus(source: String): String =
        if (source == TranslateLanguage.UKRAINIAN) "ЗАРАЗ СЛУХАЮ: УКРАЇНСЬКА" else
            "ЗАРАЗ СЛУХАЮ: ${when (source) {
                TranslateLanguage.HUNGARIAN -> "УГОРСЬКА"
                TranslateLanguage.ITALIAN -> "ІТАЛІЙСЬКА"
                else -> "АНГЛІЙСЬКА"
            }}"

    private fun continueAutoWithNextSpeaker() {
        if (!autoDialog) return
        recognitionActive = false
        autoPhase = AutoPhase.LISTEN_UK
        status.text = "Озвучення завершено. Whisper знову слухає…"
        if (::whisperEngine.isInitialized) whisperEngine.resume()
    }

    private fun beginAutoListen(delayMs: Long = 0) {
        if (!autoDialog) return
        scheduleAutoListen(
            TranslateLanguage.UKRAINIAN,
            TranslateLanguage.HUNGARIAN,
            "uk-UA",
            delayMs
        )
    }

    private fun scheduleAutoListen(
        source: String,
        target: String,
        locale: String,
        delayMs: Long,
        recreateRecognizer: Boolean = false
    ) {
        if (!autoDialog) return
        val generation = autoGeneration
        autoHandler.removeCallbacksAndMessages(null)
        autoHandler.postDelayed({
            if (!autoDialog || generation != autoGeneration) return@postDelayed
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                status.text = "Немає дозволу на мікрофон. Дозволь доступ у налаштуваннях Android."
                return@postDelayed
            }
            if (recognitionActive) {
                scheduleAutoListen(source, target, locale, 250)
                return@postDelayed
            }
            if (recreateRecognizer) initializeSpeechRecognizer()
            if (autoDialog && generation == autoGeneration) {
                if (autoLanguageDetection) begin(TranslateLanguage.UKRAINIAN, TranslateLanguage.HUNGARIAN, "uk-UA")
                else begin(source, target, locale)
            }
        }, delayMs)
    }

    private fun translate(
        text: String,
        sourceOverride: String? = null,
        targetOverride: String? = null
    ) {
        val source = sourceOverride ?: currentSource
        val target = targetOverride ?: currentTarget
        val cleanText = text.trim().replace(Regex("\\s+"), " ")
        val requestId = ++translationRequestId
        val client = when {
            source == TranslateLanguage.UKRAINIAN && target == TranslateLanguage.HUNGARIAN -> translatorUkHu
            source == TranslateLanguage.HUNGARIAN && target == TranslateLanguage.UKRAINIAN -> translatorHuUk
            source == TranslateLanguage.UKRAINIAN && target == TranslateLanguage.ITALIAN -> translatorUkIt
            source == TranslateLanguage.ITALIAN && target == TranslateLanguage.UKRAINIAN -> translatorItUk
            source == TranslateLanguage.UKRAINIAN && target == TranslateLanguage.ENGLISH -> translatorUkEn
            source == TranslateLanguage.ENGLISH && target == TranslateLanguage.UKRAINIAN -> translatorEnUk
            else -> {
                status.text = "Цей напрямок перекладу поки не підтримується."
                setButtons(true)
                return
            }
        }
        status.text = "Перевіряю мовну модель і перекладаю…"
        client.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                if (requestId != translationRequestId) return@addOnSuccessListener
                client.translate(cleanText).addOnSuccessListener { result ->
                    if (requestId != translationRequestId) return@addOnSuccessListener
                    translation.text = result
                    lastTranslation = result
                    val historyEntry = cleanText + " → " + result
                    historyItems.add(0, historyEntry)
                    while (historyItems.size > 30) historyItems.removeAt(historyItems.lastIndex)
                    prefs.edit().putStringSet("history", historyItems.toSet()).apply()
                    refreshHistory()
                    val lang = when (target) {
                        TranslateLanguage.HUNGARIAN -> Locale("hu", "HU")
                        TranslateLanguage.ITALIAN -> Locale("it", "IT")
                        TranslateLanguage.ENGLISH -> Locale.US
                        else -> Locale("uk", "UA")
                    }
                    var speechStarted = false
                    if (autoDialog) autoPhase = if (target == TranslateLanguage.UKRAINIAN)
                        AutoPhase.SPEAK_UK else AutoPhase.SPEAK_FOREIGN
                    if (::tts.isInitialized) {
                        val available = tts.isLanguageAvailable(lang)
                        if (available >= TextToSpeech.LANG_AVAILABLE) {
                            lastSpeechLocale = lang
                            tts.language = lang
                            tts.setSpeechRate(speechRate)
                            tts.setPitch(speechPitch)
                            val resultCode = tts.speak(result, TextToSpeech.QUEUE_FLUSH, null, "translation")
                            speechStarted = resultCode == TextToSpeech.SUCCESS
                            status.text = if (speechStarted) "Переклад готовий. Озвучую…" else "Переклад готовий, але озвучення не запустилося."
                        } else {
                            status.text = "Переклад готовий, але голос цієї мови не встановлений у телефоні."
                        }
                    } else {
                        status.text = "Переклад готовий, служба озвучення недоступна."
                    }
                    setButtons(true)
                    // Якщо TTS не стартував або голос відсутній, не залишаємо автоматичний режим завислим.
                    if (autoDialog && !speechStarted) continueAutoWithNextSpeaker()
                }.addOnFailureListener {
                    if (requestId != translationRequestId) return@addOnFailureListener
                    status.text = "Не вдалося перекласти фразу. Повторюю прослуховування…"
                    setButtons(true)
                    if (autoDialog) continueAutoWithNextSpeaker()
                }
            }.addOnFailureListener {
                if (requestId != translationRequestId) return@addOnFailureListener
                status.text = "Не вдалося завантажити мовну модель. Перевір інтернет."
                setButtons(true)
                if (autoDialog) continueAutoWithNextSpeaker()
            }
    }



    private fun downloadSelectedModels() {
        val pair = when (selectedForeign) {
            TranslateLanguage.HUNGARIAN -> listOf(translatorUkHu, translatorHuUk)
            TranslateLanguage.ITALIAN -> listOf(translatorUkIt, translatorItUk)
            else -> listOf(translatorUkEn, translatorEnUk)
        }
        status.text = "Завантажую дві мовні моделі для офлайн-режиму…"
        var completed = 0
        pair.forEach { client ->
            client.downloadModelIfNeeded(DownloadConditions.Builder().build())
                .addOnSuccessListener {
                    completed++
                    if (completed == pair.size) status.text = "Обидві мовні моделі завантажені. Переклад цієї пари доступний офлайн."
                }
                .addOnFailureListener {
                    status.text = "Не вдалося завантажити модель. Перевір інтернет і вільне місце."
                }
        }
    }

    private fun localeFor(language: String): String = when (language) {
        TranslateLanguage.HUNGARIAN -> "hu-HU"
        TranslateLanguage.ITALIAN -> "it-IT"
        else -> "en-US"
    }

    private fun refreshHistory() {
        if (::historyView.isInitialized) historyView.text =
            if (historyItems.isEmpty()) "Тут з'являться останні переклади."
            else historyItems.take(10).joinToString("\n\n──────────\n\n")
    }

    private fun showVoiceSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(30, 12, 30, 8) }
        val rateText = TextView(this).apply { text = "Швидкість озвучення" }
        val rate = SeekBar(this).apply { max = 15; progress = ((speechRate - 0.5f) * 10).toInt() }
        rate.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                speechRate = 0.5f + value / 10f
                if (fromUser) rateText.text = "Швидкість озвучення: ${"%.1f".format(speechRate)}×"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) { previewVoiceSettings() }
        })
        val pitchText = TextView(this).apply { text = "Висота голосу" }
        val pitch = SeekBar(this).apply { max = 15; progress = ((speechPitch - 0.5f) * 10).toInt() }
        pitch.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                speechPitch = 0.5f + value / 10f
                if (fromUser) pitchText.text = "Висота голосу: ${"%.1f".format(speechPitch)}"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) { previewVoiceSettings() }
        })
        box.addView(rateText); box.addView(rate); box.addView(pitchText); box.addView(pitch)
        AlertDialog.Builder(this).setTitle("Налаштування голосу").setView(box)
            .setPositiveButton("Зберегти") { _, _ ->
                prefs.edit().putFloat("speech_rate", speechRate).putFloat("speech_pitch", speechPitch).apply()
                tts.setSpeechRate(speechRate); tts.setPitch(speechPitch)
            }.setNegativeButton("Скасувати", null).show()
    }

    private fun previewVoiceSettings() {
        if (!::tts.isInitialized) return
        val phrase = "Це тест голосу. Перевір швидкість і висоту звучання."
        tts.stop()
        tts.language = Locale("uk", "UA")
        tts.setSpeechRate(speechRate)
        tts.setPitch(speechPitch)
        tts.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "voice_preview")
    }

    private fun recognitionErrorMessage(error: Int): String {
        return when (error) {
            SpeechRecognizer.ERROR_AUDIO -> "Проблема з мікрофоном. Перевір дозвіл і мікрофон."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Немає дозволу на використання мікрофона."
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Служба розпізнавання не має доступу до мережі."
            SpeechRecognizer.ERROR_NO_MATCH,
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Мову не розпізнано. Говори чіткіше й повтори."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Розпізнавач зайнятий. Зачекай мить і повтори."
            SpeechRecognizer.ERROR_SERVER -> "Помилка служби розпізнавання мовлення."
            else -> "Не вдалося розпізнати мовлення. Спробуй ще раз."
        }
    }
    private fun updateDirectionButtons() {
        val foreignName = when (selectedForeign) {
            TranslateLanguage.HUNGARIAN -> "угорська"
            TranslateLanguage.ITALIAN -> "італійська"
            else -> "англійська"
        }
        startUk.text = "🎙 Я говорю українською → $foreignName"
        startHu.text = "🎙 Співрозмовник говорить $foreignName → українська"
        directionLabel.text = "Українська ⇄ $foreignName"
    }

    private fun setButtons(enabled: Boolean) {
        val allow = enabled && !autoDialog
        if (::startUk.isInitialized) startUk.isEnabled = allow
        if (::startHu.isInitialized) startHu.isEnabled = allow
        if (::foreignLanguage.isInitialized) foreignLanguage.isEnabled = allow
    }
    private fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 10)
    }
    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) {
            tts.language = Locale("uk", "UA")
            tts.setSpeechRate(speechRate); tts.setPitch(speechPitch)
        }
    }
    override fun onDestroy() {
        autoDialog = false
        autoPhase = AutoPhase.IDLE
        recognitionActive = false
        autoGeneration++
        autoHandler.removeCallbacksAndMessages(null)
        if (::recognizer.isInitialized) { recognizer.stopListening(); recognizer.destroy() }
        if (::tts.isInitialized) { tts.stop(); tts.shutdown() }
        if (::translatorUkHu.isInitialized) translatorUkHu.close()
        if (::translatorHuUk.isInitialized) translatorHuUk.close()
        if (::translatorUkIt.isInitialized) translatorUkIt.close()
        if (::translatorItUk.isInitialized) translatorItUk.close()
        if (::translatorUkEn.isInitialized) translatorUkEn.close()
        if (::translatorEnUk.isInitialized) translatorEnUk.close()
        super.onDestroy()
    }
}