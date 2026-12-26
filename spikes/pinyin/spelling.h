#pragma once
#include <map>
#include <queue>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

// Existing text spelling tables group aliases under a nonempty first column.
// Walk the dictionary backwards by syllable. Never materialize all possible
// full-pinyin strings for an ambiguous input.
class Spelling {
    struct Alias { std::string syllable; float cost; };
    std::map<std::string, std::vector<Alias>, std::less<>> aliases;
    size_t longest = 0;
public:
    explicit Spelling(std::string_view table) {
        std::string key;
        while (!table.empty()) {
            auto line = table.substr(0, table.find('\n'));
            table.remove_prefix(std::min(line.size()+1, table.size()));
            if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
            if (line.empty()) continue;
            auto field = [&]() {
                auto value = line.substr(0, line.find('\t'));
                line.remove_prefix(std::min(value.size()+1, line.size()));
                return value;
            };
            auto code = field(), syllable = field(), tag = field();
            if (!code.empty()) key = code;
            if (key.empty() || key.size() > 16 || syllable.empty() || syllable.size() > 16)
                throw std::invalid_argument("spelling");
            aliases[key].push_back({std::string(syllable), tag == "c" ? 7.f : 0.f});
            longest = std::max(longest, key.size());
        }
    }
    bool empty() const { return aliases.empty(); }

    template<class Entries, class Visit>
    void matchWords(const Entries& words, const char* pool, std::string_view keys,
                    const std::vector<bool>& bounds, Visit visit) const {
        using It = decltype(words.begin());
        struct State {
            It lo, hi;
            size_t pos, bytes;
            uint64_t mask;
            float cost;
            bool operator<(const State& b) const {
                if (cost != b.cost) return cost > b.cost;
                return pos > b.pos;
            }
        };
        std::priority_queue<State> pending;
        pending.push({words.begin(), words.end(), keys.size(), 0, 0, 0});
        // Failed probes are bounded by longest and the finite spelling
        // table. Reserve independent space for complete syllables so many
        // abbreviation matches cannot starve the exact path.
        int exact = 4096, abbreviated = 1024;
        while (!pending.empty()) {
            auto s = pending.top();
            pending.pop();
            int count = 0;
            while (s.lo != s.hi && pool[s.lo->key+s.bytes] == 0) {
                const auto& w = *s.lo++;
                if (w.starts == s.mask && ++count <= 32) visit(s.pos, w, s.cost);
            }
            if (!s.pos || s.lo == s.hi || (exact == 0 && abbreviated == 0)) continue;
            size_t maxLen = 1;
            while (maxLen < std::min(s.pos, longest) && !bounds[s.pos-maxLen]) ++maxLen;
            for (size_t len = maxLen; len; --len) {
                size_t pos = s.pos-len;
                auto found = aliases.find(keys.substr(pos, len));
                if (found == aliases.end()) continue;
                for (const auto& a : found->second) {
                    int& budget = s.cost + a.cost > 0 ? abbreviated : exact;
                    if (budget == 0) continue;
                    if (s.bytes+a.syllable.size() > 63) continue;
                    auto lo = s.lo, hi = s.hi;
                    size_t n = s.bytes;
                    for (auto it = a.syllable.rbegin(); it != a.syllable.rend(); ++it) {
                        lo = std::lower_bound(lo, hi, *it, [&](const auto& w, char c) { return pool[w.key+n] < c; });
                        hi = std::upper_bound(lo, hi, *it, [&](char c, const auto& w) { return c < pool[w.key+n]; });
                        if (lo == hi) break;
                        ++n;
                    }
                    if (lo == hi) continue;
                    --budget;
                    pending.push({lo, hi, pos, n, (s.mask << a.syllable.size()) | 1, s.cost+a.cost});
                }
            }
        }
    }
};
