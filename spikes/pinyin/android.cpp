#include "user_dictionary.h"
#include "search.h"
#include "spelling.h"
#include <jni.h>
#include <bit>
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
    void groups(std::string_view keys, const std::vector<bool>& bounds, Visit visit, bool paging = false) const {
        if (spelling.empty()) matchGroups(words, pool, keys, bounds, visit);
        else {
            spelling.matchGroups(words, pool, keys, bounds, visit, paging);
            if (literal) matchGroups(words, pool, keys, bounds, [&](size_t pos, auto first, auto last, float cost) {
                if (!first->starts) visit(pos, first, last, cost);
            });
        }
    }
    template<class Visit>
    void endingAt(std::string_view keys, const std::vector<bool>& bounds, Visit visit) const {
        groups(keys, bounds, [&](size_t pos, auto first, auto last, float cost) {
            for (int i = 0; first != last && i < 32; ++i) visit(pos, *first++, cost);
        });
    }
};

// JNI only, independent of the FPY1 file format. The header is followed by
// exactly length UTF-8 bytes. Headers after the first may be unaligned.
static void appendChoice(std::string& out, size_t consumed, float score, bool single, std::string_view text) {
    struct Header {
        uint16_t keys, single;
        uint32_t length;
        float score;
    };
    static_assert(sizeof(Header) == 12 && std::endian::native == std::endian::little);
    if (!consumed || consumed > 256 || text.empty() || text.size() > INT32_MAX)
        throw std::invalid_argument("candidate");
    const Header header{static_cast<uint16_t>(consumed), static_cast<uint16_t>(single),
                        static_cast<uint32_t>(text.size()), score};
    out.append(reinterpret_cast<const char*>(&header), sizeof(header));
    out.append(text);
}

struct Decoder {
    Packed dict;
    Search<Packed, true> session;
    std::string raw;
    jobject mapping = nullptr;
    Decoder(const char* bytes, size_t size, std::string_view table, bool nineKey, bool literal)
        : dict(bytes, size, table, nineKey, literal), session(dict) {}

    // Each matching FPY1 range is already sorted by descending prior.
    // Keep one cursor per range, including when several T9 syllables match.
    struct Range {
        const Packed::Word *word, *end;
        float cost;
        float score() const { return word->prior - cost; }
        bool operator<(const Range& other) const {
            return score() == other.score() ? word > other.word : score() < other.score();
        }
    };
    std::priority_queue<Range> ranges;
    bool initialized = false;
    bool initial = false;
    size_t span = 0;
    std::unordered_set<std::string_view> sent;

    size_t consumed(size_t n) const {
        size_t i = 0;
        while (n) if (raw[i++] != '\'') --n;
        return i + (i < raw.size() && raw[i] == '\'');
    }

    void beginRanges(bool prefix) {
        initial = prefix;
        sent.clear();
        if (!prefix) for (const auto& path : session.candidates()) sent.insert(path.text);
        std::unordered_set<const Packed::Word*> added;
        span = consumed(session.coveredGroups([&](size_t pos, auto first, auto last, float cost) {
            // Spelling visits cheaper aliases first. Never offer a multi-
            // syllable abbreviation as a reading of the initial syllable.
            if (!pos && (!prefix || first->starts <= 1) && added.insert(&*first).second)
                ranges.push({&*first, &*first + (last-first), cost});
        }, prefix));
    }

    std::string more() {
        if (!initialized) {
            beginRanges(false);
            initialized = true;
        }
        std::string result;
        for (int i = 0; i < 32;) {
            if (ranges.empty()) {
                // An empty batch signals exhaustion. Skip directly to the
                // prefix if all complete matches were already displayed.
                if (initial || i || !span) break;
                beginRanges(true);
                if (ranges.empty()) break;
            }
            auto r = ranges.top();
            ranges.pop();
            const auto text = dict.text(*r.word);
            if (sent.insert(text).second) {
                appendChoice(result, span, r.score(), true, text);
                ++i;
            }
            if (++r.word != r.end) ranges.push(r);
        }
        return result;
    }

    std::string query(const std::string& next, bool grouped) {
        if (initialized) {
            sent.clear();
            ranges = {};
            initialized = false;
        }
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
        if (!next.empty()) result.reserve(1024);
        session.menu([&](size_t n, const Path& path) {
            appendChoice(result, consumed(n), path.score, path.single, path.text);
        }, !dict.spelling.empty(), grouped ? 5 : 4);
        return result;
    }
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
        auto decoder = std::make_unique<Decoder>(bytes, size, table, nineKey, literal);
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
        std::string result;
        if (keys) {
            std::string next(env->GetArrayLength(keys), '\0');
            env->GetByteArrayRegion(keys, 0, next.size(), reinterpret_cast<jbyte*>(next.data()));
            if (env->ExceptionCheck()) return nullptr;
            result = decoder->query(next, grouped);
        } else result = decoder->more();
        // NewStringUTF uses modified UTF-8, incompatible with non-BMP characters.
        auto out = env->NewByteArray(result.size());
        if (out) env->SetByteArrayRegion(out, 0, result.size(), reinterpret_cast<const jbyte*>(result.data()));
        return out;
    } catch (...) { return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_com_feelime_ime_engine_PinyinDecoder_destroy(JNIEnv* env, jobject, jlong handle) {
    if (!handle) return;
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
