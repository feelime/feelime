#pragma once
#include <cmath>
#include <limits>
#include <map>
#include <queue>
#include <set>
#include <tuple>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

// Existing text spelling tables group aliases under a nonempty first column.
// Walk the dictionary backwards by syllable. Never materialize all possible
// full-pinyin strings for an ambiguous input.
class Spelling {
    struct Alias { std::string spelling, syllable; float cost; };
    bool nineKey;
    static char digit(char c) {
        return c >= 'a' && c <= 'z' ? "22233344455566677778889999"[c-'a'] : c;
    }
    std::map<std::string, std::vector<Alias>, std::less<>> aliases;
    size_t longest = 0;
    bool accepts(const Alias& a, std::string_view typed) const {
        return !nineKey || std::equal(a.spelling.begin(), a.spelling.end(), typed.begin(),
            [](char spelling, char key) { return key < 'a' || key == spelling; });
    }
public:
    Spelling(std::string_view table, bool t9) : nineKey(t9) {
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
            auto bucket = key;
            if (nineKey) std::transform(key.begin(), key.end(), bucket.begin(), digit);
            float cost = tag == "c" ? 7.f : tag == "fuzzy" ? 1.5f : tag == "typo" ? 5.f : 0.f;
            aliases[bucket].push_back({key, std::string(syllable), cost});
            longest = std::max(longest, key.size());
        }
    }
    bool empty() const { return aliases.empty(); }

    // Only when paging past whole words. Find the longest first syllable
    // among minimum-cost spellings of the entire covered input. A greedy
    // prefix can leave an invalid suffix. A whole word may occupy the
    // entire beam, so its parents need not expose individual syllables.
    size_t initialSpan(std::string_view keys, const std::vector<bool>& bounds) const {
        if (keys.size() < 2 || empty()) return 0;
        std::string lookup(keys);
        if (nineKey) std::transform(keys.begin(), keys.end(), lookup.begin(), digit);
        std::vector<float> best(keys.size()+1, std::numeric_limits<float>::infinity());
        best.back() = 0;
        size_t span = 0;
        for (size_t pos = keys.size(); pos-- > 0;) {
            for (size_t n = 1; n <= std::min(longest, keys.size()-pos); ++n) {
                if (n > 1 && bounds[pos+n-1]) break;
                if (!std::isfinite(best[pos+n])) continue;
                auto found = aliases.find(std::string_view(lookup).substr(pos, n));
                if (found == aliases.end()) continue;
                for (const auto& a : found->second) {
                    const float cost = a.cost + best[pos+n];
                    if (cost > best[pos] || !accepts(a, keys.substr(pos, n))) continue;
                    best[pos] = cost;
                    if (!pos) span = n;
                }
            }
        }
        return span < keys.size() ? span : 0;
    }

    template<class Entries, class Visit>
    void matchGroups(const Entries& words, const char* pool, std::string_view keys,
                    const std::vector<bool>& bounds, Visit visit, bool paging) const {
        using It = decltype(words.begin());
        struct State {
            It lo, hi;
            size_t pos, bytes;
            uint64_t mask;
            float cost;
            bool abbreviated;
            bool operator<(const State& b) const {
                if (cost != b.cost) return cost > b.cost;
                return pos > b.pos;
            }
        };
        std::string digits;
        std::string_view lookup = keys;
        if (nineKey) {
            digits.resize(keys.size());
            std::transform(keys.begin(), keys.end(), digits.begin(), digit);
            lookup = digits;
        }
        std::priority_queue<State> pending;
        pending.push({words.begin(), words.end(), keys.size(), 0, 0, 0, false});
        // Different T9 readings can have identical byte counts and masks.
        // Only merge equivalent dictionary ranges, cheapest path first.
        std::set<std::tuple<It, It, size_t, size_t, uint64_t>> expanded;
        // Failed probes are bounded by longest and the finite spelling
        // table. Reserve independent space for complete syllables so many
        // abbreviation matches cannot starve the exact path.
        // Even an adversarial imported dictionary must not turn paging
        // into an unbounded traversal on the input thread.
        const int scale = paging ? 4 : 1;
        int exact = 4096 * scale, fuzzy = 1024 * scale, abbreviated = 1024 * scale;
        while (!pending.empty()) {
            auto s = pending.top();
            pending.pop();
            if (paging && !expanded.emplace(s.lo, s.hi, s.pos, s.bytes, s.mask).second) continue;
            while (s.lo != s.hi && pool[s.lo->key+s.bytes] == 0) {
                auto first = s.lo;
                uint64_t mask = first->starts;
                do { ++s.lo; } while (s.lo != s.hi && pool[s.lo->key+s.bytes] == 0 && s.lo->starts == mask);
                if (mask == s.mask) visit(s.pos, first, s.lo, s.cost);
            }
            if (!s.pos || s.lo == s.hi || (exact == 0 && fuzzy == 0 && abbreviated == 0)) continue;
            size_t maxLen = 1;
            while (maxLen < std::min(s.pos, longest) && !bounds[s.pos-maxLen]) ++maxLen;
            for (size_t len = maxLen; len; --len) {
                size_t pos = s.pos-len;
                auto found = aliases.find(lookup.substr(pos, len));
                if (found == aliases.end()) continue;
                for (const auto& a : found->second) {
                    // A side-strip pick replaces digits with letters. Only
                    // those positions are constrained within this bucket.
                    if (!accepts(a, keys.substr(pos, len))) continue;
                    const float cost = s.cost + a.cost;
                    const bool shortCode = s.abbreviated || a.cost == 7.f;
                    int& budget = shortCode ? abbreviated : cost > 0 ? fuzzy : exact;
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
                    pending.push({lo, hi, pos, n, (s.mask << a.syllable.size()) | 1, cost, shortCode});
                }
            }
        }
    }
};
