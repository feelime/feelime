#include "engine.h"
#include <chrono>
#include <iostream>
#include <memory>
#include <sys/resource.h>

using Clock = std::chrono::steady_clock;

int main(int argc, char** argv) try {
    if (argc < 2 || argc > 3) {
        std::cerr << "usage: pinyin lex.tsv [words.lm] < keys.txt\n";
        return 2;
    }
    auto start = Clock::now();
    auto model = argc == 3 ? std::make_unique<Model>(argv[2]) : nullptr;
    std::ifstream input(argv[1]);
    Lexicon dict(input, model.get());
    std::cerr << "load_ms=" << std::chrono::duration<double,std::milli>(Clock::now()-start).count();
    std::vector<double> times;
    std::string line;
    while (std::getline(std::cin, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        Session session(dict);
        for (char key : line) {
            auto t = Clock::now();
            if (!(key == '<' ? session.pop() : session.push(key)))
                throw std::runtime_error("invalid key or input length");
            times.push_back(std::chrono::duration<double,std::micro>(Clock::now()-t).count());
        }
        std::cout << session.covered() << '\t' << session.pending()
                  << '\t' << (!session.candidates().empty() && session.candidates()[0].single);
        for (auto& p : session.candidates()) std::cout << '\t' << p.score << ':' << p.text;
        std::cout << '\n';
    }
    std::sort(times.begin(), times.end());
    rusage mem{};
    getrusage(RUSAGE_SELF, &mem);
    if (!times.empty()) std::cerr << " keys=" << times.size() << " p50_us=" << times[times.size()/2]
        << " p95_us=" << times[times.size()*95/100];
    std::cerr << " maxrss_KiB=" << mem.ru_maxrss << '\n';
} catch (const std::exception& e) {
    std::cerr << e.what() << '\n';
    return 1;
}
