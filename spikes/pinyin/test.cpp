#include "engine.h"
#include "spelling.h"
#include <cassert>
#include <iostream>

void input(Session& s, std::string_view keys) {
    for (char c : keys) assert(s.push(c));
}

int main(int argc, char** argv) {
    const char* table = "xi\txi\t-\nxian\txian\t-\nan\tan\t-\nhao\thao\t-\nh\thao\tc\n";
    Spelling py(table, false);
    std::vector<bool> bounds(9);
    assert(py.initialSpan("xian", bounds) == 0);
    assert(py.initialSpan("xianhao", bounds) == 4);
    assert(py.initialSpan("xianh", bounds) == 4);
    assert(py.initialSpan("xianq", bounds) == 0);
    bounds[2] = true;
    assert(py.initialSpan("xianhao", bounds) == 2);
    Spelling t9(table, true);
    assert(t9.initialSpan("94an426", bounds) == 2);
    assert(t9.initialSpan("yi26426", bounds) == 0);
    bounds[1] = true;
    assert(py.initialSpan("xianhao", bounds) == 0);
    std::istringstream rows(
        "a 1 啊 -1 0\n"
        "i 1 一 -1 0\n"
        "in 1 你 -1 0\n"
        "ix 1 西 -1 0\n"
        "na 1 安 -1 0\n"
        "naix 1 先 -0.1 0\n"
        "naix 5 西安 -1 0\n"
        "oah 1 好 -1 0\n");
    Lexicon dict(rows, nullptr);
    Session s(dict);
    assert(!s.pop() && !s.push('\'') && !s.push('!'));
    input(s, "xi");
    assert(s.push('\'') && !s.push('\''));
    input(s, "an");
    assert(s.candidates().size() == 1 && s.candidates()[0].text == "西安");
    assert(s.pop() && s.pop() && s.pop() && s.covered() == 2);
    input(s, "an");
    assert(s.candidates().size() == 2 && s.candidates()[0].text == "先");
    Session fresh(dict);
    input(fresh, "xian");
    for (size_t i = 0; i < fresh.candidates().size(); ++i) {
        assert(s.candidates()[i].text == fresh.candidates()[i].text);
        assert(s.candidates()[i].score == fresh.candidates()[i].score);
    }
    Session partial(dict);
    input(partial, "nih");
    assert(partial.pending() == "h" && partial.candidates()[0].text == "你");
    input(partial, "ao");
    assert(partial.pending().empty() && partial.candidates()[0].text == "你好");
    Session limit(dict);
    input(limit, std::string(256, 'a'));
    assert(!limit.push('a') && limit.covered() == 256 && limit.pop() && limit.push('a'));
    Session unknown(dict);
    input(unknown, "zz");
    assert(unknown.candidates().empty() && unknown.pending() == "zz");
    std::ostringstream many;
    for (int i = 0; i < 40; ++i) many << "naix 1 w" << i << " -1 0\n";
    many << "naix 5 西安 -2 0\n";
    std::istringstream homophones(many.str());
    Lexicon wide(homophones, nullptr);
    Session pruned(wide);
    input(pruned, "xi'an");
    assert(pruned.candidates().size() == 1 && pruned.candidates()[0].text == "西安");
    std::istringstream malformed(std::string(64, 'a') + " 1 啊 -1 0\n");
    try { Lexicon bad(malformed, nullptr); assert(false); }
    catch (const std::runtime_error&) {}
    if (argc == 2) {
        Model m(argv[1]);
        // Reference values from #144's independent Python reader.
        assert(m.lookup("我") == 5655 && m.lookup("𪚥") == -1);
        assert(m.score(Model::bos, 0, 0) == -5.6826171875f);
        assert(m.score(-1, Model::bos, 5655) == -3.626953125f);
        assert(m.score(Model::bos, 5655, 5868) == -11.3037109375f);
        assert(m.score(5655, 5868, 4532) == -7.955078125f);
        assert(m.score(59833, 63222, -1) == -18.83774185180664f);
    }
    std::cout << "ok\n";
}
