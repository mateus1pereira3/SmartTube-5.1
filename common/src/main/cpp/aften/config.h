#ifndef AFTEN_CONFIG_H
#define AFTEN_CONFIG_H
#define AFTEN_VERSION "0.0.8"
#define HAVE_INTTYPES_H 1
#define HAVE_POSIX_MEMALIGN 1
/* sem SIMD (HAVE_MMX/SSE/ALTIVEC indefinidos) -> caminho C generico */
/* sem threads (HAVE_POSIX_THREADS/WINDOWS_THREADS indefinidos) -> NO_THREADS */
/* CONFIG_DOUBLE indefinido -> usa float */
#define MAX_NUM_THREADS 1
#endif
