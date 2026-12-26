#include "user_dictionary.h"
#include "search.h"
#include "spelling.h"
#include <jni.h>
#include <span>
#include <cstring>
#include <stdexcept>

// pack.py, little endian. Android asset offsets need not be 8-byte aligned.
// APK assets are pinned by digest. CompiledBase validates private mappings
// before publishing them to any session.
struct Packed {
    using Word = userdict::Word;
    bool literal;
    std::span<const Word> words;
    const char* pool;
    Spelling spelling;
    Packed(const char* bytes, size_t size, std::string_view table, bool nineKey, bool rawCodes)
        : literal(rawCodes), spelling(table, nineKey) {
        uint32_t count;
        std::memcpy(&count, bytes+4, 4);
        if (std::memcmp(bytes, "FPY1", 4) || !count || count > (size-8)/sizeof(Word))
            throw std::runtime_error("dictionary version");
        words = {reinterpret_cast<const Word*>(bytes+8), count};
        pool = bytes+8+words.size_bytes();
    }
    static constexpr int bos = -1;
    int id(const Word&) const { return -1; }
    float score(int, int, const Word& w) const { return w.prior; }
    const char* text(const Word& w) const {
        auto key = pool+w.key;
        return key + std::strlen(key) + 1;
    }
    template<class Visit>
    void endingAt(std::string_view keys, const std::vector<bool>& bounds, Visit visit) const {
        if (spelling.empty()) match(words, pool, keys, bounds, visit);
        else {
            spelling.matchWords(words, pool, keys, bounds, visit);
            if (literal) match(words, pool, keys, bounds, [&](size_t pos, const Word& w) {
                if (!w.starts) visit(pos, w);
            });
        }
    }
};

struct Decoder {
    Packed dict;
    Search<Packed, true> session;
    std::string raw;
    jobject mapping = nullptr;
    Decoder(const char* bytes, size_t size, std::string_view table, bool nineKey, bool literal)
        : dict(bytes, size, table, nineKey, literal), session(dict) {}

    std::string query(const std::string& next, bool grouped) {
        size_t keep = 0;
        while (keep < raw.size() && keep < next.size() && raw[keep] == next[keep]) ++keep;
        while (raw.size() > keep) {
            session.pop();
            raw.pop_back();
        }
        for (size_t i = keep; i < next.size(); ++i) {
            if (!session.push(next[i], !dict.spelling.empty())) throw std::invalid_argument("key");
            raw += next[i];
        }
        std::string result;
        session.menu([&](size_t n, const Path& path) {
            size_t consumed = 0;
            while (n) if (raw[consumed++] != '\'') --n;
            if (consumed < raw.size() && raw[consumed] == '\'') ++consumed;
            result += std::to_string(consumed) + "\t" + std::to_string(path.score) +
                      (path.single ? "\t1\t" : "\t0\t") + path.text + "\n";
        }, !dict.spelling.empty(), grouped ? 5 : 4);
        return result;
    }
};

extern "C" JNIEXPORT jlong JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_createSpelling(JNIEnv* env, jobject, jobject buffer, jboolean nineKey, jboolean literal, jbyteArray mappings) {
    const auto* bytes = static_cast<const char*>(env->GetDirectBufferAddress(buffer));
    auto size = env->GetDirectBufferCapacity(buffer);
    if (!bytes || size < 8) return 0;
    try {
        std::string table(env->GetArrayLength(mappings), '\0');
        if (!table.empty()) env->GetByteArrayRegion(mappings, 0, table.size(), reinterpret_cast<jbyte*>(table.data()));
        if (env->ExceptionCheck()) return 0;
        auto decoder = std::make_unique<Decoder>(bytes, size, table, nineKey, literal);
        decoder->mapping = env->NewGlobalRef(buffer);
        if (!decoder->mapping) return 0;
        return reinterpret_cast<jlong>(decoder.release());
    }
    catch (...) { return 0; }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_decodeKeys(JNIEnv* env, jobject, jlong handle, jbyteArray keys, jboolean grouped) {
    try {
        std::string next(env->GetArrayLength(keys), '\0');
        env->GetByteArrayRegion(keys, 0, next.size(), reinterpret_cast<jbyte*>(next.data()));
        if (env->ExceptionCheck()) return nullptr;
        auto result = reinterpret_cast<Decoder*>(handle)->query(next, grouped);
        // NewStringUTF uses modified UTF-8, incompatible with non-BMP characters.
        auto out = env->NewByteArray(result.size());
        if (out) env->SetByteArrayRegion(out, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return out;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_destroy(JNIEnv* env, jobject, jlong handle) {
    auto decoder = reinterpret_cast<Decoder*>(handle);
    env->DeleteGlobalRef(decoder->mapping);
    delete decoder;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_feelime_ime_engine_CompiledBase_validate(JNIEnv* env, jobject, jobject buffer) {
    auto size = env->GetDirectBufferCapacity(buffer);
    return size > 0 && userdict::valid(static_cast<const char*>(env->GetDirectBufferAddress(buffer)),size);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_feelime_ime_engine_CompiledBase_compile(JNIEnv* env, jobject, jobjectArray inputs,
        jintArray columns, jbyteArray syllables, jbyteArray destination) {
    try {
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
        userdict::Compiler compiler(read(syllables));
        // Open one private file at a time. The largest permitted archive
        // would otherwise retain 150 MiB of source mappings until a Java GC.
        for (bool missing : {false,true}) for (int i=0; i<count; ++i) {
            if (!missing && fields[3*i+1] < 0) continue;
            auto path = static_cast<jbyteArray>(env->GetObjectArrayElement(inputs,i));
            if (!path) return false;
            compiler.read({read(path),fields[3*i],fields[3*i+1],fields[3*i+2]},missing);
            env->DeleteLocalRef(path);
        }
        compiler.write(read(destination));
        return true;
    } catch (...) { return false; }
}
