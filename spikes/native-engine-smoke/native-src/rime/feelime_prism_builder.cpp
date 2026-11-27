#include "feelime_prism_builder.h"

#include <rime/algo/algebra.h>
#include <rime/algo/spelling.h>
#include <rime/dict/prism.h>
#include <rime/dict/table.h>

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <map>
#include <queue>
#include <set>
#include <string>
#include <tuple>
#include <vector>

namespace feelime {
namespace {

using rime::Prism;
using rime::Script;
using rime::Spelling;
using rime::SpellingProperties;
using rime::Table;

bool copy_message(const std::string& value, char* output, std::size_t size) {
  if (output == nullptr || size == 0 || value.size() >= size) return false;
  std::memcpy(output, value.data(), value.size());
  output[value.size()] = '\0';
  return true;
}

std::string project(const std::string& spelling, const std::string& mapping) {
  std::string out = spelling;
  for (char& c : out) {
    if (c >= 'a' && c <= 'z') c = mapping[static_cast<size_t>(c - 'a')];
  }
  return out;
}

using DescriptorKey = std::tuple<std::string, int, bool, double, std::string>;

DescriptorKey descriptor_key(const std::string& syllable,
                             const SpellingProperties& props) {
  return std::make_tuple(syllable, static_cast<int>(props.type),
                         props.is_correction, props.credibility, props.tips);
}

// Runtime strength of a spelling descriptor. Projection can collapse a normal
// spelling and its correction (bing / bign -> the same grouped code); both
// carry the same syllable, and librime scores the spelling it finds first.
// Keeping the correction edge would silently downgrade the normal one, so a
// same-syllable collision keeps the stronger descriptor.
using SpellingRank = std::tuple<int, int, double>;

SpellingRank spelling_rank(const SpellingProperties& props) {
  return std::make_tuple(
      props.is_correction ? 0 : 1,
      props.type == rime::kNormalSpelling ? 1 : 0,
      props.credibility);
}

// Appends a spelling, dropping exact duplicates and collapsing same-syllable
// collisions to the strongest descriptor (the projected code is the only
// lookup key, so the weaker duplicate can never be reached on its own).
void add_spelling(Script* script, const std::string& key,
                  const Spelling& spelling) {
  auto& list = (*script)[key];
  for (auto& existing : list) {
    if (existing.str == spelling.str) {
      if (spelling_rank(spelling.properties) >
          spelling_rank(existing.properties)) {
        existing = spelling;
      }
      return;
    }
  }
  list.push_back(spelling);
}

bool enumerate_keys(Prism* prism, const std::string& alphabet,
                    std::map<std::string, int>* keys, std::string* error) {
  struct Node {
    std::size_t node_pos;
    std::string key;
  };
  std::queue<Node> queue;
  queue.push(Node{0, std::string()});
  while (!queue.empty()) {
    const Node node = queue.front();
    queue.pop();
    for (char c : alphabet) {
      std::size_t next_node = node.node_pos;
      std::size_t key_pos = 0;
      const int value = prism->trie().traverse(&c, next_node, key_pos, 1);
      if (value == -2) continue;
      const std::string key = node.key + c;
      queue.push(Node{next_node, key});
      if (value >= 0) (*keys)[key] = value;
    }
  }
  if (keys->empty()) {
    *error = "base prism has no spellings";
    return false;
  }
  return true;
}

}  // namespace

int build_prism(const char* table_path,
                const char* base_prism_path,
                const char* out_path,
                const char* mapping,
                const char* pick_prefix,
                const char* alphabet,
                char* message,
                std::size_t message_size) {
  const auto fail = [&](const std::string& text) {
    std::remove(out_path);
    copy_message("ERR " + text, message, message_size);
    return 1;
  };
  if (table_path == nullptr || base_prism_path == nullptr || out_path == nullptr ||
      mapping == nullptr || pick_prefix == nullptr || alphabet == nullptr) {
    return fail("missing argument");
  }
  const std::string map(mapping);
  if (map.size() != 26) return fail("mapping must be 26 characters");
  for (char c : map) {
    if (c <= ' ' || static_cast<unsigned char>(c) >= 0x7f) {
      return fail("mapping code must be printable ASCII");
    }
  }
  const std::string prefix(pick_prefix);
  if (prefix.empty()) return fail("pick prefix is empty");
  const std::string alphabet_set(alphabet);
  if (alphabet_set.empty()) return fail("alphabet is empty");

  Table table{rime::path(table_path)};
  if (!table.Load()) return fail("cannot load table");
  rime::Syllabary syllabary;
  if (!table.GetSyllabary(&syllabary) || syllabary.empty()) {
    return fail("cannot read table syllabary");
  }
  // Table ids and prism ids both follow the lexicographic syllabary order;
  // an out-of-order table would silently remap every candidate.
  {
    std::size_t index = 0;
    for (const auto& syllable : syllabary) {
      if (syllable.empty() || table.GetSyllableById(static_cast<int>(index)) != syllable) {
        return fail("table syllabary order is not canonical");
      }
      ++index;
    }
  }

  Prism base{rime::path(base_prism_path)};
  if (!base.Load()) return fail("cannot load base prism");
  std::map<std::string, int> base_keys;
  std::string enumerate_error;
  if (!enumerate_keys(&base, alphabet_set, &base_keys, &enumerate_error)) {
    return fail(enumerate_error);
  }

  Script script;
  std::map<std::string, SpellingProperties> canonical;
  std::size_t source_edges = 0;
  for (const auto& [key, value] : base_keys) {
    const std::string projected = project(key, map);
    for (auto accessor = base.QuerySpelling(value); !accessor.exhausted();
         accessor.Next()) {
      const int id = accessor.syllable_id();
      if (id < 0) return fail("base prism has a negative syllable id");
      const std::string syllable = table.GetSyllableById(id);
      if (syllable.empty() || syllabary.count(syllable) == 0) {
        return fail("base prism references an unknown syllable");
      }
      SpellingProperties props = accessor.properties();
      Spelling spelling(syllable);
      spelling.properties = props;
      add_spelling(&script, projected, spelling);
      ++source_edges;
      if (props.type == rime::kNormalSpelling && !props.is_correction) {
        auto it = canonical.find(syllable);
        if (it == canonical.end() || props.credibility > it->second.credibility) {
          canonical[syllable] = props;
        }
      }
    }
  }
  if (script.empty()) return fail("projection produced no spellings");

  // Exact picker channel: the keyboard sends <prefix><syllable> and the prism
  // answers with that one syllable, not the whole completion fan-out of the
  // source spelling.
  for (const auto& syllable : syllabary) {
    Spelling spelling(syllable);
    auto it = canonical.find(syllable);
    if (it != canonical.end()) spelling.properties = it->second;
    add_spelling(&script, prefix + syllable, spelling);
  }

  {
    Prism output{rime::path(out_path)};
    if (!output.Build(syllabary, &script, table.dict_file_checksum(), 0)) {
      return fail("prism build failed");
    }
    if (!output.Save()) return fail("prism save failed");
  }

  // Read the written prism back from disk, as the device will, and compare
  // every relation with the intended script. A successful build alone is not
  // proof: the reader must see the same syllables with the same properties.
  Prism output{rime::path(out_path)};
  if (!output.Load()) return fail("written prism cannot be loaded");
  std::size_t checked_edges = 0;
  for (const auto& [key, spellings] : script) {
    int value = 0;
    if (!output.GetValue(key, &value)) return fail("readback lost key " + key);
    std::set<DescriptorKey> actual;
    for (auto accessor = output.QuerySpelling(value); !accessor.exhausted();
         accessor.Next()) {
      const int id = accessor.syllable_id();
      const std::string syllable = table.GetSyllableById(id);
      if (syllable.empty()) return fail("readback has an unknown syllable id");
      actual.insert(descriptor_key(syllable, accessor.properties()));
      ++checked_edges;
    }
    std::set<DescriptorKey> expected;
    for (const auto& spelling : spellings) {
      expected.insert(descriptor_key(spelling.str, spelling.properties));
    }
    if (actual != expected) return fail("readback mismatch at key " + key);
  }

  const std::string summary =
      "ok syllables=" + std::to_string(syllabary.size()) +
      " spellings=" + std::to_string(script.size()) +
      " source_edges=" + std::to_string(source_edges) +
      " edges=" + std::to_string(checked_edges);
  copy_message(summary, message, message_size);
  return 0;
}

}  // namespace feelime
