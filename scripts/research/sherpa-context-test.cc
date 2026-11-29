// Compile against the patched source; see docs/testing/verification.md.
#include "sherpa-onnx/csrc/context-graph.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <random>
#include <stdexcept>
#include <vector>

using sherpa_onnx::ContextGraph;
using sherpa_onnx::ContextState;

double Mass(const std::vector<float> &scores, int unk) {
  double maximum = -1e100;
  for (int i = 1; i < scores.size(); ++i)
    if (i != unk) maximum = std::max(maximum, double(scores[i]));
  double sum = 0;
  for (int i = 1; i < scores.size(); ++i)
    if (i != unk) sum += std::exp(scores[i] - maximum);
  return maximum + std::log(sum);
}

void Check(bool condition) {
  if (!condition) throw std::runtime_error("context score invariant failed");
}

int main() {
  std::mt19937 rng(20261130);
  int checked = 0;
  for (int trial = 0; trial < 150; ++trial) {
    std::vector<std::vector<int32_t>> words;
    std::vector<float> weights;
    for (int w = 0; w < 1 + trial % 50; ++w) {
      std::vector<int32_t> word;
      for (int n = 0, size = 1 + rng() % 6; n < size; ++n)
        word.push_back(1 + rng() % 12);
      words.push_back(word);
      weights.push_back(1 + rng() % 20);
    }
    ContextGraph graph(words, 1.5f, weights);
    std::vector<const ContextState *> states{graph.Root()};
    for (int i = 0; i < states.size(); ++i)
      for (const auto &edge : states[i]->next) states.push_back(edge.second.get());
    for (const auto *state : states) {
      const int unk = trial % 2 ? 19 : -1;
      std::vector<float> original(64);
      for (auto &s : original) s = -float(rng() % 12000) / 10;
      auto dense = original;
      for (int i = 1; i < dense.size(); ++i)
        if (i != unk) dense[i] += std::get<0>(graph.ForwardOneStep(state, i, false));
      const double shift = Mass(original, unk) - Mass(dense, unk);
      for (int i = 1; i < dense.size(); ++i)
        if (i != unk) dense[i] += shift;
      auto actual = original;
      graph.ApplyScores(state, actual.size(), unk, actual.data());
      Check(actual[0] == original[0]);
      if (unk >= 0) Check(actual[unk] == original[unk]);
      Check(std::abs(Mass(actual, unk) - Mass(original, unk)) < 0.0005);
      for (int i = 0; i < actual.size(); ++i)
        Check(std::isfinite(actual[i]) && std::abs(actual[i] - dense[i]) < 0.0005);
      ++checked;
    }
  }
  std::cout << "PASS " << checked << " graph states: dense oracle, blank/unk, probability mass\n";
}
