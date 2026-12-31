#include "user_dictionary.h"
#include "search.h"
#include "spelling.h"
#include "internal.h"
#include <bit>
#include <span>
#include <cstring>
#include <stdexcept>

// pack.py, little endian. Android asset offsets need not be 8-byte aligned.
// APK assets are pinned by digest. CompiledBase validates private mappings
// before publishing them to any session.
struct Packed {
    using Word = userdict::Word;
    struct Layer {
        std::span<const Word> words;
        const char* pool;
        float penalty;
    };
    bool literal;
    std::vector<Layer> layers;
    Spelling spelling;
    static Layer parseLayer(const char* bytes, size_t size, float penalty) {
        uint32_t count;
        std::memcpy(&count, bytes+4, 4);
        if (std::memcmp(bytes, "FPY1", 4) || !count || count > (size-8)/sizeof(Word))
            throw std::runtime_error("dictionary version");
        std::span<const Word> words{reinterpret_cast<const Word*>(bytes+8), count};
        return {words, bytes+8+words.size_bytes(), penalty};
    }
    Packed(const char* bytes, size_t size, std::string_view table, bool nineKey, bool rawCodes)
        : literal(rawCodes), spelling(table, nineKey) {
        layers.push_back(parseLayer(bytes, size, 0.f));
    }
    void addLayer(const char* bytes, size_t size, float penalty) {
        auto layer = parseLayer(bytes, size, penalty);
        // Each standalone FPY1 normalizes priors against its own corpus total:
        //   min_prior = log(1 / total)
        // A small domain overlay has a much smaller total than the base dictionary,
        // artificially inflating every entry by log(base_total / overlay_total).
        // Shift overlay priors down to the base corpus scale, and for large real
        // base dictionaries cap the overlay ceiling below top-10% everyday base words
        // so domain overlays supplement missing terms without hijacking common words.
        if (!layers.empty() && !layers[0].words.empty() && !layer.words.empty()) {
            float baseMin = layers[0].words[0].prior;
            for (const auto& w : layers[0].words) {
                if (w.prior < baseMin) baseMin = w.prior;
            }
            float overlayMin = layer.words[0].prior;
            float overlayMax = layer.words[0].prior;
            for (const auto& w : layer.words) {
                if (w.prior < overlayMin) overlayMin = w.prior;
                if (w.prior > overlayMax) overlayMax = w.prior;
            }
            float scaleShift = std::max(0.f, overlayMin - baseMin);
            if (layers[0].words.size() >= 1000) {
                const float ceiling = baseMin + 6.0f;
                scaleShift = std::max(scaleShift, overlayMax - ceiling);
            }
            layer.penalty += scaleShift;
        }
        layers.push_back(layer);
    }
    static constexpr int bos = -1;
    int id(const Word&) const { return -1; }
    float score(int, int, const Word& w) const { return w.prior; }
    const char* text(const Word& w) const {
        const char* pool = layers[0].pool;
        if (layers.size() > 1) {
            const Word* ptr = &w;
            for (const auto& layer : layers) {
                const Word* base = layer.words.data();
                if (ptr >= base && ptr < base + layer.words.size()) {
                    pool = layer.pool;
                    break;
                }
            }
        }
        auto key = pool+w.key;
        return key + std::strlen(key) + 1;
    }
    template<class Visit>
    void groups(std::string_view keys, const std::vector<bool>& bounds, Visit visit, bool paging = false) const {
        for (const auto& layer : layers) {
            auto shifted = [&](size_t pos, auto first, auto last, float cost) {
                visit(pos, first, last, cost + layer.penalty);
            };
            if (spelling.empty()) matchGroups(layer.words, layer.pool, keys, bounds, shifted);
            else {
                spelling.matchGroups(layer.words, layer.pool, keys, bounds, shifted, paging);
                if (literal) matchGroups(layer.words, layer.pool, keys, bounds, [&](size_t pos, auto first, auto last, float cost) {
                    if (!first->starts) shifted(pos, first, last, cost);
                });
            }
        }
    }
    template<class Visit>
    void endingAt(std::string_view keys, const std::vector<bool>& bounds, Visit visit) const {
        groups(keys, bounds, [&](size_t pos, auto first, auto last, float cost) {
            for (int i = 0; first != last && i < 32; ++i) visit(pos, *first++, cost);
        });
    }
};

// Batch format, independent of the FPY1 file format. The header is followed by
// exactly length UTF-8 bytes. Headers after the first may be unaligned.
    struct Header {
        uint16_t keys, single;
        uint32_t length;
        float score;
    };
static void appendChoice(std::string& out, size_t consumed, float score, bool single, std::string_view text) {
    static_assert(sizeof(Header) == 12 && std::endian::native == std::endian::little);
    if (!consumed || consumed > 256 || text.empty() || text.size() > INT32_MAX)
        throw std::invalid_argument("candidate");
    const Header header{static_cast<uint16_t>(consumed), static_cast<uint16_t>(single),
                        static_cast<uint32_t>(text.size()), score};
    out.append(reinterpret_cast<const char*>(&header), sizeof(header));
    out.append(text);
}

struct fe_session {
    Packed dict;
    Search<Packed, true> session;
    std::string raw;
    std::string batch;
    std::vector<size_t> offsets;
    bool grouped = false;
    fe_session(const char* bytes, size_t size, std::string_view table, bool nineKey, bool literal)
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
        const size_t minPrefix = !dict.spelling.empty() ? session.coveredInitialSpan() : 0;
        session.menu([&](size_t n, const Path& path) {
            appendChoice(result, consumed(n), path.score, path.single, path.text);
        }, !dict.spelling.empty(), grouped ? 5 : 4, minPrefix);
        return result;
    }

    void reset() {
        while (!raw.empty()) {
            session.pop();
            raw.pop_back();
        }
        sent.clear();
        ranges = {};
        initialized = false;
        offsets.clear();
        batch.clear();
    }
};

int fe_validate(const void *data, size_t size) {
    return userdict::valid(static_cast<const char*>(data), size);
}

fe_session *open_verified(const void *data, size_t size, std::string_view table, unsigned flags) {
    if (!data || size < 8 || flags & ~(FE_T9 | FE_LITERAL | FE_GROUPED)) return nullptr;
    try {
        auto session = new fe_session(static_cast<const char*>(data), size, table,
                                      flags & FE_T9, flags & FE_LITERAL);
        session->grouped = flags & FE_GROUPED;
        return session;
    } catch (...) { return nullptr; }
}

fe_session *fe_open(const void *data, size_t size, const char *table, size_t length, unsigned flags) {
    if ((!table && length) || !fe_validate(data,size)) return nullptr;
    return open_verified(data, size, {table ? table : "", length}, flags);
}

int attach_verified(fe_session *session, const void *data, size_t size, float penalty) {
    if (!session || !data || size < 8 || !(penalty >= 0.f) || !std::isfinite(penalty)) return 0;
    try {
        session->reset();
        session->dict.addLayer(static_cast<const char*>(data), size, penalty);
        return 1;
    } catch (...) { return 0; }
}

int fe_attach_overlay(fe_session *session, const void *data, size_t size, float penalty) {
    if (!session || !fe_validate(data, size)) return 0;
    return attach_verified(session, data, size, penalty);
}

void fe_close(fe_session *session) { delete session; }

std::string_view fe_batch(const fe_session *s) { return s->batch; }

static int publish(fe_session *s, std::string batch) {
    s->batch = std::move(batch);
    for (size_t i = 0; i < s->batch.size();) {
        Header h;
        std::memcpy(&h, s->batch.data()+i, sizeof h);
        s->offsets.push_back(i);
        i += sizeof h + h.length;
    }
    return static_cast<int>(s->offsets.size());
}

int fe_query_grouped(fe_session *s, std::string_view keys, bool grouped) {
    if (!s || keys.size() > 256) return -1;
    s->offsets.clear();
    try { return publish(s, s->query(std::string(keys), grouped)); }
    catch (...) { s->offsets.clear(); return -1; }
}

int fe_query(fe_session *s, const char *keys, size_t length) {
    if (!s || (!keys && length)) return -1;
    return fe_query_grouped(s, {keys ? keys : "", length}, s->grouped);
}

int fe_next(fe_session *s) {
    if (!s) return -1;
    s->offsets.clear();
    try { return publish(s, s->more()); }
    catch (...) { s->offsets.clear(); return -1; }
}

int fe_get(const fe_session *s, size_t index, fe_candidate *out) {
    if (!s || !out || index >= s->offsets.size()) return 0;
    const char *p = s->batch.data()+s->offsets[index];
    Header h;
    std::memcpy(&h, p, sizeof h);
    *out = {p+sizeof h, h.length, h.keys, h.score, h.single};
    return 1;
}

CompileStatus compile_index(const fe_source *sources, size_t count, const char *syllables,
               size_t length, const char *destination) {
    if (!sources || !count || !syllables || !destination) return CompileStatus::Failed;
    try {
        userdict::Compiler compiler(std::string(syllables, length));
        for (bool missing : {false,true}) for (size_t i=0; i<count; ++i) {
            const auto& f = sources[i];
            if (!f.path || f.text < 0 || f.code < -1 || f.weight < -1) return CompileStatus::Failed;
            if (!missing && f.code < 0) continue;
            compiler.read({f.path, f.text, f.code, f.weight}, missing);
        }
        if (compiler.entries.empty()) return CompileStatus::Empty;
        compiler.write(destination);
        return CompileStatus::Ready;
    } catch (...) { return CompileStatus::Failed; }
}

int fe_compile(const fe_source *sources, size_t count, const char *syllables,
               size_t length, const char *destination) {
    return compile_index(sources, count, syllables, length, destination) == CompileStatus::Ready;
}
