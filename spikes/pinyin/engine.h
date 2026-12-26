#pragma once
#include "model.h"
#include <algorithm>
#include <cmath>
#include <sstream>
#include <tuple>

struct Entry {
    uint64_t starts;
    uint32_t key, text;
    float prior, reading;
    int id;
};

class Lexicon {
    std::string pool;
    std::vector<Entry> entries;
public:
    const Model* model;
    Lexicon(std::istream& input, const Model* lm) : model(lm) {
        std::string row, key, word, previous;
        entries.reserve(660000);
        pool.reserve(16000000);
        while (std::getline(input, row)) {
            std::istringstream fields(row);
            Entry e{};
            if (!(fields >> key >> e.starts >> word >> e.prior >> e.reading) ||
                key.size() > 63 || key < previous || !(e.starts & 1) ||
                (e.starts >> key.size()) || !std::isfinite(e.prior) ||
                !std::isfinite(e.reading) || pool.size()+row.size()+2 > UINT32_MAX)
                throw std::runtime_error("bad lexicon row");
            previous = key;
            e.id = lm ? lm->lookup(word) : -1;
            // Unknown phrases must compete as individual characters.
            if (lm && e.id < 0 && e.starts != 1) continue;
            e.key = pool.size();
            pool.append(key).push_back(0);
            e.text = pool.size();
            pool.append(word).push_back(0);
            entries.push_back(e);
        }
        if (entries.empty() || input.bad()) throw std::runtime_error("empty or unreadable lexicon");
    }
    const char* text(const Entry& e) const { return pool.data() + e.text; }

    template<class Visit>
    void endingAt(std::string_view keys, const std::vector<bool>& boundary, Visit visit) const {
        auto lo = entries.begin(), hi = entries.end();
        uint64_t required = 0;
        for (size_t n = 1; n <= std::min<size_t>(keys.size(), 63); ++n) {
            size_t start = keys.size() - n;
            required = (required << 1) | boundary[start];
            auto ch = [&](const Entry& e) { return pool[e.key + n-1]; };
            char c = keys[start];
            lo = std::lower_bound(lo, hi, c, [&](const Entry& e, char x) { return ch(e) < x; });
            hi = std::upper_bound(lo, hi, c, [&](char x, const Entry& e) { return x < ch(e); });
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
};

struct Path {
    float score;
    int a, b;
    std::string text;
    bool single = false;
};

class Session {
    const Lexicon& dict;
    std::string keys;
    std::vector<bool> boundary{false};
    std::vector<std::vector<Path>> columns{{{0, -1, Model::bos, ""}}};

    void extend() {
        struct Edge { float score; const Path* parent; const Entry* word; };
        std::vector<Edge> edges;
        dict.endingAt(keys, boundary, [&](size_t pos, const Entry& w) {
            for (const auto& p : columns[pos]) {
                float delta = dict.model ?
                    dict.model->score(p.a, p.b, w.id) + w.reading : w.prior;
                edges.push_back({p.score + delta, &p, &w});
            }
        });
        std::stable_sort(edges.begin(), edges.end(),
                         [](auto x, auto y) { return x.score > y.score; });
        std::vector<Path> beam;
        for (auto e : edges) {
            auto text = e.parent->text + dict.text(*e.word);
            if (std::any_of(beam.begin(), beam.end(),
                            [&](const Path& p) { return p.text == text; })) continue;
            beam.push_back({e.score, e.parent->b, e.word->id, std::move(text), e.parent->text.empty()});
            if (beam.size() == 24) break;
        }
        columns.push_back(std::move(beam));
    }
public:
    explicit Session(const Lexicon& lex) : dict(lex) {}
    bool push(char key) {
        if (key == '\'') {
            if (keys.empty() || boundary.back()) return false;
            boundary.back() = true;
        } else {
            if (key < 'a' || key > 'z' || keys.size() == 256) return false;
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
