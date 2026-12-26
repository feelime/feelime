#pragma once
#include "model.h"
#include "search.h"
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

    using Word = Entry;
    static constexpr int bos = Model::bos;
    int id(const Entry& w) const { return w.id; }
    float score(int a, int b, const Entry& w) const {
        return model ? model->score(a, b, w.id) + w.reading : w.prior;
    }
    template<class Visit>
    void endingAt(std::string_view keys, const std::vector<bool>& boundary, Visit visit) const {
        match(entries, pool.data(), keys, boundary, visit);
    }
};

using Session = Search<Lexicon>;
