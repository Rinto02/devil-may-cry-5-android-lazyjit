/*
 * modules_lazy.c - Clean-room module layout table for Devil May Cry 5 Lazy JIT builds (RE2 fork).
 * Loads DevilMayCry5.exe from the user's PC copy at runtime.
 */
#ifdef W64_LAZY_JIT
#include "w64_gen.h"

static const uint32_t k_zero_disp = 0;

const w64_modspec_t w64_modspecs[] = {
    { "DevilMayCry5", "DevilMayCry5.exe", 0x140000000ull, NULL, &k_zero_disp, NULL, 0 },
    /* User's own steam_api64.dll from the imported folder, loaded as a real
     * guest module (JIT dispatch); fake Steam interfaces are only the
     * fallback if this file is missing or fails to load. Never bundled. */
    { "steam_api64", "steam_api64.dll", 0x180000000ull, NULL, &k_zero_disp, NULL, 0 },
};

const int w64_nmodspecs = (int)(sizeof(w64_modspecs) / sizeof(w64_modspecs[0]));
#endif /* W64_LAZY_JIT */
