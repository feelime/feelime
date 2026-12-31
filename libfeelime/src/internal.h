#pragma once
#include "feelime.h"
#include <string_view>
// Android pins the asset digest and validates imported indexes at publication.
fe_session *open_verified(const void*, size_t, std::string_view, unsigned);
int attach_verified(fe_session*, const void*, size_t, float);
std::string_view fe_batch(const fe_session*);
int fe_query_grouped(fe_session*, std::string_view, bool);

// Only an entirely successful scan can return Empty. Never mask an I/O error.
enum class CompileStatus { Empty = -1, Failed = 0, Ready = 1 };
CompileStatus compile_index(const fe_source*, size_t, const char*, size_t, const char*);
