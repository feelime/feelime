#ifndef FEELIME_H
#define FEELIME_H
#include <stddef.h>
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
#if defined(_WIN32) && defined(FEELIME_SHARED)
#ifdef feelime_EXPORTS
#define FE_API __declspec(dllexport)
#else
#define FE_API __declspec(dllimport)
#endif
#elif defined(__GNUC__)
#define FE_API __attribute__((visibility("default")))
#else
#define FE_API
#endif

typedef struct fe_session fe_session;
typedef struct {
    const char *text; /* UTF-8, borrowed until next mutation or close */
    size_t bytes, consumed; /* consumed counts typed ASCII keys including separators */
    float score;
    int single;
} fe_candidate;
typedef struct {
    const char *path;
    int text, code, weight; /* zero-based TSV columns, -1 for missing code/weight */
} fe_source;
enum { FE_T9 = 1, FE_LITERAL = 2, FE_GROUPED = 4 };

/* The caller owns immutable FPY1 bytes until close. Spelling TSV is copied.
 * A session is single-threaded. Separate sessions may share the same index. */
FE_API int fe_validate(const void *data, size_t size);
FE_API fe_session *fe_open(const void *data, size_t size, const char *table, size_t length, unsigned flags);
/* Attach an immutable FPY1 overlay (e.g. domain dictionary) to an open session.
 * The caller owns the bytes until fe_close. penalty >= 0 lowers overlay priority.
 * Resets uncommitted input. Returns 1 on success, 0 on error. */
FE_API int fe_attach_overlay(fe_session *session, const void *data, size_t size, float penalty);
FE_API void fe_close(fe_session *session);
/* Replace uncommitted input, reusing the common prefix. Empty input resets.
 * Query and next return batch size, zero for empty, -1 on error. */
FE_API int fe_query(fe_session *session, const char *keys, size_t length);
FE_API int fe_next(fe_session *session);
FE_API int fe_get(const fe_session *session, size_t index, fe_candidate *out);
/* Compile to a new temporary file. Publish it only after success. */
FE_API int fe_compile(const fe_source *sources, size_t count, const char *syllables,
                      size_t length, const char *destination);
#ifdef __cplusplus
}
#endif
#endif
