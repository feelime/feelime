#include "internal.h"
#include <jni.h>
#include <memory>
#include <string>
#include <vector>
#include <stdexcept>

struct Decoder {
    fe_session *session = nullptr;
    jobject mapping = nullptr;
    std::vector<jobject> overlays;
    ~Decoder() { fe_close(session); }
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_createSpelling(JNIEnv* env, jobject, jobject buffer, jboolean nineKey, jboolean literal, jbyteArray mappings) {
    // An empty array selects literal spelling in the host replay.
    if (!buffer || !mappings) return 0;
    const auto* bytes = static_cast<const char*>(env->GetDirectBufferAddress(buffer));
    auto size = env->GetDirectBufferCapacity(buffer);
    if (!bytes || size < 8) return 0;
    try {
        std::string table(env->GetArrayLength(mappings), '\0');
        if (!table.empty()) env->GetByteArrayRegion(mappings, 0, table.size(), reinterpret_cast<jbyte*>(table.data()));
        if (env->ExceptionCheck()) return 0;
        auto decoder = std::make_unique<Decoder>();
        decoder->session = open_verified(bytes, size, table,
            (nineKey ? FE_T9 : 0) | (literal ? FE_LITERAL : 0));
        if (!decoder->session) return 0;
        decoder->mapping = env->NewGlobalRef(buffer);
        if (!decoder->mapping) return 0;
        return reinterpret_cast<jlong>(decoder.release());
    }
    catch (...) { return 0; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_decodeBatch(JNIEnv* env, jobject, jlong handle, jbyteArray keys, jboolean grouped) {
    if (!handle) return nullptr;
    try {
        auto decoder = reinterpret_cast<Decoder*>(handle);
        auto session = decoder->session;
        if (keys) {
            std::string next(env->GetArrayLength(keys), '\0');
            env->GetByteArrayRegion(keys, 0, next.size(), reinterpret_cast<jbyte*>(next.data()));
            if (env->ExceptionCheck()) return nullptr;
            if (fe_query_grouped(session, next, grouped) < 0) return nullptr;
        } else if (fe_next(session) < 0) return nullptr;
        auto result = fe_batch(session);
        // NewStringUTF uses modified UTF-8, incompatible with non-BMP characters.
        auto out = env->NewByteArray(result.size());
        if (out) env->SetByteArrayRegion(out, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return out;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_attachOverlay(JNIEnv* env, jobject, jlong handle, jobject buffer, jfloat penalty) {
    if (!handle || !buffer) return JNI_FALSE;
    const auto* bytes = static_cast<const char*>(env->GetDirectBufferAddress(buffer));
    auto size = env->GetDirectBufferCapacity(buffer);
    if (!bytes || size < 8) return JNI_FALSE;
    try {
        auto decoder = reinterpret_cast<Decoder*>(handle);
        if (!attach_verified(decoder->session, bytes, size, penalty)) return JNI_FALSE;
        jobject ref = env->NewGlobalRef(buffer);
        if (!ref) return JNI_FALSE;
        decoder->overlays.push_back(ref);
        return JNI_TRUE;
    } catch (...) { return JNI_FALSE; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_destroy(JNIEnv* env, jobject, jlong handle) {
    if (!handle) return;
    auto decoder = reinterpret_cast<Decoder*>(handle);
    for (jobject ref : decoder->overlays) env->DeleteGlobalRef(ref);
    env->DeleteGlobalRef(decoder->mapping);
    delete decoder;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_feelime_ime_engine_CompiledBase_validate(JNIEnv* env, jobject, jobject buffer) {
    if (!buffer) return false;
    auto size = env->GetDirectBufferCapacity(buffer);
    return size > 0 && fe_validate(static_cast<const char*>(env->GetDirectBufferAddress(buffer)),size);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_feelime_ime_engine_CompiledBase_compile(JNIEnv* env, jobject, jobjectArray inputs,
        jintArray columns, jbyteArray syllables, jbyteArray destination) {
    try {
        if (!inputs || !columns || !syllables || !destination) return false;
        auto count = env->GetArrayLength(inputs);
        if (count <= 0 || env->GetArrayLength(columns)/3 != count) return false;
        std::vector<jint> fields(count*3);
        env->GetIntArrayRegion(columns,0,fields.size(),fields.data());
        if (env->ExceptionCheck()) return false;
        auto read = [&](jbyteArray input) {
            std::string data(env->GetArrayLength(input),0);
            env->GetByteArrayRegion(input,0,data.size(),reinterpret_cast<jbyte*>(data.data()));
            if (env->ExceptionCheck()) throw std::runtime_error("byte array");
            return data;
        };
        auto table = read(syllables);
        std::vector<std::string> paths(count);
        std::vector<fe_source> sources(count);
        for (int i=0; i<count; ++i) {
            auto path = static_cast<jbyteArray>(env->GetObjectArrayElement(inputs,i));
            if (!path) return false;
            paths[i] = read(path);
            env->DeleteLocalRef(path);
            sources[i] = {paths[i].c_str(),fields[3*i],fields[3*i+1],fields[3*i+2]};
        }
        return static_cast<jint>(compile_index(sources.data(), sources.size(), table.data(),
                                               table.size(), read(destination).c_str()));
    } catch (...) { return false; }
}
