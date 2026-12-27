CXXFLAGS = -std=c++17 -O3 -Wall -Wextra -Wpedantic
LDLIBS = -lcrypto
pinyin: main.cpp engine.h search.h model.h
	$(CXX) $(CXXFLAGS) $< $(LDLIBS) -o $@
test: test.cpp engine.h search.h spelling.h model.h
	$(CXX) $(CXXFLAGS) $< $(LDLIBS) -o $@
	./test
.PHONY: test
