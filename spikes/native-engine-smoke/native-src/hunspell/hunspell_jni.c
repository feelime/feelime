// JNI for the existing Hunspell C ABI. No C++ types or allocators cross libraries.
#include <jni.h>
#include <stdint.h>
#include <string.h>

extern void *feelime_hunspell_create(const char *, const char *);
extern void feelime_hunspell_destroy(void *);
extern int feelime_hunspell_spell(void *, const char *);
extern int feelime_hunspell_suggest(void *, const char *, char *, size_t);

#define JNI_METHOD(name) Java_com_feelime_ime_nativeengine_HunspellNative_##name

JNIEXPORT jlong JNICALL JNI_METHOD(create)(JNIEnv *env, jclass cls, jstring aff, jstring dic) {
    const char *a = (*env)->GetStringUTFChars(env, aff, NULL);
    if (!a) return 0;
    const char *d = (*env)->GetStringUTFChars(env, dic, NULL);
    void *handle = NULL;
    if (d) {
        handle = feelime_hunspell_create(a, d);
        (*env)->ReleaseStringUTFChars(env, dic, d);
    }
    (*env)->ReleaseStringUTFChars(env, aff, a);
    return (jlong)(intptr_t)handle;
}

JNIEXPORT void JNICALL JNI_METHOD(destroy)(JNIEnv *env, jclass cls, jlong handle) {
    feelime_hunspell_destroy((void *)(intptr_t)handle);
}

// Words and suggestions use standard UTF-8, including supplementary characters.
static jbyte *word_bytes(JNIEnv *env, jbyteArray word) {
    jsize n = (*env)->GetArrayLength(env, word);
    if (n < 1) return NULL;
    jbyte *bytes = (*env)->GetByteArrayElements(env, word, NULL);
    if (bytes && memchr(bytes, 0, n) != bytes + n - 1) {
        (*env)->ReleaseByteArrayElements(env, word, bytes, JNI_ABORT);
        return NULL;
    }
    return bytes;
}

JNIEXPORT jint JNICALL JNI_METHOD(spellUtf8)(JNIEnv *env, jclass cls, jlong handle, jbyteArray word) {
    jbyte *bytes = word_bytes(env, word);
    if (!bytes) return -1;
    int result = feelime_hunspell_spell((void *)(intptr_t)handle, (const char *)bytes);
    (*env)->ReleaseByteArrayElements(env, word, bytes, JNI_ABORT);
    return result;
}

JNIEXPORT jbyteArray JNICALL JNI_METHOD(suggestUtf8)(JNIEnv *env, jclass cls, jlong handle, jbyteArray word) {
    jbyte *bytes = word_bytes(env, word);
    if (!bytes) return NULL;
    char output[16384];
    int count = feelime_hunspell_suggest((void *)(intptr_t)handle, (const char *)bytes, output, sizeof(output));
    (*env)->ReleaseByteArrayElements(env, word, bytes, JNI_ABORT);
    if (count <= 0) return NULL;
    jsize length = (jsize)strnlen(output, sizeof(output));
    jbyteArray result = (*env)->NewByteArray(env, length);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, length, (const jbyte *)output);
    return result;
}
