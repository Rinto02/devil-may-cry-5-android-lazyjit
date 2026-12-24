# Devil May Cry 5 — Android

Clean-room Cranelift lazy JIT, own Win64 runtime, DXVK-Native D3D11→Vulkan,
SteamStub OEP restore.
No Wine, no Proton, no Box64. This is a JIT translation route, **not** a native /
static-recompilation port. Upstream RE2 work is Snap888's; DMC5 profile adaptation
is Rinto02's.

## DMC5 profile (census-pinned)
- `DevilMayCry5.exe` 136,837,096 bytes, SHA-256
  `1ba17bb03b4666be03e42fe04f214bea23898765a2d37934da73b045320ac6d5`
- x86-64 PE32+, image base `0x140000000`, entry RVA `0x4492134`
- 553 imports / 34 DLLs, DX11 present, DX12 + `steam_api64.dll` delay imports,
  `.bind` Steam stub
- DX11 forced via seeded `dmc5config.ini` (`Capability=DirectX11`,
  `TargetPlatform=DirectX11`), 1280×720 default, 50 FPS cap default
- Steam AppID 601150 (offline shim, no Steam login)

## Use
Install the APK (new app `dev.rinto02.dmc5re2jit`; do not uninstall other DMC5
apps/data), import/select your own PC Devil May Cry 5 folder containing
`DevilMayCry5.exe` + your own `steam_api64.dll`, then Play. No game files or DLLs
are bundled in this repo or APK.

Boot/FPS are unproven until device evidence (title screenshot + HUD FPS, or full
LOG export naming the first stop API/opcode).

## Provenance
Runtime forked from Snap888/resident-evil-2-android (MIT); upstream README preserved
in `README-upstream-re2.md`. Package id `dev.rinto02.dmc5re2jit` is internal only,
kept so updates install in place and save/JIT cache survive.
