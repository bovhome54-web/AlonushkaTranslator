package com.alonushka.translator
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt
internal object WhisperNative {
 init { System.loadLibrary("whisper") }
 external fun init(modelPath:String):Long
 external fun transcribe(handle:Long,samples:FloatArray):String
 external fun detectedLanguage(handle:Long):String
 external fun release(handle:Long)
}
class WhisperAutoEngine(private val filesDir:File,private val onStatus:(String)->Unit,private val onPhrase:(String,String)->Unit) {
 companion object { private const val MODEL_URL="https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin?download=true";private const val MODEL_NAME="ggml-base.bin";private const val RATE=16000 }
 private val running=AtomicBoolean(false);private val paused=AtomicBoolean(false);@Volatile private var context=0L;private var recorder:AudioRecord?=null
 private val modelFile get()=File(filesDir,MODEL_NAME)
 fun isModelReady()=modelFile.exists()&&modelFile.length()>100_000_000L
 fun downloadModel(){thread(name="WhisperModelDownload"){try{
  if(isModelReady()){onStatus("Модель Whisper уже завантажена.");return@thread}
  onStatus("Завантажую мультимовну модель Whisper base (~150 МБ)…")
  val temp=File(filesDir,MODEL_NAME+".part")
  val c=(URL(MODEL_URL).openConnection() as HttpURLConnection).apply{connectTimeout=20000;readTimeout=60000;instanceFollowRedirects=true}
  c.connect();if(c.responseCode !in 200..299)error("HTTP "+c.responseCode)
  val total=c.contentLengthLong
  c.inputStream.use{input->FileOutputStream(temp).use{output->val b=ByteArray(262144);var received=0L
   while(true){val n=input.read(b);if(n<0)break;if(n==0)continue;output.write(b,0,n);received+=n;if(total>0)onStatus("Завантаження Whisper: "+(received*100/total)+"%")}
  }}
  c.disconnect();if(temp.length()<100_000_000L)error("Файл моделі неповний");if(!temp.renameTo(modelFile))error("Не вдалося зберегти модель")
  onStatus("Модель Whisper завантажена. Можна запускати автопереклад.")
 }catch(e:Exception){onStatus("Помилка завантаження Whisper: "+(e.message?:"невідома помилка"))}}}
 fun start(){if(running.get())return;if(!isModelReady()){onStatus("Спочатку завантаж модель Whisper (~150 МБ).");return};paused.set(false);running.set(true)
  thread(name="WhisperRecognition"){try{
   onStatus("Завантажую Whisper у пам’ять…");context=WhisperNative.init(modelFile.absolutePath);if(context==0L)error("Whisper не зміг відкрити модель")
   val min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);if(min<=0)error("Не вдалося створити буфер мікрофона")
   recorder=AudioRecord(MediaRecorder.AudioSource.MIC,RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(min,RATE*2))
   val mic=recorder!!;if(mic.state!=AudioRecord.STATE_INITIALIZED)error("Мікрофон не ініціалізовано");mic.startRecording();onStatus("Whisper слухає українську та угорську.")
   val chunk=ShortArray(3200)
   val phrase=ArrayList<Float>(RATE*18)
   val preRoll=ArrayDeque<Float>(RATE)
   var started=false;var silence=0;var chunks=0;var peak=0
   while(running.get()){
    if(paused.get()){Thread.sleep(80);continue}
    val read=mic.read(chunk,0,chunk.size);if(read<=0)continue
    var energy=0.0
    for(i in 0 until read)energy+=chunk[i].toDouble()*chunk[i].toDouble()
    val rms=sqrt(energy/read)
    for(i in 0 until read)if(kotlin.math.abs(chunk[i].toInt())>peak)peak=kotlin.math.abs(chunk[i].toInt())
    val voiced=rms>260.0
    if(!started){
     for(i in 0 until read){preRoll.addLast(chunk[i]/32768.0f);if(preRoll.size>RATE/2)preRoll.removeFirst()}
     if(voiced){started=true;phrase.addAll(preRoll);preRoll.clear();silence=0;chunks=phrase.size/3200}
    }else{
     for(i in 0 until read)phrase.add(chunk[i]/32768.0f)
     chunks++
     if(voiced)silence=0 else silence++
    }
    if(started&&(silence>=7||chunks>=150)){
     val trimSamples=if(silence>0)minOf(phrase.size,silence*read)else 0
     val usable=phrase.size-trimSamples
     val audio=if(usable>0)phrase.subList(0,usable).toFloatArray() else FloatArray(0)
     if(audio.size>=RATE*7/10){
      onStatus("Розпізнаю аудіо (${audio.size/RATE} с, пік $peak)…")
      // Підсилюємо тихий запис перед Whisper, не допускаючи цифрового кліпінгу.
      var audioPeak=0.0f
      for(sample in audio) audioPeak=maxOf(audioPeak,kotlin.math.abs(sample))
      val gain=if(audioPeak>0.0005f) (0.72f/audioPeak).coerceIn(1.0f,12.0f) else 1.0f
      val normalized=FloatArray(audio.size){i ->
       val sample=audio[i]
       if(kotlin.math.abs(sample)<0.0015f) 0.0f else (sample*gain).coerceIn(-0.98f,0.98f)
      }
      onStatus("Розпізнаю аудіо (${audio.size/RATE} с, пік $peak, підсилення ×${"%.1f".format(gain)})…")
      val spoken=WhisperNative.transcribe(context,normalized).trim()
      val lang=WhisperNative.detectedLanguage(context)
      if(spoken.isNotBlank()){paused.set(true);onPhrase(spoken,lang)}
      else onStatus("Whisper не розібрав запис. Спробуй коротшу фразу без довгих пауз.")
     }else onStatus("Фраза закоротка. Скажи кілька слів.")
     phrase.clear();preRoll.clear();started=false;silence=0;chunks=0;peak=0
    }
   }
  }catch(e:Exception){onStatus("Помилка Whisper: "+(e.message?:"невідома помилка"));running.set(false)}
  finally{try{recorder?.stop()}catch(_:Exception){};recorder?.release();recorder=null;if(context!=0L)WhisperNative.release(context);context=0L;onStatus("Whisper зупинено.")}
  }
 }
 fun pause(){paused.set(true)}
 fun resume(){if(running.get())paused.set(false)}
 fun stop(){paused.set(false);running.set(false);try{recorder?.stop()}catch(_:Exception){}}
}