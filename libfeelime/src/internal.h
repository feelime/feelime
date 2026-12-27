#pragma once
#include "feelime.h"
#include <string_view>
// Android pins the asset digest and validates imported indexes at publication.
fe_session *open_verified(const void*, size_t, std::string_view, unsigned);
std::string_view fe_batch(const fe_session*);
int fe_query_grouped(fe_session*, std::string_view, bool);
