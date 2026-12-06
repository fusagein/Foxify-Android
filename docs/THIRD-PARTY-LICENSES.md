# Third-Party Open-Source Licenses — Foxify Android

Foxify Android incorporates the following open-source components and assets. Full license texts are bundled inside the APK under `assets/notices/` and accessible offline from **Settings -> About -> Open-source licenses**.

| Component | Version / Source | License | Bundled Notice File |
|---|---|---|---|
| **sing-box (`libbox.aar`)** | `1.15.0-foxify` (based on `sagernet/sing-box`) | GNU General Public License v3.0 or later (`GPL-3.0-or-later`) | `assets/notices/GPL-3.0.txt`, `assets/notices/LICENSE-sing-box.txt` |
| **Tabler Icons** | `@tabler/icons` v3.28.1 (`tabler/tabler-icons`) | MIT License | `assets/notices/TABLER-LICENSE.txt` |
| **AndroidX & Jetpack Compose** | Compose BOM `2024.12.01`, Core KTX `1.15.0`, Lifecycle `2.8.7`, Activity `1.9.3` | Apache License 2.0 | Standard Apache-2.0 |
| **Kotlin Standard Library, Coroutines & Serialization** | Kotlin `2.1.0`, Coroutines `1.9.0`, Serialization `1.7.3` | Apache License 2.0 | Standard Apache-2.0 |
| **Square OkHttp** | `4.12.0` | Apache License 2.0 | Standard Apache-2.0 |
| **Inter Typeface** | Rasmus Andersson (`rsms/inter`) | SIL Open Font License 1.1 (`OFL-1.1`) | `assets/notices/OFL-1.1.txt` |
| **Vazirmatn Typeface** | Saber Rastikerdar (`rastikerdar/vazirmatn` v33.003) | SIL Open Font License 1.1 (`OFL-1.1`) | `assets/notices/LICENSE-Vazirmatn-OFL.txt` |
| **Country Flag Icons (`flag-icons`)** | Lipis (`lipis/flag-icons`) | MIT License | `assets/notices/LICENSE-flag-icons.txt` |

## GPLv3 Compliance Note
Because Foxify Android links with `libbox.aar` (`sing-box`, licensed under `GPL-3.0-or-later`), the complete Foxify Android source code (`Foxify-Android-Source.zip`) and build scripts (`scripts/build-libbox.sh`) are distributed alongside the binary `Foxify.apk` in accordance with the GNU General Public License v3.0.
