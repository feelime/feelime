#pragma once
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <fstream>
#include <limits>
#include <span>
#include <stdexcept>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#include <unistd.h>

namespace userdict {
using View = std::string_view;
struct __attribute__((packed)) Word {
    uint64_t starts;
    uint32_t key;
    float prior;
};
static_assert(sizeof(Word) == 16 && __BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__);
constexpr size_t maxWords = 4'000'000, maxPool = 192 << 20;

inline bool ordered(const char* pool, const Word& a, const Word& b) {
    int cmp = std::strcmp(pool+a.key, pool+b.key);
    if (cmp) return cmp < 0;
    if (a.starts != b.starts) return a.starts < b.starts;
    return a.prior > b.prior;
}

// The shared FPY1 index stores reversed ASCII keys and UTF-8 labels, each
// NUL-terminated. Check every bound before using C string comparisons.
inline bool valid(const char* data, size_t size) {
    if (!data || size < 8 || std::memcmp(data, "FPY1", 4)) return false;
    uint32_t n;
    std::memcpy(&n, data+4, 4);
    if (!n || n > maxWords || n > (size-8)/sizeof(Word)) return false;
    auto words = reinterpret_cast<const Word*>(data+8);
    auto pool = data+8+n*sizeof(Word);
    size_t len = data+size-pool;
    if (len > maxPool) return false;
    for (size_t i = 0; i < n; ++i) {
        auto& w = words[i];
        if (w.key >= len || !std::isfinite(w.prior) || w.prior > 0) return false;
        auto key = pool+w.key;
        size_t k = strnlen(key, std::min<size_t>(64, len-w.key));
        if (!k || k > 63 || k+1 >= len-w.key || (w.starts >> k) ||
            (w.starts && !(w.starts & 1)) ||
            !std::all_of(key, key+k, [](char c){ return c >= 'a' && c <= 'z'; })) return false;
        auto text = key+k+1;
        size_t remaining = len-w.key-k-1;
        size_t t = strnlen(text, std::min<size_t>(513, remaining));
        if (!t || t > 512 || t == remaining || std::strcspn(text, "\t\r\n") != t) return false;
        if (i && ordered(pool, w, words[i-1])) return false;
    }
    return true;
}

struct Source { std::string path; int text, code, weight; };
struct Reading { std::string code; float weight = -1; };
struct Compiler {
    std::vector<Word> entries;
    std::string pool;
    std::unordered_map<std::string, std::array<Reading,2>> readings;
    std::unordered_set<std::string> syllables;

    explicit Compiler(View table) {
        while (!table.empty()) {
            auto line = take(table, '\n');
            take(line, '\t');
            auto syllable = take(line, '\t');
            if (!syllable.empty()) syllables.emplace(syllable);
        }
        if (syllables.empty()) throw std::invalid_argument("empty spelling table");
    }
    static View take(View& input, char sep) {
        auto part = input.substr(0, input.find(sep));
        input.remove_prefix(std::min(input.size(),part.size()+1));
        return part;
    }
    static float frequency(View raw) {
        if (raw.empty() || raw.size() > 32) return 0;
        std::string field(raw);
        char* end = nullptr;
        float value = std::strtof(field.c_str(), &end);
        if (!std::isfinite(value) || value < 0 || (*end && std::strcmp(end,"%"))) return 0;
        return std::min(value, 1e12f);
    }
    static size_t firstChar(View word) {
        size_t n = 1;
        while (n < word.size() && (word[n] & 0xc0) == 0x80) ++n;
        return n;
    }
    void add(View text, View key, uint64_t mask, float weight) {
        if (entries.size() >= maxWords || pool.size()+key.size()+text.size()+2 > maxPool)
            throw std::length_error("dictionary too large");
        entries.push_back({mask, static_cast<uint32_t>(pool.size()), weight});
        pool.append(key.rbegin(),key.rend());
        pool.push_back(0);
        pool.append(text);
        pool.push_back(0);
    }
    void coded(View text, View code, float weight) {
        std::string key;
        uint64_t mask = 0;
        bool literal = false;
        while (!code.empty()) {
            auto part = take(code,' ');
            if (part.empty()) continue;
            size_t start = key.size();
            while (!part.empty()) {
                if (key.size() == 63) return;
                char c = part.front();
                if (part.starts_with("ü") || part.starts_with("Ü")) {
                    c = 'v';
                    part.remove_prefix(1);
                } else if (c >= 'A' && c <= 'Z') c += 'a'-'A';
                if (c < 'a' || c > 'z') return;
                key += c;
                part.remove_prefix(1);
            }
            if (!syllables.count(key.substr(start))) literal = true;
            mask |= uint64_t(1) << start;
        }
        if (!mask) return;
        // A zero mask denotes literal codes, excluded from double pinyin and T9.
        add(text,key,literal ? 0 : mask,weight);
        if (!literal && mask == 1 && firstChar(text) == text.size()) {
            auto& pair = readings[std::string(text)];
            if (key == pair[0].code) pair[0].weight = std::max(pair[0].weight,weight);
            else if (weight > pair[1].weight) pair[1] = {key,weight};
            if (pair[1].weight > pair[0].weight) std::swap(pair[0],pair[1]);
        }
    }
    void infer(View text, float weight) {
        struct Path { std::string key; uint64_t mask = 0; double prob = 1; };
        std::vector<Path> paths(1);
        for (auto rest = text; !rest.empty();) {
            size_t n = firstChar(rest);
            auto it = readings.find(std::string(rest.substr(0,n)));
            if (it == readings.end()) return;
            rest.remove_prefix(n);
            std::vector<Path> next;
            for (auto& path : paths) for (auto& reading : it->second) {
                if (reading.weight < 0 || reading.weight*6 < it->second[0].weight ||
                    path.key.size()+reading.code.size() > 63) continue;
                next.push_back({path.key+reading.code, path.mask | (uint64_t(1)<<path.key.size()),
                                path.prob*(reading.weight+1)/(it->second[0].weight+1)});
            }
            if (next.empty()) return;
            std::stable_sort(next.begin(),next.end(),[](auto& a,auto& b){return a.prob>b.prob;});
            if (next.size() > 4) next.resize(4);
            paths.swap(next);
        }
        for (auto& p : paths) add(text,p.key,p.mask,std::max(weight,1.f)*p.prob);
    }
    void read(Source source, bool inferMissing) {
        std::ifstream input(source.path,std::ios::binary);
        if (!input) throw std::runtime_error("source open");
        bool body = false, header = false;
        char line[8194];
        while (input.getline(line,sizeof(line)) || !input.eof()) {
            if (input.bad()) throw std::runtime_error("source read");
            if (input.fail()) {
                input.clear();
                input.ignore(std::numeric_limits<std::streamsize>::max(),'\n');
                continue;
            }
            // gcount includes the delimiter except at an unterminated last line.
            View row(line,static_cast<size_t>(input.gcount()) - (input.eof() ? 0 : 1));
            if (row.starts_with("\xef\xbb\xbf")) row.remove_prefix(3);
            while (!row.empty() && (row.back() == '\r' || row.back() == ' ')) row.remove_suffix(1);
            if (row.empty() || row.front() == '#' || row.find('\0') != View::npos) continue;
            if (!body) {
                if (row == "---") { header = true; continue; }
                if (row == "...") { body = true; continue; }
                // Headerless tab-separated tables used by older slots.
                if (header || row.find('\t') == View::npos) continue;
                body = true;
            }
            View text,code,freq;
            for (int i=0; !row.empty(); ++i) {
                auto col = take(row,'\t');
                if (i == source.text) text = col;
                if (i == source.code) code = col;
                if (i == source.weight) freq = col;
            }
            if (text.empty() || text.size() > 512 || text.find('\r') != View::npos ||
                code.empty() != inferMissing) continue;
            if (inferMissing) infer(text,frequency(freq));
            else coded(text,code,frequency(freq));
        }
    }
    void write(const std::string& path) {
        if (entries.empty()) throw std::invalid_argument("empty dictionary");
        // Sort duplicates together, keep the highest weight, then order each
        // homophone group by frequency. The byte pool never moves during sort.
        auto label = [&](const Word& w){ auto k=pool.data()+w.key; return k+std::strlen(k)+1; };
        auto compare = [&](const Word& a, const Word& b) {
            int cmp = std::strcmp(pool.data()+a.key,pool.data()+b.key);
            if (cmp) return cmp;
            if (a.starts != b.starts) return a.starts < b.starts ? -1 : 1;
            return std::strcmp(label(a),label(b));
        };
        std::sort(entries.begin(),entries.end(),[&](auto& a,auto& b){
            int cmp=compare(a,b);
            return cmp ? cmp < 0 : a.prior > b.prior;
        });
        entries.erase(std::unique(entries.begin(),entries.end(),[&](auto& a,auto& b){
            return compare(a,b)==0;
        }),entries.end());
        double total = entries.size();
        for (auto& w : entries) total += w.prior;
        for (auto& w : entries) w.prior = std::log((w.prior+1.0)/total);
        std::sort(entries.begin(),entries.end(),[&](auto& a,auto& b){
            if (ordered(pool.data(),a,b)) return true;
            if (ordered(pool.data(),b,a)) return false;
            return std::strcmp(label(a),label(b)) < 0;
        });
        std::unique_ptr<FILE, int (*)(FILE*)> file(std::fopen(path.c_str(),"wb"),fclose);
        uint32_t count = entries.size();
        auto out=file.get();
        if (!out || fwrite("FPY1",1,4,out)!=4 || fwrite(&count,4,1,out)!=1 ||
            fwrite(entries.data(),sizeof(Word),count,out)!=count ||
            fwrite(pool.data(),1,pool.size(),out)!=pool.size() || fflush(out) || fsync(fileno(out)))
            throw std::runtime_error("write dictionary");
    }
};
} // namespace userdict
