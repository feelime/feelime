#include "search.h"
#include "spelling.h"
#include <jni.h>
#include <span>
#include <cstring>
#include <stdexcept>

// pack.py, little endian. Android asset offsets need not be 8-byte aligned.
// The caller verifies the entire immutable mapping against a pinned digest.
struct Packed {
    struct __attribute__((packed)) Word {
        uint64_t starts;
        uint32_t key;
        float prior;
    };
    static_assert(sizeof(Word) == 16 && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__);
    std::span<const Word> words;
    const char* pool;
    Spelling spelling;
    Packed(const char* bytes, std::string_view table, bool nineKey) : spelling(table, nineKey) {
        uint32_t count;
        std::memcpy(&count, bytes+4, 4);
        if (std::memcmp(bytes, "FPY1", 4) || count != 654012)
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
        else spelling.matchWords(words, pool, keys, bounds, visit);
    }
};

struct Decoder {
    Packed dict;
    Search<Packed, true> session;
    std::string raw;
    Decoder(const char* bytes, std::string_view table, bool nineKey) : dict(bytes, table, nineKey), session(dict) {}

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
Java_com_feelime_ime_engine_PinyinDecoder_createSpelling(JNIEnv* env, jobject, jobject buffer, jboolean nineKey, jbyteArray mappings) {
    const auto* bytes = static_cast<const char*>(env->GetDirectBufferAddress(buffer));
    if (!bytes || env->GetDirectBufferCapacity(buffer) != 25022463) return 0;
    try {
        std::string table(env->GetArrayLength(mappings), '\0');
        if (!table.empty()) env->GetByteArrayRegion(mappings, 0, table.size(), reinterpret_cast<jbyte*>(table.data()));
        if (env->ExceptionCheck()) return 0;
        return reinterpret_cast<jlong>(new Decoder(bytes, table, nineKey));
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
Java_com_feelime_ime_engine_PinyinDecoder_destroy(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Decoder*>(handle);
}
