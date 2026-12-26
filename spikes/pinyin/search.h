#pragma once
#include <algorithm>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

template<class Entries, class Visit>
static void match(const Entries& entries, const char* pool, std::string_view keys, const std::vector<bool>& boundary, Visit visit) {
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
        uint64_t group = 0;
        int count = 0;
        while (lo != hi && pool[lo->key+n] == 0) {
            const auto& e = *lo++;
            if (e.starts != group) { group = e.starts; count = 0; }
            if ((required & group) == required && ++count <= 32) visit(start, e);
        }
    }
}

struct Path {
    float score;
    int a, b;
    std::string text;
    bool single = false;
};

template<class Dictionary>
class Search {
    using Entry = typename Dictionary::Word;
    const Dictionary& dict;
    std::string keys;
    std::vector<bool> boundary{false};
    std::vector<std::vector<Path>> columns{{{0, -1, Dictionary::bos, ""}}};

    void extend() {
        struct Edge { float score; const Path* parent; const Entry* word; };
        std::vector<Edge> edges;
        dict.endingAt(keys, boundary, [&](size_t pos, const Entry& w, float cost = 0) {
            for (const auto& p : columns[pos]) {
                float delta = dict.score(p.a, p.b, w);
                edges.push_back({p.score + delta - cost, &p, &w});
            }
        });
        std::stable_sort(edges.begin(), edges.end(),
                         [](auto x, auto y) { return x.score > y.score; });
        std::vector<Path> beam;
        for (auto e : edges) {
            auto text = e.parent->text + dict.text(*e.word);
            if (std::any_of(beam.begin(), beam.end(),
                            [&](const Path& p) { return p.text == text; })) continue;
            beam.push_back({e.score, e.parent->b, dict.id(*e.word), std::move(text), e.parent->text.empty()});
            if (beam.size() == 24) break;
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
            if (((key < 'a' || key > 'z') && !(mapped && key == ';')) || keys.size() == 256) return false;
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
    void menu(Visit visit, bool mapped = false) const {
        size_t n = covered();
        if (!n) return;
        const auto& full = columns[n];
        for (size_t i = 0; i < std::min<size_t>(4, full.size()); ++i)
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
        if (mapped) std::stable_sort(prefixes.begin(), prefixes.end(), [](auto x, auto y) {
            return x.second->score > y.second->score;
        });
        for (size_t i = 0; i < std::min<size_t>(6, prefixes.size()); ++i)
            visit(prefixes[i].first, *prefixes[i].second);
        for (size_t i = 4; i < full.size(); ++i) visit(n, full[i]);
    }
    size_t covered() const {
        size_t n = keys.size();
        while (n && columns[n].empty()) --n;
        return n;
    }
    std::string pending() const { return keys.substr(covered()); }
    const std::vector<Path>& candidates() const {
        static const std::vector<Path> empty;
        const size_t n = covered();
        return n ? columns[n] : empty;
    }
};
