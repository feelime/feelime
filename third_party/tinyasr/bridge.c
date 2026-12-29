#include <jni.h>
#include <string.h>
#include <time.h>
#include "tinyasr.h"

#define JNI(name) JNICALL Java_com_feelime_ime_TinyNative_##name
#define ENV JNIEnv *env, jobject self

static double now(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec / 1e9;
}

static void fail(JNIEnv *env, const char *message) {
    jclass cls = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (cls) (*env)->ThrowNew(env, cls, message);
}

JNIEXPORT jlong JNI(load)(ENV, jstring path, jstring vad) {
    char err[512] = {0};
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return 0;
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    tinyasr_models *m = v ? tinyasr_load_file(p, v, err, sizeof err) : NULL;
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (!v) return 0;
    (*env)->ReleaseStringUTFChars(env, vad, v);
    if (!m) fail(env, err);
    else tinyasr_set_threads(m, 2);
    return (jlong)m;
}

JNIEXPORT jlong JNI(start)(ENV, jlong model, jstring language) {
    char err[512] = {0};
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    tinyasr_session *s = tinyasr_session_new((tinyasr_models *)model, lang, now, 4, 1, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!s) fail(env, err);
    return (jlong)s;
}

static jbyteArray utf8(JNIEnv *env, const char *json) {
    jsize n = (jsize)strlen(json);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)json);
    return out;
}

JNIEXPORT jbyteArray JNI(decode)(ENV, jlong session, jfloatArray samples) {
    tinyasr_session *s = (tinyasr_session *)session;
    const char *json;
    if (samples) {
        jsize n = (*env)->GetArrayLength(env, samples);
        float *pcm = (*env)->GetFloatArrayElements(env, samples, NULL);
        if (!pcm) return NULL;
        json = tinyasr_session_push(s, pcm, n);
        (*env)->ReleaseFloatArrayElements(env, samples, pcm, JNI_ABORT);
    } else {
        json = tinyasr_session_finish(s);
    }
    if (!json) {
        fail(env, "TinyASR decode failed");
        return NULL;
    }
    return utf8(env, json);
}

JNIEXPORT jlong JNI(startFile)(ENV, jlong model, jstring language) {
    char err[512] = {0};
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    tinyasr_file *f = tinyasr_file_new((tinyasr_models *)model, lang, 4, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!f) fail(env, err);
    return (jlong)f;
}

JNIEXPORT void JNI(pushFile)(ENV, jlong file, jfloatArray samples) {
    tinyasr_file *f = (tinyasr_file *)file;
    if (!samples) {
        tinyasr_file_finish(f);
        return;
    }
    jsize n = (*env)->GetArrayLength(env, samples);
    float *pcm = (*env)->GetFloatArrayElements(env, samples, NULL);
    if (!pcm) return;
    tinyasr_file_push(f, pcm, n);
    (*env)->ReleaseFloatArrayElements(env, samples, pcm, JNI_ABORT);
}

JNIEXPORT jbyteArray JNI(nextFile)(ENV, jlong file) {
    const char *json = tinyasr_file_next((tinyasr_file *)file);
    return json ? utf8(env, json) : NULL;
}

JNIEXPORT void JNI(endFile)(ENV, jlong file) { tinyasr_file_free((tinyasr_file *)file); }
JNIEXPORT void JNI(end)(ENV, jlong s) { tinyasr_session_free((tinyasr_session *)s); }
JNIEXPORT void JNI(unload)(ENV, jlong m) { tinyasr_free((tinyasr_models *)m); }
