package com.alonushka.translator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.widget.*
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.*
import java.util.Locale

class MainActivity : Activity(), TextToSpeech.OnInitListener {
    private lateinit var recognizer: SpeechRecognizer
    private lateinit var tts: TextToSpeech
    private lateinit var translatorUkHu: Translator
    private lateinit var translatorHuUk: Translator
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var translation: TextView
    private lateinit var startUk: Button
    private lateinit var startHu: Button
    private var currentSource = TranslateLanguage.UKRAINIAN
    private var currentTarget = TranslateLanguage.HUNGARIAN
    private var currentLocale = "uk-UA"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        translatorUkHu = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.UKRAINIAN)
                .setTargetLanguage(TranslateLanguage.HUNGARIAN).build())
        translatorHuUk = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(TranslateLanguage.HUNGARIAN)
                .setTargetLanguage(TranslateLanguage.UKRAINIAN).build())
        tts = TextToSpeech(this, this)
        buildUi()
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            recognizer.setRecognitionListener(object : android.speech.RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status.text = "Слухаю… говори" }
                override fun onBeginningOfSpeech() { status.text = "Розпізнаю мовлення…" }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { status.text = "Обробляю…" }
                override fun onError(error: Int) {
                    status.text = "Не вдалося розпізнати мовлення. Спробуй ще раз."
                    setButtons(true)
                }
                override fun onResults(results: Bundle?) {
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (spoken.isBlank()) { status.text = "Мову не розпізнано"; setButtons(true); return }
                    transcript.text = spoken
                    translate(spoken)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        } else {
            status.text = "На телефоні немає служби розпізнавання мовлення."
        }
        requestMic()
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
            text = "Українська  ⇄  Угорська"
            textSize = 17f; gravity = Gravity.CENTER; setPadding(0, 10, 0, 22)
        }, matchWrap())
        status = TextView(this).apply {
            text = "Готово. Обери мову та натисни кнопку."
            textSize = 15f; gravity = Gravity.CENTER; setPadding(12, 12, 12, 18)
        }
        column.addView(status, matchWrap())
        startUk = Button(this).apply { text = "🎙 Я говорю українською → угорська"; setOnClickListener { begin(TranslateLanguage.UKRAINIAN, TranslateLanguage.HUNGARIAN, "uk-UA") } }
        startHu = Button(this).apply { text = "🎙 Співрозмовник говорить угорською → українська"; setOnClickListener { begin(TranslateLanguage.HUNGARIAN, TranslateLanguage.UKRAINIAN, "hu-HU") } }
        column.addView(startUk, matchWrap())
        column.addView(startHu, matchWrap())
        column.addView(section("Розпізнаний текст"))
        transcript = bodyText("Тут з’явиться почута фраза.")
        column.addView(transcript, matchWrap())
        column.addView(section("Переклад"))
        translation = bodyText("Тут з’явиться переклад.")
        column.addView(translation, matchWrap())
        val stop = Button(this).apply {
            text = "Зупинити озвучення"
            setOnClickListener { if (::tts.isInitialized) tts.stop(); status.text = "Озвучення зупинено." }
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
        if (!::recognizer.isInitialized) { status.text = "Розпізнавання мовлення недоступне."; return }
        currentSource = source; currentTarget = target; currentLocale = locale
        setButtons(false)
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, locale)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try { recognizer.startListening(intent) }
        catch (e: Exception) { status.text = "Не вдалося запустити мікрофон."; setButtons(true) }
    }

    private fun translate(text: String) {
        val client = if (currentSource == TranslateLanguage.UKRAINIAN) translatorUkHu else translatorHuUk
        status.text = "Завантажую мовну модель або перекладаю…"
        client.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                client.translate(text).addOnSuccessListener { result ->
                    translation.text = result
                    val lang = if (currentTarget == TranslateLanguage.HUNGARIAN) Locale("hu", "HU") else Locale("uk", "UA")
                    if (::tts.isInitialized) {
                        val available = tts.isLanguageAvailable(lang)
                        if (available >= TextToSpeech.LANG_AVAILABLE) {
                            tts.language = lang
                            tts.speak(result, TextToSpeech.QUEUE_FLUSH, null, "translation")
                            status.text = "Переклад готовий. Можеш передати телефон співрозмовнику."
                        } else status.text = "Переклад готовий, але голос цієї мови недоступний у системі."
                    }
                    setButtons(true)
                }.addOnFailureListener {
                    status.text = "Помилка перекладу. Перевір інтернет і спробуй ще раз."
                    setButtons(true)
                }
            }.addOnFailureListener {
                status.text = "Не вдалося завантажити мовну модель. Перевір інтернет."
                setButtons(true)
            }
    }

    private fun setButtons(enabled: Boolean) {
        if (::startUk.isInitialized) startUk.isEnabled = enabled
        if (::startHu.isInitialized) startHu.isEnabled = enabled
    }
    private fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), 10)
    }
    override fun onInit(statusCode: Int) {
        if (statusCode == TextToSpeech.SUCCESS) tts.language = Locale("uk", "UA")
    }
    override fun onDestroy() {
        if (::recognizer.isInitialized) { recognizer.stopListening(); recognizer.destroy() }
        if (::tts.isInitialized) { tts.stop(); tts.shutdown() }
        if (::translatorUkHu.isInitialized) translatorUkHu.close()
        if (::translatorHuUk.isInitialized) translatorHuUk.close()
        super.onDestroy()
    }
}
