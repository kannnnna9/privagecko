# PrivaGecko

**PrivaGecko** (`id.privagecko.browser`, `v0.1.0`) adalah browser Android privasi ringan 1-tab berbasis **Mozilla GeckoView** (`arm64-v8a`) dengan sesi privat sementara (*ephemeral session*), pembersihan data otomatis, pencarian bawaan DuckDuckGo, dan **AdBlock Hybrid** (daftar filter bawaan **AdGuard DNS Filter + ABPindo** ~203 ribu domain yang dapat diperbarui secara online).

---

## Fitur Utama

- **Sesi Privat Permanen (*Ephemeral Session*):**
  - Setiap `GeckoSession` selalu berjalan dengan `usePrivateMode(true)` dan `useTrackingProtection(true)`.
  - `GeckoRuntime` dikonfigurasi dengan Enhanced Tracking Protection `AntiTracking.STRICT`, Total Cookie Protection (`ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS`), dan `SafeBrowsing.DEFAULT`.
  - Layar aplikasi dilindungi oleh `WindowManager.LayoutParams.FLAG_SECURE` sehingga konten halaman disembunyikan di *Recent Apps* dan tidak dapat di-screenshot.
- **Pembersihan Data Otomatis (`ClearFlags.ALL`):**
  - Data sesi, cookie, cache, dan penyimpanan situs dibersihkan otomatis saat aplikasi dimulai (*cold start*), saat tombol **Reset** di bilah bawah ditekan, serta saat aplikasi di-swipe dari *Recent Apps* melalui `SessionCleanupService`.
- **AdBlock Hybrid (~203K Domain + Pembaruan Online):**
  - Mesin pemblokiran berjalan di dalam WebExtension bawaan Manifest V2 (`"incognito": "spanning"`) menggunakan `webRequest.onBeforeRequest` (`blocking`) khusus untuk sub-resource (skrip, gambar, XHR/fetch, frame, media, dsb.) tanpa memblokir navigasi utama (`main_frame`).
  - Memuat ~203.290 domain terblokir dan daftar pengecualian (*allowlist*) dari aset bawaan **AdGuard DNS Filter + ABPindo**, dengan tombol cepat **On/Off** di bilah bawah serta **Panel AdBlock** untuk melihat jumlah permintaan diblokir (hanya di RAM), daftar domain terblokir teratas, dan tombol **Perbarui Filter** (pembaruan online atomik ke `filesDir/adblock/` yang tetap aman ketika **Reset** ditekan).
- **Ramah VPN & Minim Izin:**
  - Tidak menggunakan `VpnService` atau VPN lokal sehingga dapat digunakan bersamaan dengan VPN apa pun.
  - Hanya mendeklarasikan izin `INTERNET` dan `ACCESS_NETWORK_STATE`; seluruh permintaan izin sensitif dari situs (kamera, mikrofon, lokasi, notifikasi, penyimpanan persisten) ditolak secara otomatis.
- **Launcher-Only & Pengunduh Eksternal:**
  - Tidak mendaftarkan intent handler `http`/`https` sistem agar tidak mengubah browser default perangkat.
  - Tidak mengunduh atau menyimpan file di penyimpanan internal: tautan unduhan dialihkan melalui dialog konfirmasi ke aplikasi pengunduh eksternal pilihan pengguna (misalnya 1DM+).

---

## Target Perangkat & Catatan Arsitektur (`arm64-v8a`)

- **Arsitektur ABI:** Khusus **`arm64-v8a`** (64-bit ARM — umum pada hampir seluruh ponsel Android modern). Perangkat 32-bit (`armeabi-v7a`) atau emulator x86/x86_64 tanpa dukungan `arm64-v8a` tidak didukung.
- **Versi Android:** Minimum **Android 8.0 (API 26)**, `targetSdk = 35`, `compileSdk = 36`.
- **Kompresi Native Library:** Build release mengaktifkan `packaging.jniLibs.useLegacyPackaging = true` sehingga pustaka native GeckoView `arm64-v8a` dikompresi di dalam APK (ukuran APK rilis ~95 MB, jauh lebih ringkas dibandingkan mode tanpa kompresi).

---

## Cara Pemasangan (Install APK)

1. Unduh file APK rilis (`PrivaGecko-v0.1.0-arm64-v8a.apk` atau `app-release.apk`) untuk perangkat Android `arm64-v8a`.
2. Di perangkat Android Anda, buka file APK dari pengelola file atau browser. Jika diminta, aktifkan izin **Instal aplikasi tidak dikenal** (*Install unknown apps*) pada **Pengaturan**.
3. Konfirmasi pemasangan hingga selesai, lalu buka **PrivaGecko** dari laci aplikasi (*app drawer*).
4. *(Opsional via ADB dari komputer)*:
   ```bash
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```
5. *(Catatan)*: Karena PrivaGecko bersifat *launcher-only*, ia tidak muncul sebagai pilihan browser default untuk tautan `http`/`https`. Untuk mengunduh file dari halaman web, pastikan Anda memiliki aplikasi pengunduh eksternal (misalnya **1DM+**) terpasang di perangkat.

---

## Panduan Build & Pengujian Lokal

### Prasyarat
- **JDK 21** (atau toolchain Java 17+)
- **Android SDK** (`compileSdk` 36, Android SDK Build-Tools `35.0.0`)
- **Python 3.12** & **Node.js 22** (untuk compiler aset filter dan unit test WebExtension JS)
- **Gradle Wrapper** (`./gradlew`, Gradle `8.14.9`)

### 1. Mengompilasi Ulang Filter Bawaan *(Opsional)*
```bash
python3 -m unittest scripts/test_build_filters.py -v
python3 -m scripts.build_filters --output app/src/main/assets/adblock_ext
```

### 2. Menjalankan Pengujian & Lint
```bash
python3 -m unittest scripts/test_build_filters.py -v
node --test scripts/test_webext_matcher.mjs
./gradlew :app:testReleaseUnitTest :app:lintVitalRelease
```

### 3. Membangun APK Debug
```bash
./gradlew :app:assembleDebug
```
Output debug berada di `app/build/outputs/apk/debug/app-debug.apk`.

### 4. Membangun APK Release Bertanda Tangan (*Signed Release*)
Repositori publik tidak menyertakan keystore maupun kredensial penandatanganan. Jika Anda langsung meng-clone repositori tanpa konfigurasi signing, skrip Gradle tetap dapat dievaluasi dengan bersih (menghasilkan APK release tanpa tanda tangan jika `assembleRelease` dijalankan).

Untuk menghasilkan APK release bertanda tangan:

1. Buat keystore PKCS12 di luar direktori repositori:
   ```bash
   keytool -genkeypair -v \
     -keystore "$HOME/.android/privagecko-release.jks" \
     -storetype PKCS12 \
     -keyalg RSA \
     -keysize 2048 \
     -validity 10000 \
     -alias privagecko
   ```
2. Konfigurasikan penandatanganan melalui **salah satu** dari dua cara berikut (jangan pernah men-commit keystore atau kredensial ke git):
   - **Cara A — File `keystore.properties` di root repositori** *(sudah diabaikan oleh `.gitignore`)*:
     ```properties
     storeFile=/path/ke/privagecko-release.jks
     storePassword=<kata-sandi-keystore>
     keyAlias=privagecko
     keyPassword=<kata-sandi-key>
     ```
   - **Cara B — Environment variable**:
     - `PRIVAGECKO_KEYSTORE_PATH`
     - `PRIVAGECKO_STORE_PASSWORD`
     - `PRIVAGECKO_KEY_ALIAS`
     - `PRIVAGECKO_KEY_PASSWORD`
3. Jalankan build release dan verifikasi tanda tangan APK:
   ```bash
   ./gradlew :app:assembleRelease
   $ANDROID_HOME/build-tools/35.0.0/apksigner verify --verbose --print-certs \
     app/build/outputs/apk/release/app-release.apk
   ```
   Output APK berada di `app/build/outputs/apk/release/app-release.apk`.

---

## Struktur Proyek

- `app/` — Modul Android `:app` (`id.privagecko.browser`, target `arm64-v8a`)
  - `app/src/main/java/id/privagecko/browser/adblock/` — Parser, domain matcher, penyimpanan atomik, pembaruan filter online, dan bridge WebExtension
  - `app/src/main/java/id/privagecko/browser/navigation/` — Resolver URL/DuckDuckGo, kebijakan navigasi (`intent://` / skema eksternal), dan handoff pengunduh eksternal
  - `app/src/main/java/id/privagecko/browser/session/` — State controller, provider `GeckoRuntime`, dan `SessionCleanupService`
  - `app/src/main/java/id/privagecko/browser/ui/` — `PrivaGeckoApp`, `BrowserViewModel`, `MainActivity`, adapter statistik RAM, layout XML Material 3
  - `app/src/main/assets/adblock_ext/` — Built-in Manifest V2 WebExtension & aset filter bawaan
  - `app/src/test/` — Unit test JVM untuk seluruh komponen Kotlin
- `scripts/` — Skrip Python `build_filters.py` beserta unit test Python dan Node.js (`test_webext_matcher.mjs`)
- `docs/superpowers/` — Dokumen spesifikasi desain dan rencana implementasi
- `THIRD_PARTY_LICENSES.md` — Rincian lisensi dan atribusi komponen pihak ketiga

---

## Kredit & Lisensi

PrivaGecko berdiri di atas karya proyek sumber terbuka berikut:
- **Mozilla GeckoView** (`org.mozilla.geckoview:geckoview-arm64-v8a`) — Mozilla Public License 2.0 (MPL-2.0)
- **AdGuard DNS Filter** (`AdguardSDNSFilter`) — GNU General Public License v3.0 (GPL-3.0)
- **ABPindo** (*Indonesian Adblock Rules*) — GPL-3.0-or-later / CC-BY-SA-3.0+
- **AndroidX, Material Components for Android, dan Kotlin** — Apache License 2.0

Lihat [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) untuk daftar lengkap sumber, tautan lisensi, dan atribusi pihak ketiga.
