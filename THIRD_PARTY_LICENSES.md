# Lisensi Pihak Ketiga (Third-Party Licenses)

PrivaGecko memanfaatkan komponen dan daftar filter pihak ketiga berikut:

## 1. Mozilla GeckoView (`org.mozilla.geckoview:geckoview-arm64-v8a`)
- **Sumber:** https://firefox-source-docs.mozilla.org/mobile/android/geckoview/
- **Repositori Maven:** https://maven.mozilla.org/maven2/
- **Lisensi:** Mozilla Public License 2.0 (MPL-2.0) — https://www.mozilla.org/en-US/MPL/2.0/

## 2. AdGuard DNS Filter
- **Proyek:** https://github.com/AdguardTeam/AdguardSDNSFilter
- **URL Filter:** https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt
- **Lisensi:** GNU General Public License v3.0 (GPL-3.0) — https://github.com/AdguardTeam/AdguardSDNSFilter/blob/master/LICENSE
- **Penggunaan di PrivaGecko:** Aturan domain (`||domain^` dan pengecualian `@@||domain^`) dikompilasi saat build menjadi aset bawaan (`app/src/main/assets/adblock_ext/filters.txt.gz` dan `allowlist.txt`) serta dapat diperbarui secara online oleh pengguna.

## 3. ABPindo (Indonesian Adblock Rules)
- **Proyek:** https://github.com/ABPindo/indonesianadblockrules/
- **URL Filter:** https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt
- **Atribusi:** The ABPindo authors
- **Lisensi:** Lisensi ganda GNU General Public License v3.0 or later (GPL-3.0-or-later) dan Creative Commons Attribution-ShareAlike 3.0 Unported or later (CC-BY-SA-3.0+) — https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/LICENSE
- **Penggunaan di PrivaGecko:** Aturan domain iklan berbahasa Indonesia/Malaysia digabungkan saat build dan pembaruan online bersama AdGuard DNS Filter.

## 4. Pustaka AndroidX, Material Components, dan Kotlin
- **AndroidX & Material Components for Android (`androidx.*`, `com.google.android.material:material`):** Apache License 2.0
- **Kotlin & kotlinx.coroutines:** Apache License 2.0
- **JSON-java (`org.json:json`, test dependency):** The JSON License
- **JUnit 4 (`junit:junit`, test dependency):** Eclipse Public License 1.0
