# Banana Native: license notice for the Android build

Banana Native (the Android launcher in `app` and the host it builds, `libnxhost.so`) is based on [nxnative](https://github.com/seedds/nxnative) by seedds,
which is MIT-licensed ([LICENSE](../LICENSE)).

**Every APK is GPL-3.0 only, as a whole.** It carries the Rust library `libpeanuts_pack.so`, which links the GPL-3.0-only `pnk` crates (below), so
the APK is distributed under the GNU General Public License, version 3, not "or later". The GPL-3.0-or-later parts named here keep that licence on their own.

**The Android build that includes LSFG is GPL-3.0-or-later.** By default the host links Lossless Scaling frame generation, a C port of
[Eden](https://git.eden-emu.dev/eden-emu/eden)'s implementation (itself based on [lsfg-vk](https://github.com/PancakeTAS/lsfg-vk)), in
[`engine/gfx/vk_android/lsfg`](../engine/gfx/vk_android/lsfg/LICENSE.md), licensed GPL-3.0-or-later. A `libnxhost.so` built with it is therefore distributed as a
whole under the GNU General Public License, version 3 or later ([COPYING](../engine/gfx/vk_android/lsfg/COPYING)), and an APK that carries it under version 3 only (above); whoever passes such an APK on must offer its
complete source (this repository at the commit in the build tag). The MIT files keep their MIT license on their own; the rest of nxnative (the Mac and iPhone
builds) stays MIT. `./gradlew apk -PnxLsfg=false` builds an APK without LSFG; it is still a GPL work as a whole when it carries the on-device packer, whose translator is GPL too (below), and GPL-3.0 only by the Rust library.

**The shader translator is GPL-3.0-or-later as a whole.** It translates Switch 2 task and mesh programs with
[`InstEmitAmpereMesh.cs`](../third_party/ryujinx/src/Ryujinx.Graphics.Shader/Instructions/InstEmitAmpereMesh.cs), ported from
[switch2mac](https://github.com/azmasm/switch2mac)'s `nx2_lower` (from [Eglantine](https://github.com/djihads80/eglantine)), GPL-3.0-or-later
([COPYING.GPL-3.0](../third_party/ryujinx/COPYING.GPL-3.0)). The on-phone translator `libdmsh_xlate.so` and the Mac `dmsh_xlate_bin` are built with it, so
they are combined works under the GPL (see [third_party/ryujinx/README.md](../third_party/ryujinx/README.md)); the shader libraries they produce are the
games' own shaders translated, not part of this code. The other translator files keep their MIT license. Every APK that carries the on-device packer (`libdmsh_xlate.so`) is
therefore a GPL-3.0-or-later work whatever `nxLsfg` says, and the Mac and iPhone builds stay MIT only as apps: the committed translator `packer/dmsh_xlate_bin` they run to
build shader libraries is the same GPL combined work.

**Mesh draws through compute are GPL-3.0-or-later.** On a device without `VK_EXT_mesh_shader` the host draws NVN2 task and mesh programs through compute with
[`engine/gfx/vk_android/vka_memu.c`](../engine/gfx/vk_android/vka_memu.c), `vka_memu_spv.c`, `vka_memu_draw.inc`, `vka_memu_abi.h` and the passes in `memu/`, after
[Hokkaido](https://github.com/pavelgajdo/Hokkaido)'s compute mesh emulation (GPL-3.0-or-later; its #569 and #642), so every `libnxhost.so` is a GPL-3.0-or-later work as a whole.

**The split's Oodle decoder is GPL-3.0-or-later.** `lib/arm64-v8a/libunoodle.so` is [ooz](https://github.com/powzix/ooz) by Powzix (its
`kraken.cpp`, GPL-3.0-or-later by the notice in that file; upstream has no licence file) with Peanuts Native's worker around it, built from
[`third_party/ooz`](../third_party/ooz/README.md) ([COPYING](../third_party/ooz/COPYING)). The packer loads it only in a worker process of the shader split,
which talks to it over a pipe (`packer/ooz_split.py`); its source is that folder at the APK's commit.

**The Rust library is GPL-3.0 as a whole.** Every APK carries `lib/arm64-v8a/libpeanuts_pack.so`, built from
[`crates/`](../crates/Cargo.toml) (GPL-3.0-or-later) and the crates vendored unmodified in [`third_party/rust-vendor/`](../third_party/rust-vendor/README.md),
each with its licence files in its folder. It reads and installs `.pnk` build kits with the `pnk` crates of
[pnk-crates](https://github.com/davdxpx/pnk-crates) by davdxpx, which are GPL-3.0-only, so the library and every APK that carries it are distributed
under the GNU General Public License, version 3 ([COPYING](../third_party/rust-vendor/pnk-0.1.0/LICENSE)), not "or later". The other crates keep their own
permissive licences (the library links those its Android target needs: the proc-macro crates run only while it is built):

| Licence | Crates |
|---|---|
| GPL-3.0-only | pnk 0.1.0, pnk-format 0.1.0, pnk-patchops 0.1.0, pnk-profile 0.1.0 |
| (MIT OR Apache-2.0) AND Unicode-3.0 | unicode-ident 1.0.27 |
| 0BSD OR MIT OR Apache-2.0 | adler2 2.0.1 |
| Apache-2.0 OR MIT | base64ct 1.8.3, const-oid 0.9.6, der 0.7.10, ed25519 2.2.3, equivalent 1.0.3, indexmap 2.15.0, pkcs8 0.10.2, signature 2.2.0, spki 0.7.3, zeroize 1.9.2 |
| Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT | wasi 0.11.1+wasi-snapshot-preview1 |
| BSD-3-Clause | curve25519-dalek 4.1.3, ed25519-dalek 2.2.0, subtle 2.6.1 |
| MIT | generic-array 0.14.7, winnow 0.7.15, zmij 1.0.23 |
| MIT OR Apache-2.0 | base64 0.22.1, block-buffer 0.10.4, cfg-if 1.0.5, cpufeatures 0.2.17, crc32fast 1.5.6, crypto-common 0.1.7, curve25519-dalek-derive 0.1.1, digest 0.10.7, getrandom 0.2.17, hashbrown 0.17.2, hex 0.4.3, itoa 1.0.19, jni-sys 0.3.0, libc 0.2.191, proc-macro2 1.0.107, quote 1.0.47, rand_core 0.6.4, rustc_version 0.4.1, semver 1.0.28, serde 1.0.228, serde_core 1.0.228, serde_derive 1.0.228, serde_json 1.0.157, serde_spanned 0.6.9, sha2 0.10.9, syn 2.0.119, thiserror 2.0.17, thiserror-impl 2.0.17, toml 0.8.23, toml_datetime 0.6.11, toml_edit 0.22.27, toml_write 0.1.2, typenum 1.20.1, version_check 0.9.5 |
| MIT OR Apache-2.0 OR BSD-1-Clause | fiat-crypto 0.2.9 |
| MIT OR Zlib OR Apache-2.0 | miniz_oxide 0.8.9 |
| Unlicense OR MIT | memchr 2.8.4 |

Local wireless play between devices runs on pokopia-native's co-op module (`engine/peanuts/coop`, its `windows/src/coop` at
commit 035bd9c, MIT: "Copyright (c) 2026 the pokopia-native contributors" with the MIT permission notice in
[`LICENSE`](../engine/peanuts/coop/LICENSE)), as [Recompia](https://github.com/Dittobyte/Recompia) carries it at 75dae2f2. Recompia's relay UDP
extension in it (marked "relay UDP extension") comes from a GPL-3.0 repository, which the GPL-3.0 APK already covers. What was left out and the
local changes are in the module's [README](../engine/peanuts/coop/README.md). Thanks to them.

File-backed memory pools (the launcher's per-game **RAM saver (uses storage)**, `DM_MEM_FILEBACK`) come from [Anka Native](https://github.com/EddizEge/AnkaNative)
v0.2.2 by EddizEge (MIT, "Copyright (c) 2026 EddizEge" with the MIT permission notice in [LICENSE](../LICENSE)): `engine/gfx/vk_android/vka_fileback.h` and its test
`engine/host/tests/t_android_fileback.c` as they were there, the "File-backed pools" part of `engine/gfx/vk_android/vka_mem.c` with its hook in `engine/gfx/nvn/nvn_pool.c`, and the
"Shader-code pools" part of `engine/gfx/nvn/nvn_shpool.c` (`DM_VK_PLACE_SHADER_POOLS`, `DM_VK_SHPOOL_LOG`, `nvn_shader_code_readable`) with its hooks in the same file, fitted to
this host (here the default for every game on Android). Thanks to them.

Some fixes follow other projects' findings without copying their code: [kartnative](https://github.com/pahorema/kartnative) by pahorema (MIT) for
GPU-written sparse textures (`engine/gfx/vk_android/vka_tex.c`) and the per-primitive header of mesh programs (`packer/shader_split.py`), and
[switch2mac](https://github.com/azmasm/switch2mac) by azmasm (MIT outside `nx2_lower`) for the SPIR-V mesh entry points marked in the translator.. The translator's handling of
atomics in `AstOptimizer.cs`, of else-ifs for SPIR-V and of TMML's negative LOD, and the Android gather bias, follow
[nx2android](https://github.com/shirai91/nx2android) by Tung Pham (MIT, as nxnative: "Copyright (c) 2026 seedds" and the MIT permission notice in
[LICENSE](../LICENSE)), with the TMML finding from yuzu #10234 (no yuzu code); the changes are listed in
[third_party/ryujinx/README.md](../third_party/ryujinx/README.md). Thanks to them. The NSZ / XCZ reader in `engine/peanuts/import/nx_ncz.c` follows the file layout documented by [nsz](https://github.com/nicoboss/nsz) by nicoboss (MIT); no code of it is used.

The six default Miis (`mii_defs` in `engine/host/hle_mii.c`, `MiiStore.DEFAULTS` in the launcher's Mii editor) are the console's default Mii parameters as [Ryujinx](https://github.com/Ryubing/Ryujinx) (MIT, Copyright (c) Ryujinx Team and Contributors) and [Eden](https://git.eden-emu.dev/eden-emu/eden) (`src/core/hle/service/mii/types/raw_data.cpp`, GPL-3.0-or-later) hold them, converted to CharInfo values; the MIT permission notice is in [third_party/ryujinx/LICENSE.txt](../third_party/ryujinx/LICENSE.txt). Thanks to them.

The amiibo list (`app/src/main/res/raw/amiibo_db.tsv`: every amiibo's name, series and type, and what each does in which Switch game) is taken from the database of [AmiiboAPI](https://github.com/N3evin/AmiiboAPI) by Nevin Vu (MIT: "Copyright (c) 2017 Nevin Vu") by `scripts/amiibo-db.py`, at the commit its first line names; the app loads an amiibo's picture from AmiiboAPI's images when a page shows it, once the player has turned the pictures on (Settings › Users › amiibo pictures, off by default). The MIT permission notice is in [LICENSE](../LICENSE). No amiibo data, keys or dumps are part of the app. Thanks to them.

The launcher keeps check data beside each cheat file the player adds, in the Mistel Native Cheat Format (`.mncf`), with the Java library of
[Mistel](https://github.com/davdxpx/mistel)'s `format/` folder by davdxpx and the Mistel contributors (MIT: "Copyright (c) 2026 davdxpx and the Mistel contributors"),
shipped unchanged in [third_party/mistel/](../third_party/mistel/README.md) with its permission notice there (`LICENSE`) and the commit it came from (`MISTEL.sha256`).
Only that folder of Mistel is MIT; nothing of its GPL parts is in this repository.

The launcher draws the Miis (`app/src/main/java/dev/peanuts/mii/`) with the colour tables and the face's layout of [vee](https://github.com/j0lol/vee) by Jo Null (MIT or Apache-2.0, used here under MIT: "Copyright (c) Jo Null"), which took them from the decompilation of the Wii U's face library (FFL), and `MiiPixels.java` ports the BC4, BC5 and BC7 decoders of [bcdec](https://github.com/iOrange/bcdec) by Sergii Kudlai (MIT: "Copyright (c) 2022 Sergii Kudlai"); the MIT permission notice is in [LICENSE](../LICENSE). The Mii parts themselves are read from the player's own firmware at run time and are no part of this code. Thanks to them.

Animal Crossing: New Horizons' 60 fps choice (Game settings, Frame rate cap) uses ["ACNH 60 FPS + SpeedFix"](https://github.com/tmouh/acnh-60fps) v1.4.5 by tmouh, under the Creative Commons Attribution-NonCommercial 4.0 International licence ([CC BY-NC 4.0](https://creativecommons.org/licenses/by-nc/4.0/)): its main code patch for 3.0.3, converted to the rewriter's cut rows, and its four changed game files, converted to rows of changed bytes that the app applies to the player's own files (no game file is shipped). The mod's content is unchanged; `games/01006F8002326000/speedfix60/NOTICE.md` says what was converted and how. The NonCommercial term applies to that data. Thanks to tmouh.

ASTRAL CHAIN's frame step on 1.0.1 (Game settings, Frame rate cap) uses the timer and camera helpers of [AstralChain-Dynamic-FPS](https://github.com/yogesh1239/AstralChain-Dynamic-FPS) v1.1.1 by yogesh1239 (MIT): their instruction words, which the rewriter moves into its patch area. `games/01007300020FA000/frame_step_helpers.tsv` holds them with the MIT licence and its copyright notice. Thanks to them.

The Legend of Zelda: Ocarina of Time's cheat file (`games/0400486024DEC000/cheats/E0F3CCFAF50065AE.txt`) takes its list of game-data keys (which records hold the
rupees, the ammunition and the tokens) from [NX2navi-Trainer](https://github.com/Miragui/NX2navi-Trainer) by Miragui (MIT); no code of it is used: the pointer chain,
the record layout and the key function were found again in the game's code (the game note's "Cheats"). Thanks to them.

The launcher's gate on adb control commands (`AdbControl.java`, Settings › ADB control in `MainActivity.java` and `Prefs.java`) is ported from
[Anka Native](https://github.com/EddizEge/AnkaNative) 0.2.2 by EddizEge (MIT: "Copyright (c) 2026 seedds", "Copyright (c) 2026 EddizEge" and the MIT permission notice
in [LICENSE](../LICENSE)). Thanks to them.

The texture pool's read reports (`DM_VK_POOL_FB`: `vka_spv_pool_fb` in `engine/gfx/vk_android/vka_spvpatch.c`, "Texture pool reads" in `vka_tex_desc.c`) follow the design of
[Anka Native](https://github.com/EddizEge/AnkaNative) 0.2.2's texture-use feedback by EddizEge (MIT: "Copyright (c) 2026 seedds", "Copyright (c) 2026 EddizEge" and the MIT
permission notice in [LICENSE](../LICENSE)): a bit per texture ID set before each read of the pool, the bitmap copied out and cleared at each submission's end. Written
anew for this host, which rewrites the modules at pipeline time instead of in the shader library. Thanks to them.

The on-device packer's Python home (`assets/pack/python.zip`) carries, besides the [CPython](https://www.python.org/) Android build (PSF License),
[Capstone](https://www.capstone-engine.org/) 5.0.7 (BSD-3-Clause) and [python-lz4](https://github.com/python-lz4/python-lz4) 4.4.5 (BSD-3-Clause, with LZ4's BSD-2-Clause
sources). Since 0.2.2 the APK also carries `lib/arm64-v8a/libzbicdec.so`, which decodes the ZBIC segments of system 22.0.0+ modules for the packer's
`packer/nso.py`: [Zstandard](https://github.com/facebook/zstd) 1.5.7's decoder by Meta (BSD; zstd is BSD or GPL-2.0, the BSD terms are taken), unmodified, with
an independent reader of ZBIC's entropy tables and the ZBIC frame magic (MIT, Banana Native), written from a description of the format with no code from any other
ZBIC implementation ([third_party/zstd-zbic](../third_party/zstd-zbic/README.md), zstd's licence in its `LICENSE`). Thanks to
[Atmosphère](https://github.com/Atmosphere-NX/Atmosphere) and Yannik Marchand's [zbic](https://github.com/kinnay/zbic) for discovering and documenting the format.
On a PC or Mac the packer may instead use the zbic package from PyPI (GPL-2.0), which the user installs (`packer/environment.yml` lists it); it is not in the APK.

The translator `libdmsh_xlate.so` is compiled ahead of time with the [.NET](https://github.com/dotnet/runtime) 10 runtime (MIT: "Copyright (c) .NET Foundation and
Contributors"). `lib/arm64-v8a/libSPIRV-Tools-shared.so`, the packer's SPIR-V validator, is Khronos' [SPIRV-Tools](https://github.com/KhronosGroup/SPIRV-Tools) with
[SPIRV-Headers](https://github.com/KhronosGroup/SPIRV-Headers), both at the tag `vulkan-sdk-1.4.363.0` and unmodified (SPIRV-Tools Apache-2.0, SPIRV-Headers MIT; built by
`packer/dmsh_xlate_android/build_spirv_tools.sh`). Thanks to them.

The host (`libnxhost.so`), the launcher and the packer also carry these libraries from [third_party/](../third_party/README.md), where each folder holds its licence and says
what changed, if anything:

- [dav1d](https://code.videolan.org/videolan/dav1d) 1.5.4, the AV1 movie decoder: "Copyright (c) 2018-2025, VideoLAN and dav1d authors", BSD-2-Clause
  ([third_party/dav1d/COPYING](../third_party/dav1d/COPYING); contributors in `THANKS.md`).
- [libvpx](https://chromium.googlesource.com/webm/libvpx) 1.17.0, the VP8 and VP9 movie decoders: "Copyright (c) 2010, The WebM Project authors", BSD-3-Clause
  ([third_party/libvpx/LICENSE](../third_party/libvpx/LICENSE)), with Google's patent grant in [PATENTS](../third_party/libvpx/PATENTS).
- [stb_vorbis](https://github.com/nothings/stb) 1.22, the movies' Vorbis sound: "Copyright (c) 2017 Sean Barrett", MIT or public domain
  ([third_party/stb_vorbis/LICENSE](../third_party/stb_vorbis/LICENSE)).
- [Zstandard](https://github.com/facebook/zstd) 1.5.6's decompressor, which unpacks the shader library: "Copyright (c) Meta Platforms, Inc. and affiliates", BSD
  ([third_party/zstd/LICENSE](../third_party/zstd/LICENSE)).
- [libadrenotools](https://github.com/bylaws/libadrenotools) with liblinkernsbypass, which load a custom GPU driver: "Copyright (c) 2021, Billy Laws", BSD-2-Clause
  ([third_party/libadrenotools/LICENSE](../third_party/libadrenotools/LICENSE) and `lib/linkernsbypass/LICENSE`).
- [Mbed TLS](https://github.com/Mbed-TLS/mbedtls) 3.6.8, online play's TLS: "Copyright The Mbed TLS Contributors", Apache-2.0 or GPL-2.0-or-later
  ([third_party/mbedtls/LICENSE](../third_party/mbedtls/LICENSE) holds both texts; the APK carries that file as `assets/licenses/mbedtls-Apache-2.0.txt`).
- [Vulkan-Headers](https://github.com/KhronosGroup/Vulkan-Headers) 1.4.363: "Copyright 2015-2026 The Khronos Group Inc.", Apache-2.0 or MIT
  ([third_party/vulkan-headers/LICENSE.md](../third_party/vulkan-headers/LICENSE.md)).
- In the companion runtime: [unordered_dense](https://github.com/martinus/unordered_dense) 4.8.1 ("Copyright (c) 2022 Martin Leitner-Ankerl", MIT, the notice at the
  top of [third_party/ankerl/unordered_dense.h](../third_party/ankerl/unordered_dense.h)); [JSON for Modern C++](https://github.com/nlohmann/json) 3.12.0 ("2013 - 2025
  Niels Lohmann", MIT, [third_party/nlohmann/json.hpp](../third_party/nlohmann/json.hpp)); [stb](https://github.com/nothings/stb)'s stb_image 2.28, stb_image_resize
  0.97 and stb_image_write 1.16 ("Copyright (c) 2017 Sean Barrett", MIT or public domain, the text at the end of each file in [third_party/stb](../third_party/stb/);
  stb_image also in the importer); and Skyline's BCn decoder, after SwiftShader's ("Copyright (c) 2022 Skyline Team and Contributors", "Copyright 2019 The SwiftShader
  Authors", MPL-2.0: its source is [third_party/bc_decoder](../third_party/bc_decoder/) at the APK's commit).
- In the companion runtime, the ASTC texture decoder in [third_party/astc](../third_party/astc/): `astc.h` ("Copyright 2018 yuzu Emulator Project",
  GPL-2.0-or-later) and `astc.cpp` ("Copyright 2026 Eden Emulator Project", GPL-3.0-or-later, with a part under Apache-2.0: "2016 The University of North Carolina
  at Chapel Hill", FasTC), and `boost/container/static_vector.hpp`, a small stand-in for the one Boost type `astc.cpp` uses.
- The companion runtime itself, [`engine/peanuts/rt`](../engine/peanuts/rt/PORT.md), lifted from [Eden Duo](https://github.com/igawa6/eden-duo) and Eden:
  GPL-3.0-or-later ("Copyright 2026 Eden DSMod fork", "Copyright 2025 Eden Emulator Project", "Copyright 2026 igawa6", by the SPDX lines of its files).
  Both sit inside `libnxhost.so`, which is GPL-3.0-or-later as a whole (above).
- [Noto Sans](https://github.com/notofonts/latin-greek-cyrillic) Regular, subset, the font games fall back to: "Copyright 2022 The Noto Project Authors", SIL Open Font
  License 1.1 ([third_party/fonts/OFL.txt](../third_party/fonts/OFL.txt)); the APK carries the font with `OFL.txt` in `assets/fonts/`.
- [MacNativeGames](https://github.com/ly05010419/MacNativeGames): the five-frame time sampling in `engine/host/fpslocker_rows.h` and the visibility-counter lowering in
  the translator (`VertexCounterLowering`): "Copyright (c) 2026 MacNativeGames contributors", MIT ([third_party/macnativegames/LICENSE](../third_party/macnativegames/LICENSE));
  the APK carries the notice in `assets/licenses/frame-step-clock-MIT.txt`.
- The texture layout size algorithm in `engine/gfx/nvn/nvn_tex.c`, ported from [deko3d](https://github.com/devkitPro/deko3d)'s `source/dk_image.cpp`:
  "Copyright (C) 2018-2020 fincs", zlib license.
- `engine/gfx/nvn/include/nvn.h`: "Copyright (c) 2020 h1k421", MIT, the notice in the file. The occlusion queries in `engine/gfx/vk_android/vka_exec.c` follow
  Swap2-Native's: "Copyright (c) 2026 Swap2-Native contributors", MIT, the notice in [NOTICE](../NOTICE).

Thanks to them.

The Upscaler choice **SGSR 1** (`DM_VK_NDSR=4`, and `DM_VK_PRESENT_SGSR=1` for the picture scaled to the screen) runs Qualcomm's [Snapdragon Game Super Resolution 1](https://github.com/SnapdragonStudios/snapdragon-gsr),
ported to a compute shader in [`engine/gfx/vk_android/sgsr/ndsr_sgsr.comp`](../engine/gfx/vk_android/sgsr/ndsr_sgsr.comp) and to the present's fragment shader in
[`engine/gfx/vk_android/sgsr/sgsr_present.frag`](../engine/gfx/vk_android/sgsr/sgsr_present.frag), and built into the host as SPIR-V
(`engine/gfx/vk_android/vka_ndsr_sgsr.h`, `engine/gfx/vk_android/vka_present_sgsr.h`), under the BSD 3-Clause License:

> Copyright (c) 2023, Qualcomm Innovation Center, Inc. All rights reserved.
>
> Redistribution and use in source and binary forms, with or without modification, are permitted provided that the following conditions are met:
>
> 1. Redistributions of source code must retain the above copyright notice, this list of conditions and the following disclaimer.
> 2. Redistributions in binary form must reproduce the above copyright notice, this list of conditions and the following disclaimer in the documentation
>    and/or other materials provided with the distribution.
> 3. Neither the name of the copyright holder nor the names of its contributors may be used to endorse or promote products derived from this software
>    without specific prior written permission.
>
> THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
> IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE
> LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
> GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT
> LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

The shader file itself carries Qualcomm's 2025 header of the file it was ported from (`sgsr1_shader_mobile_edge_direction.frag`, SPDX-License-Identifier: BSD-3-Clause). Thanks to them.

The Vulkan replay's stand-in for NVN2's DLSS (`engine/gfx/vk_android/vka_dlss.c`) runs Qualcomm's [Snapdragon Game Super Resolution 2](https://github.com/SnapdragonStudios/snapdragon-gsr)
(GSR2) 3-pass shaders, adapted to compute passes in [`engine/gfx/vk_android/gsr2`](../engine/gfx/vk_android/gsr2/LICENSE) and compiled into the host (`gsr2/vka_gsr2_spv.h`):
Copyright (c) 2023-2024, Qualcomm Innovation Center, Inc. All rights reserved, under the BSD-3-Clause license, whose full text, conditions and disclaimer are in
[`engine/gfx/vk_android/gsr2/LICENSE`](../engine/gfx/vk_android/gsr2/LICENSE) and apply to the shaders in source and binary form. Its FSR 1 mode uses AMD's FidelityFX FSR 1
headers (MIT, [third_party/fidelityfx-fsr1](../third_party/fidelityfx-fsr1/LICENSE.txt)), as the present's FSR 1 does. Its FSR 3.1 mode (`vka_fsr3.c`) runs AMD FidelityFX
Super Resolution 3.1's upscaler passes from the FidelityFX SDK 1.1.4, compiled to SPIR-V (`engine/gfx/vk_android/fsr3/*.h`): Copyright (c) Advanced Micro Devices, Inc., under the MIT
license in [third_party/fidelityfx-fsr3](../third_party/fidelityfx-fsr3/LICENSE.txt).

Frame generation without `Lossless.dll` runs [ZeroFG](https://github.com/ZeroFGLabs/ZeroFG) by hy300leosquizz and the ZeroFG contributors, dual-licensed
Apache-2.0 or GPL-2.0-or-later and used here under Apache-2.0. It is shipped unmodified in [third_party/zerofg](../third_party/zerofg/PEANUTS.md) with both license
texts ([LICENSE](../third_party/zerofg/LICENSE), [LICENSE-GPL-2.0](../third_party/zerofg/LICENSE-GPL-2.0)), and the APK carries the Apache-2.0 text in
`assets/licenses/zerofg-Apache-2.0.txt`; ZeroFG has no NOTICE file. Its notice, as its
`ATTRIBUTION.md` asks:

```text
ZeroFG: frame generation for mobile GPUs
https://github.com/ZeroFGLabs/ZeroFG
Copyright 2026 hy300leosquizz and the ZeroFG contributors
Version: 1.3.0 (commit 1e4b887)
Used under: Apache-2.0
Local changes: none
```

Thanks to them.

`Lossless.dll` belongs to Lossless Scaling (proprietary, sold separately). It is never in this repository or in an APK: the user supplies their own copy, which the
launcher finds on the phone or lets the user pick, and copies into the app's private files.

Custom GPU drivers are never in this repository or in an APK either. The launcher's **Download…** (`DriverFetch.java`) fetches a driver zip only when the user
taps it, from the public GitHub release pages of [MrPurple666/purple-turnip](https://github.com/MrPurple666/purple-turnip),
[K11MCH1/AdrenoToolsDrivers](https://github.com/K11MCH1/AdrenoToolsDrivers), [whitebelyash/freedreno_turnip-CI](https://github.com/whitebelyash/freedreno_turnip-CI),
[Weab-chan/freedreno_turnip-CI](https://github.com/Weab-chan/freedreno_turnip-CI), [crueter/GameHub-8Elite-Drivers](https://github.com/crueter/GameHub-8Elite-Drivers)
and [StevenMXZ/Adreno-Tools-Drivers](https://github.com/StevenMXZ/Adreno-Tools-Drivers);
thanks to their authors. Each download keeps its own licence: Mesa's Turnip driver is MIT-licensed, Qualcomm's Adreno driver binaries are proprietary.

**The optional Mario Kart World camera and 2D layer aspect (`engine/host/android/mkw_wide.c`, with the five gates in `games/0400C3F00006E000/patches.py`) is GPL-3.0-or-later.**
The sites (the camera aspect stores, DrawInfo's projection getter calls and the rows read of 1.8.0) and the idea of widening a view's aspect where it is stored and keeping the 2D layer in the middle 16:9 come from adriadam10's [mkw-recomp](https://github.com/adriadam10/mkw-recomp) (MIT; `recomp/patches-mkw-180.txt`, `runtime/core/boot/patches.c`). The Android file re-expresses them as host callbacks on rewriter gates (the original instruction of a site is a branch in two cases, so the gates sit on the instruction before it), keeps the game's frame 16:9 and adds the vertical field-of-view correction for pictures narrower than 16:9. It lives under `engine/host/android/` so the Mac and iPhone builds do not include it.

**The optional Ocarina of Time camera and 2D layer aspect (`engine/host/android/oot_wide.c`, with the eight gates in `games/0400486024DEC000/patches.py`) is GPL-3.0-or-later.**
The camera, HUD, movie and save picture sites (the UI, movie and matrix sites are Ivan0xFF's, the save picture and the narrow-screen HUD Hookshot's own) and the idea of replacing the 16:9 ratio where the projection is read come from Jbuck7's GameBanana mod 737495 (Ocarina of Time 1.1.1 ultrawide), carried to the
NX2navi patch list `patches-v111.txt` by Ivan0xFF (MIT) and to [`nx2/oot_wide.py`](https://github.com/NotRexed/Hookshot) of Hookshot by NotRexed (GPL-3.0). The Android file re-expresses
them as host callbacks on rewriter gates and adds the vertical field-of-view correction for pictures narrower than 16:9. It lives under `engine/host/android/` so the Mac and iPhone builds do not include it.

**The optional Donkey Kong Bananza camera and 2D layer aspect (`engine/host/android/dkb_wide.c`, with its gates in `games/040074A01BF12000/patches.py`) is GPL-3.0-or-later.**
The idea of changing the scene camera's aspect and of scaling the UI projection where it is copied into the draw info (two of their four sites, `main+0x45f9dc` and `main+0x803c94`, are the layout projection setups gated here) come from the `dkbwide` patch set of Lucas-blip-png's
[dkb-pc-recomp](https://github.com/Lucas-blip-png/dkb-pc-recomp) (`recomp/patches-dkb458752.txt`, GPL-3.0). The Android file re-expresses them as host callbacks on rewriter gates, reads the camera's
values where the game uses them, squeezes the UI into the middle of the unchanged 16:9 frame instead of widening it, and adds the vertical field-of-view correction for pictures narrower than 16:9.
It lives under `engine/host/android/` so the Mac and iPhone builds do not include it. The shared parts of both games' callbacks are in `engine/host/android/wide_shape.h`.

**The optional Pokopia world-camera correction is GPL-3.0-or-later.**
[`engine/host/android/pkp_aspect.c`](../engine/host/android/pkp_aspect.c) adapts the camera/FOV handling in
[`runtime/games/pkp/render/pkp_aspect.cpp`](https://github.com/Dittobyte/Recompia/blob/75dae2f2ccdada74e6b8ba12ea7de30560a84221/runtime/games/pkp/render/pkp_aspect.cpp)
from Recompia revision `75dae2f2ccdada74e6b8ba12ea7de30560a84221`, whose file carries `SPDX-License-Identifier: GPL-3.0-or-later`.
The Android adaptation keeps the game's original aspect field and corrects its completed projection. The GPL implementation lives under
`engine/host/android/` so the Mac and iPhone host builds do not include it; the MIT files retain their own license.
