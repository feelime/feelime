// Declarative keyboard prism builder (v3 packages).
//
// Builds a prism for a user-defined key grouping without recompiling the
// dictionary: the spelling space is taken from the base prism that pairs with
// the active table, every spelling letter is projected to the key code the
// keyboard actually sends, and an exact picker alias is added per syllable.
// Syllable ids follow the table's syllabary order, so the result pairs with
// the same table.

#ifndef FEELIME_PRISM_BUILDER_H_
#define FEELIME_PRISM_BUILDER_H_

#include <cstddef>

namespace feelime {

// Returns 0 on success. `mapping` is a 26-character string: position i is the
// single-character code sent for letter 'a' + i. `pick_prefix` is prefixed to
// the syllable spelling to form an exact picker alias. `alphabet` lists the
// characters used by the base prism; it is used to enumerate its spellings.
// On failure the return value is non-zero and `message` explains why.
int build_prism(const char* table_path,
                const char* base_prism_path,
                const char* out_path,
                const char* mapping,
                const char* pick_prefix,
                const char* alphabet,
                char* message,
                std::size_t message_size);

}  // namespace feelime

#endif  // FEELIME_PRISM_BUILDER_H_
