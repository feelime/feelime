#pragma once
#include <openssl/sha.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <fstream>
#include <stdexcept>
#include <string_view>
#include <vector>

// Only the pinned CYT9NGR3 v10e-17m-v3 file. Offsets below are specific
// to this digest. No unverified file is interpreted as a model.
class Model {
    std::vector<unsigned char> bytes;

    template<class T> T read(size_t offset) const {
        T value;
        std::memcpy(&value, bytes.data() + offset, sizeof value);
        return value;
    }
    float weight(size_t offset) const { return read<int16_t>(offset) / 1024.f; }
    int find(int start, int end, size_t base, int target) const {
        while (start < end) {
            int i = (start + end) / 2;
            int id = read<uint32_t>(base + 3*i) & 0xffffff;
            if (id == target) return i;
            if (id < target) start = i + 1;
            else end = i;
        }
        return -1;
    }
    int bigram(int a, int b) const {
        if (a < 0 || b < 0) return -1;
        return find(read<uint32_t>(5394448 + 4*a), read<uint32_t>(5394452 + 4*a),
                    6194456, b);
    }
    int triStart(int i) const {
        return read<uint32_t>(13194456 + 4*(i >> 6)) + read<uint16_t>(13256960 + 2*i);
    }
public:
    static constexpr int bos = 199999;
    explicit Model(const char* file) : bytes(17756968) {
        static_assert(__BYTE_ORDER__ == __ORDER_LITTLE_ENDIAN__);
        std::ifstream input(file, std::ios::binary);
        if (!input.read(reinterpret_cast<char*>(bytes.data()), bytes.size()) ||
            input.peek() != EOF) throw std::runtime_error("invalid model size");
        unsigned char hash[32];
        if (!SHA256(bytes.data(), bytes.size(), hash)) throw std::runtime_error("SHA256");
        std::string hex;
        for (auto b : hash) {
            constexpr auto digits = "0123456789abcdef";
            hex += digits[b >> 4];
            hex += digits[b & 15];
        }
        if (hex != "3c83b5f4956e601a4f7f412dfe2525d0bd4753b86a98938c1b23a0f3fa51b293")
            throw std::runtime_error("unexpected model SHA256");
    }
    int lookup(std::string_view word) const {
        uint64_t h = 14695981039346656037ULL;
        for (unsigned char ch : word) h = (h ^ ch) * 1099511628211ULL;
        for (size_t i = h % 524288; ; i = (i + 1) % 524288) {
            auto v = read<uint64_t>(144 + 8*i);
            if (!v) return -1;
            if ((v >> 24) == (h >> 24)) return int(v & 0xffffff) - 1;
        }
    }
    float score(int a, int b, int c) const {
        int i = bigram(a, b);
        if (i >= 0 && c >= 0) {
            int k = find(triStart(i), triStart(i+1), 15256968, c);
            if (k >= 0) return weight(16756968 + 2*k);
        }
        int j = bigram(b, c);
        float lower = j >= 0 ? weight(9194456 + 2*j) :
            (b < 0 ? 0.f : weight(4194452 + 6*b)) +
            (c < 0 ? read<float>(48) : weight(4194448 + 6*c));
        return lower + (i < 0 ? 0.f : weight(11194456 + 2*i));
    }
};
