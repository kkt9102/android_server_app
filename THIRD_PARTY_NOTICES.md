# Third-party notices

PhoneServer original application code is MIT. Bundled programs, libraries and firmware retain the licenses below. They are not all MIT.

QEMU and PRoot run as separate executable programs. Source archives, build recipes and local changes accompany each binary release as a corresponding-source asset.

Package-level labels may cover tools not shipped in this APK. Original per-file license texts and corresponding source take precedence.

| Component | Version | Shipped component license | Source |
|---|---|---|---|
| dtc | 1.8.1 | GPL-2.0-or-later OR BSD-2-Clause (libfdt) | [upstream](https://git.kernel.org/pub/scm/utils/dtc/dtc) |
| glib | 2.90.2 | LGPL-2.1-or-later | [upstream](https://developer.gnome.org/glib/) |
| libandroid-shmem | 0.7 | BSD 3-Clause | [upstream](https://github.com/termux/libandroid-shmem) |
| libandroid-support | 29-1 | Apache-2.0, MIT | [upstream](https://github.com/termux/libandroid-support) |
| libiconv | 1.19.1 | LGPL-2.1-or-later (library) | [upstream](https://www.gnu.org/software/libiconv/) |
| libslirp | 4.9.7 | BSD 3-Clause, MIT | [upstream](https://gitlab.freedesktop.org/slirp/libslirp) |
| libtalloc | 2.5.0 | LGPL-3.0-or-later (talloc library) | [upstream](https://talloc.samba.org/talloc/doc/html/index.html) |
| pcre2 | 10.49 | BSD 3-Clause | [upstream](https://pcre2project.github.io/pcre2/) |
| proot | 5.1.107.104 | GPL-2.0-or-later; linked talloc is LGPL-3.0-or-later | [upstream](https://proot-me.github.io/) |
| qemu-common | 1:11.1.4 | GPL-2.0 (QEMU); firmware separately licensed | [upstream](https://www.qemu.org) |
| zlib | 1.4 | ZLIB | [upstream](https://www.zlib.net/) |

## Additional bundled components

- xterm.js 5.5.0: MIT; notice in app/src/main/assets/terminal/LICENSE-xterm.
- AndroidX, Kotlin standard library, Apache Commons libraries: Apache-2.0 (see Maven dependency notices).
- Gradle wrapper: Apache-2.0.
- QEMU EDK II firmware is separately licensed; full bundled notices are provided in firmware/edk2-licenses.txt.
- Ubuntu is downloaded from Canonical during installation and retains its package-specific licenses; it is not included in the APK.
- Test-only SSHJ, Bouncy Castle, JUnit and AndroidX Test are build/test dependencies and are not included in the application APK.

No AGPL Berkeley DB, JACK, SPICE, PulseAudio or GStreamer is included in the server-minimal runtime.

See third_party/runtime-source-lock.json for exact source URLs and archive hashes. Full upstream license texts are included in the APK assets and the corresponding-source release archive.
