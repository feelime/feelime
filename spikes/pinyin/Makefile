core = ../../libfeelime/src
CXXFLAGS = -I$(core) -std=c++20 -O3 -Wall -Wextra -Wpedantic
LDLIBS = -lcrypto
pinyin: main.cpp engine.h $(core)/search.h model.h
	$(CXX) $(CXXFLAGS) $< $(LDLIBS) -o $@
test: test.cpp engine.h $(core)/search.h $(core)/spelling.h model.h
	$(CXX) $(CXXFLAGS) $< $(LDLIBS) -o $@
	./test
.PHONY: test
