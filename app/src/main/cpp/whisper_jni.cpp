#include <jni.h>
#include <string>
#include "whisper.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_alonushka_translator_WhisperNative_init(JNIEnv* e, jobject, jstring path) {
    const char* p = e->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context* c = whisper_init_from_file_with_params(p, cp);
    e->ReleaseStringUTFChars(path, p);
    return (jlong)c;
}

static std::string run_decode(whisper_context* c, const float* audio, int n, const char* lang, bool detect) {
    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = 6;
    p.language = lang;
    // `detect_language=true` makes whisper_full return immediately after language ID,
    // without running transcription. `language="auto"` already detects language
    // and continues decoding when this flag is false.
    p.detect_language = false;
    p.translate = false;
    p.no_context = true;
    p.single_segment = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.print_special = false;
    p.suppress_blank = false;
    p.suppress_nst = false;
    // Do not discard quiet speech or low-confidence words too aggressively.
    p.no_speech_thold = 1.0f;
    p.logprob_thold = -2.0f;
    int rc = whisper_full(c, p, audio, n);
    if (rc != 0) return "";
    std::string out;
    for (int i = 0; i < whisper_full_n_segments(c); ++i) {
        const char* part = whisper_full_get_segment_text(c, i);
        if (part) out += part;
    }
    return out;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_alonushka_translator_WhisperNative_transcribe(JNIEnv* e, jobject, jlong h, jfloatArray a) {
    whisper_context* c = (whisper_context*)h;
    if (!c) return e->NewStringUTF("");
    jfloat* d = e->GetFloatArrayElements(a, nullptr);
    jsize n = e->GetArrayLength(a);
    // One decoding pass only: retrying the same long recording in three modes
    // multiplied latency without improving most successful recognitions.
    std::string out = run_decode(c, d, n, "auto", true);
    e->ReleaseFloatArrayElements(a, d, JNI_ABORT);
    return e->NewStringUTF(out.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_alonushka_translator_WhisperNative_detectedLanguage(JNIEnv* e, jobject, jlong h) {
    whisper_context* c = (whisper_context*)h;
    if (!c) return e->NewStringUTF("");
    const char* s = whisper_lang_str(whisper_full_lang_id(c));
    return e->NewStringUTF(s ? s : "");
}

extern "C" JNIEXPORT void JNICALL
Java_com_alonushka_translator_WhisperNative_release(JNIEnv*, jobject, jlong h) {
    if (h) whisper_free((whisper_context*)h);
}