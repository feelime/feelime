#pragma once
#include <algorithm>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

template<class Entries, class Visit>
static void matchGroups(const Entries& entries, const char* pool, std::string_view keys, const std::vector<bool>& boundary, Visit visit) {
    auto lo = entries.begin(), hi = entries.end();
    uint64_t required = 0;
    for (size_t n = 1; n <= std::min<size_t>(keys.size(), 63); ++n) {
        size_t start = keys.size() - n;
        required = (required << 1) | boundary[start];
        auto ch = [&](const auto& e) { return pool[e.key + n-1]; };
        char c = keys[start];
        lo = std::lower_bound(lo, hi, c, [&](const auto& e, char x) { return ch(e) < x; });
        hi = std::upper_bound(lo, hi, c, [&](char x, const auto& e) { return x < ch(e); });
        if (lo == hi) break;
        while (lo != hi && pool[lo->key+n] == 0) {
            auto first = lo;
            uint64_t group = lo->starts;
            do { ++lo; } while (lo != hi && pool[lo->key+n] == 0 && lo->starts == group);
            if ((required & group) == required) visit(start, first, lo, 0.f);
        }
    }
}

template<class Entries, class Visit>
static void match(const Entries& entries, const char* pool, std::string_view keys, const std::vector<bool>& boundary, Visit visit) {
    matchGroups(entries, pool, keys, boundary, [&](size_t pos, auto first, auto last, float) {
        for (int i = 0; first != last && i < 32; ++i) visit(pos, *first++);
    });
}

struct Path {
    float score;
    int a, b;
    std::string text;
    bool single = false;
};

template<class Dictionary, bool unigram = false>
class Search {
    using Entry = typename Dictionary::Word;
    const Dictionary& dict;
    std::string keys;
    std::vector<bool> boundary{false};
    std::vector<std::vector<Path>> columns{{{0, -1, Dictionary::bos, ""}}};

    void extend() {
        // A unigram adds a constant to every sorted path in a column.
        // Put only its best path in the heap and advance that column lazily.
        // Context-dependent scores still require comparing all parents.
        struct Edge {
            float score, delta;
            const Path *parent, *end;
            const Entry* word;
            size_t order;
            bool operator<(const Edge& other) const {
                return score == other.score ? order > other.order : score < other.score;
            }
        };
        std::vector<Edge> edges;
        dict.endingAt(keys, boundary, [&](size_t pos, const Entry& w, float cost = 0) {
            const auto& parents = columns[pos];
            for (const auto& p : parents) {
                float delta = dict.score(p.a, p.b, w) - cost;
                edges.push_back({p.score + delta, delta, &p, parents.data()+parents.size(), &w, edges.size()});
                if constexpr (unigram) break;
            }
        });
        std::make_heap(edges.begin(), edges.end());
        std::vector<Path> beam;
        while (!edges.empty()) {
            std::pop_heap(edges.begin(), edges.end());
            auto e = edges.back();
            edges.pop_back();
            auto text = e.parent->text + dict.text(*e.word);
            if (std::none_of(beam.begin(), beam.end(), [&](const Path& p) { return p.text == text; })) {
                beam.push_back({e.score, e.parent->b, dict.id(*e.word), std::move(text), e.parent->text.empty()});
                if (beam.size() == 24) break;
            }
            if constexpr (unigram) {
                if (++e.parent != e.end) {
                    e.score = e.parent->score + e.delta;
                    edges.push_back(e);
                    std::push_heap(edges.begin(), edges.end());
                }
            }
        }
        columns.push_back(std::move(beam));
    }
public:
    explicit Search(const Dictionary& lex) : dict(lex) {}
    bool push(char key, bool mapped = false) {
        if (key == '\'') {
            if (keys.empty() || boundary.back()) return false;
            boundary.back() = true;
        } else {
            if (((key < 'a' || key > 'z') && !(mapped && (key == ';' || key == 'X' || (key >= '2' && key <= '9')))) || keys.size() == 256) return false;
            keys += key;
            boundary.push_back(false);
            extend();
        }
        return true;
    }
    bool pop() {
        if (keys.empty()) return false;
        if (boundary.back()) boundary.back() = false;
        else {
            keys.pop_back();
            boundary.pop_back();
            columns.pop_back();
        }
        return true;
    }
    // Return complete suggestions and selectable shorter prefixes.
    template<class Visit>
    void menu(Visit visit, bool mapped = false, size_t leading = 4, size_t minPrefix = 0) const {
        size_t n = covered();
        if (!n) return;
        const auto& full = columns[n];
        // Keep exact full-length dictionary words ahead of partial prefixes
        // so common homophones ranked #5..#10 are not buried past single chars.
        size_t lead = std::min(leading, full.size());
        const size_t exactCap = std::min<size_t>(10, full.size());
        if (lead > 0 && full[0].single) {
            while (lead < exactCap && full[lead].single) ++lead;
        }
        for (size_t i = 0; i < lead; ++i)
            visit(n, full[i]);
        // With abbreviations, the longest prefix may end on a partial
        // syllable. Give an exact prefix a chance on the first page.
        std::vector<std::pair<size_t, const Path*>> prefixes;
        for (size_t j = n - 1; j > 0; --j) {
            for (const auto& p : columns[j]) {
                if (!p.single) continue;
                prefixes.emplace_back(j, &p);
                if (!mapped && prefixes.size() == 6) break;
            }
            if (!mapped && prefixes.size() == 6) break;
        }
        if (mapped) std::stable_sort(prefixes.begin(), prefixes.end(), [&](auto x, auto y) {
            const bool xv = !minPrefix || x.first >= minPrefix;
            const bool yv = !minPrefix || y.first >= minPrefix;
            if (xv != yv) return xv;
            return x.second->score > y.second->score;
        });
        std::vector<std::string_view> shown;
        for (auto [length, path] : prefixes) {
            // "zh" and "z" can produce the same prefix. Prefer the higher
            // score, or the longer original span for an equal score.
            if (mapped && (std::find(shown.begin(), shown.end(), path->text) != shown.end() ||
                std::any_of(full.begin(), full.end(), [&](const Path& item) { return item.text == path->text; })))
                continue;
            visit(length, *path);
            shown.push_back(path->text);
            if (shown.size() == 6) break;
        }
        for (size_t i = lead; i < full.size(); ++i) visit(n, full[i]);
    }
    size_t covered() const {
        size_t n = keys.size();
        while (n && columns[n].empty()) --n;
        return n;
    }
    size_t coveredInitialSpan() const {
        size_t n = covered();
        if (!n) return 0;
        return dict.spelling.initialSpan(std::string_view(keys).substr(0, n), boundary);
    }
    template<class Visit>
    size_t coveredGroups(Visit visit, bool initial = false) const {
        auto prefix = std::string_view(keys).substr(0, covered());
        if (initial) prefix = prefix.substr(0, dict.spelling.initialSpan(prefix, boundary));
        if (!prefix.empty()) dict.groups(prefix, boundary, visit, true);
        return prefix.size();
    }
    std::string pending() const { return keys.substr(covered()); }
    const std::vector<Path>& candidates() const {
        static const std::vector<Path> empty;
        const size_t n = covered();
        return n ? columns[n] : empty;
    }
};
