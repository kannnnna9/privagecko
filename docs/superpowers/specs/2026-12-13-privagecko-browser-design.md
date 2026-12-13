# Dokumen Desain: PrivaGecko — Browser Privasi Ringan Berbasis Mozilla GeckoView

**Tanggal:** 2026-12-13  
**Status:** Siap Ditinjau (Menunggu Persetujuan Pengguna)  
**Ukuran Pekerjaan:** Proyek penuh (aplikasi Android native baru dari nol, integrasi Mozilla GeckoView, built-in WebExtension AdBlock, pembaruan filter online, build APK rilis bertanda tangan, dan publikasi ke GitHub Release publik)

---

## 1. Ringkasan & Tujuan (Intent & Why)

**PrivaGecko** adalah aplikasi browser Android untuk penggunaan pribadi yang dirancang khusus sebagai browser *incognito permanen* (*ephemeral session*): setiap sesi penjelajahan otomatis bersih tanpa meninggalkan histori, cookie, atau penyimpanan situs ketika pengguna menekan tombol Reset atau menutup aplikasi. Selain menjawab kebutuhan pribadi pengguna atas browser ringan berprivasi tinggi yang aman dipakai berdampingan dengan aplikasi VPN, proyek ini juga berfungsi sebagai uji nyata (*end-to-end proof*) untuk membangun file `.apk` Android yang siap dipasang di perangkat dari lingkungan VM Linux ini.

Atas pilihan pengguna, aplikasi ini dibangun menggunakan **Mozilla GeckoView** (Pendekatan 2) untuk mendapatkan proteksi privasi tingkat engine yang independen dari Android System WebView bawaan ponsel, dipadukan dengan sistem **AdBlock Hybrid** (filter bawaan offline lengkap sejak build + opsi pembaruan filter online ala AdGuard DNS Filter tanpa mengganggu koneksi VPN).

---

## 2. Tujuan, Non-Tujuan, dan Anti-Tujuan

### Tujuan (Goals)
1. **Build & Distribusi APK Siap Pasang:** Menghasilkan file `.apk` rilis (*release-signed*, non-`debuggable`, ditandatangani dengan keystore lokal yang tidak pernah masuk git) yang terverifikasi, lalu menerbitkan kode sumber dan aset APK-nya ke **repositori GitHub publik & GitHub Release** agar dapat langsung diunduh dan dipasang di ponsel Android pengguna.
2. **Sesi Privat Permanen (*Ephemeral*):** Seluruh sesi dijalankan dalam mode privat (`GeckoSessionSettings.usePrivateMode(true)`) dengan pembersihan data total (histori, cookie, cache, DOM storage, IndexedDB, izin sementara tingkat engine, sesi autentikasi) secara otomatis saat keluar dari aplikasi maupun secara instan lewat tombol **Reset** satu ketukan.
3. **Proteksi Privasi Tingkat Engine:** Memanfaatkan GeckoView Enhanced Tracking Protection (`AntiTracking.STRICT`, isolasi cookie lintas situs / Total Cookie Protection, SafeBrowsing) serta `WindowManager.LayoutParams.FLAG_SECURE` untuk menyembunyikan pratinjau aplikasi di *Recent Apps* dan mencegah tangkapan layar.
4. **AdBlock Hybrid (Bawaan Lengkap + Update Online):**
   - **Filter Bawaan Offline Lengkap:** Dikompilasi saat waktu build dari gabungan **AdGuard DNS Filter** (~202.992 domain) + **ABPindo** (~465 domain iklan lokal Indonesia/Malaysia) + daftar pengecualian (~27 domain), menghasilkan **~203.290 domain unik** (~1,6 MB terkompresi gzip di dalam APK) lengkap dengan atribusi lisensi sumber.
   - **Pembaruan Online:** Tombol **Perbarui Filter** di Panel AdBlock untuk mengunduh versi terbaru langsung dari sumber resmi AdGuard DNS Filter (`https://adguardteam.github.io/AdGuardSDNSFilter/Filters/filter.txt`) dan ABPindo (`https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt`), disimpan terpisah dari data sesi browsing.
   - **Kontrol & Statistik Real-Time:** Saklar On/Off AdBlock serta penghitung dan daftar domain terblokir yang hanya hidup di RAM.
5. **UI Minimalis 1 Tab Berbahasa Indonesia:** Mengikuti tata letak minimalis yang telah ditinjau pengguna pada pratinjau interaktif (`browser_ui_mockup.html`, dirinci lengkap pada Bagian 5.B.3), dengan dukungan tema Terang/Gelap mengikuti sistem.
6. **Kompatibel 100% dengan VPN Pengguna:** Aplikasi tidak memakai `VpnService` maupun VPN lokal sehingga tidak memutus atau bentrok dengan aplikasi VPN pihak ketiga milik pengguna.

### Non-Tujuan (Non-Goals)
- Multi-tab, bookmark, riwayat browsing tersimpan, pengelola kata sandi / autofill, sinkronisasi akun.
- Penanganan unduhan file secara langsung di dalam PrivaGecko maupun download manager penuh (PrivaGecko menolak mengunduh/menulis file unduhan dari situs dan mengalihkannya ke pengunduh eksternal seperti 1DM+ lewat dialog konfirmasi + Android chooser).
- Pendaftaran aplikasi sebagai penerima tautan sistem (`ACTION_VIEW` untuk `http`/`https`) — aplikasi hanya dibuka dari ikon peluncur (*launcher-only*).
- Editor URL daftar filter kustom manual (versi awal menggunakan dua sumber resmi terkurasi di atas).
- Target platform iOS, desktop, atau web.
- Pengujian UI langsung di emulator Android dari dalam VM (karena VM tidak memiliki emulator maupun perangkat fisik tersambung).

### Anti-Tujuan (Anti-Goals)
- **Tidak ada** fitur *anti-detect*, spoofing hardware/device ID, atau manipulasi *browser fingerprint* untuk mengakali pembatasan pembuatan banyak akun atau sistem anti-abuse situs web.
- **Tidak ada** `VpnService` atau DNS VPN lokal di dalam APK.
- **Tidak ada** telemetri, analitik, crash reporter jarak jauh, atau penulisan log browsing ke penyimpanan permanen; URL yang dikunjungi, kueri pencarian, dan daftar domain yang diblokir **tidak pernah ditulis ke disk**.
- Pembersihan sesi (tombol Reset atau keluar aplikasi) **tidak boleh** menghapus daftar filter AdBlock hasil pembaruan online milik pengguna.

---

## 3. Batasan Lingkungan & Teknis (Constraints)

1. **Lingkungan Build VM:** Remote Linux VM Ubuntu 24.04 x86_64 dengan Android SDK (API 34–36, build-tools 33.0.2 / 34.0.0 / 35.0.0), OpenJDK 21, Gradle 8.8, disk kosong ~85 GB, dan RAM ~7,8 GB.
2. **Ketiadaan Emulator / Perangkat Uji di VM:** Tidak tersedia emulator Android ataupun perangkat `adb` fisik. Oleh karena itu, verifikasi di VM berfokus pada unit test JVM, keberhasilan kompilasi Gradle, dan inspeksi struktur/tanda tangan APK (`aapt2` dan `apksigner verify`). Pengujian interaktif di perangkat dilakukan oleh pengguna setelah mengunduh APK.
3. **Pembatasan Jaringan Repositori Maven:** Akses langsung ke `repo1.maven.org` / `repo.maven.apache.org` mengalami rate-limit (`HTTP 429`) dari VM ini. Konfigurasi Gradle (`settings.gradle.kts` / `build.gradle.kts`) wajib memprioritaskan `google()`, mirror Maven Central milik Google (`https://maven-central.storage-download.googleapis.com/maven2/`), Gradle Plugin Portal (`https://plugins.gradle.org/m2/`), dan repositori Mozilla (`https://maven.mozilla.org/maven2/`).
4. **Batas Transaksi IPC Android Binder (~1 MB):** Sinkronisasi daftar ~203 ribu domain (~4,2 MB teks mentah atau ~1,6 MB terkompresi) dari proses Kotlin ke WebExtension GeckoView melalui Native Messaging tidak dapat dikirim dalam satu pesan tunggal karena berisiko memicu `TransactionTooLargeException`. Pengiriman wajib dipecah ke dalam potongan (*chunks*, misalnya ≤200 KB per pesan).
5. **Mekanisme Pencegatan Request di GeckoView:** Berbeda dengan `WebViewClient.shouldInterceptRequest` pada Android WebView, GeckoView tidak menyediakan callback Kotlin per sub-resource untuk memblokir request domain secara kustom. Oleh karena itu, pemblokiran AdBlock berbasis daftar domain wajib diimplementasikan menggunakan **built-in WebExtension** resmi GeckoView (`WebExtensionController.installBuiltIn`) dengan API `browser.webRequest.onBeforeRequest` (`blocking`).

---

## 4. Pendekatan yang Dipertimbangkan & Pilihan Akhir

Tiga pendekatan arsitektur telah ditimbang bersama pengguna:

| Pendekatan | Mekanisme Inti | Kelebihan | Trade-Off / Alasan Pilihan |
| :--- | :--- | :--- | :--- |
| **1. Native Android (Kotlin + System WebView)** | Engine WebView bawaan OS + pencegatan `shouldInterceptRequest` di Kotlin | APK sangat ringan (~4–6 MB), pencegatan request paling sederhana | Bergantung pada versi & kebijakan Android System WebView bawaan ponsel |
| **2. Native Android (Kotlin + Mozilla GeckoView) — DIPILIH PENGGUNA** | Engine Gecko independen + Enhanced Tracking Protection + built-in WebExtension AdBlock | Privasi tingkat engine independen (mirip Firefox Focus), kontrol mode privat & ETP kuat | Ukuran APK jauh lebih besar (~90 MB untuk `arm64-v8a`), perlu built-in WebExtension untuk AdBlock kustom |
| **3. Flutter + Plugin WebView** | UI Dart/Flutter membungkus Android WebView via platform channel | Basis kode mudah diperluas lintas platform | Membawa engine Flutter (~20–30 MB) sementara di bawahnya tetap System WebView dengan overhead bridge per request |

**Pilihan Akhir:** **Pendekatan 2 (Native Android Kotlin + Mozilla GeckoView)** sesuai pilihan eksplisit pengguna.

---

## 5. Keputusan Desain & Perilaku Aplikasi

Bagian ini memisahkan keputusan langsung pengguna dari keputusan teknis yang diusulkan oleh tim desain agar pengguna dapat memeriksa setiap asumsi sebelum menyetujui.

### A. Keputusan Pengguna
- **Engine:** Menggunakan **Mozilla GeckoView** (Pendekatan 2).
- **Model AdBlock:** **Hybrid** — daftar bawaan offline lengkap sudah terisi di dalam APK sejak awal (dikompilasi dari **AdGuard DNS Filter** + **ABPindo**), ditambah fitur pembaruan filter secara online.
- **Konsep Inti Aplikasi:** Browser 1 tab super privat ala incognito yang menghapus histori saat keluar, dilengkapi tombol On/Off AdBlock dan kompatibel dengan pemakaian VPN eksternal.
- **Distribusi & Rilis:** Membuat repositori **GitHub publik** dan menerbitkan APK pada **GitHub Release publik** agar bisa langsung diunduh dan dicoba di ponsel Android pengguna.
- **Unduhan File:** PrivaGecko menolak mengunduh file sendiri dan mengarahkan URL unduhan ke aplikasi pengunduh eksternal (misalnya **1DM+**) lewat dialog konfirmasi + Android chooser.
- **Cara Buka Aplikasi:** *Launcher-only* — cukup dibuka dari ikon aplikasi PrivaGecko (tidak terdaftar sebagai browser penerima tautan sistem dari aplikasi lain).
- **Referensi Tampilan:** Layout minimalis berbahasa Indonesia sesuai pratinjau interaktif (`browser_ui_mockup.html`).

### B. Keputusan / Usulan Desain Kami (Untuk Diperiksa Pengguna)

#### 1. Arsitektur AdBlock Hybrid di GeckoView
- **Built-in WebExtension (`assets/adblock_ext/`):** Menggunakan Manifest V2 dengan izin `webRequest`, `webRequestBlocking`, `<all_urls>`, `geckoViewAddons`, dan `nativeMessaging`.
- **Pemuatan Daftar Awal & Override Online:**
  - Saat extension berjalan pertama kali, background script memuat daftar bawaan terkompresi `filters.txt.gz` dan `allowlist.txt` langsung dari paket extension via `fetch(browser.runtime.getURL(...))` dan `DecompressionStream('gzip')` ke dalam struktur `Set` di memori.
  - Jika sisi Kotlin mendeteksi adanya daftar hasil update online di `filesDir/adblock/domains.txt.gz`, Kotlin mengirimkannya secara bertahap dalam potongan (*chunked* ≤200 KB per pesan) melalui `WebExtension.Port` (Native Messaging) untuk menggantikan `Set` aktif di memori.
- **Cakupan Pemblokiran (`onBeforeRequest`):** Mencegat seluruh permintaan sub-resource (`script`, `image`, `sub_frame`, `xmlhttprequest`, `beacon`, `ping`, `media`, `object`, `stylesheet`, `font`, `other`) yang hostname atau parent domain-nya cocok dengan `blockedSet` dan tidak termasuk dalam `allowSet`.
  - *Usulan Desain:* Permintaan tipe **`main_frame`** (halaman utama yang sengaja dibuka pengguna) **tidak diblokir diam-diam** oleh AdBlock agar navigasi langsung tidak berakhir menjadi layar kosong/error tanpa penjelasan; perlindungan dari situs berbahaya pada navigasi utama tetap ditangani oleh SafeBrowsing bawaan GeckoView.
- **Kontrol Saklar `🛡️ On/Off` (*Usulan Desain*):** Mematikan atau menyalakan saklar di toolbar bawah maupun Panel AdBlock **hanya mengaktifkan/menonaktifkan pemblokiran daftar domain AdBlock pada built-in WebExtension** (AdGuard + ABPindo). Proteksi inti tingkat engine GeckoView (`AntiTracking.STRICT`, Total Cookie Protection / isolasi cookie, dan SafeBrowsing) tetap **selalu aktif** di latar belakang sesuai chip status `"Gecko ETP Aktif"`. Setiap perubahan saklar langsung memuat ulang halaman yang sedang terbuka (jika ada) agar hasilnya segera terlihat.
- **Statistik & Daftar Domain Terblokir (RAM Only):** WebExtension mengirim pembaruan jumlah blokir dan daftar ringkas domain terblokir ke Kotlin via Native Messaging (di-*throttle* agar tidak membebani UI). Data statistik hanya hidup di RAM dan langsung direset ke `0` setiap kali halaman utama berpindah ke navigasi baru atau saat pengguna menekan **Reset**.
- **Pembaruan Filter Online (`Perbarui Filter`):**
  - Saat pengguna menekan tombol **Perbarui Filter** di Panel AdBlock, aplikasi mengunduh ulang file filter mentah dari URL resmi **AdGuard DNS Filter** dan **ABPindo** melalui HTTPS di background thread.
  - Parser memproses aturan domain standar (`||domain^` dan pengecualian `@@||domain^`), mendeduplikasi hasilnya, mengompresi gzip, dan menyimpannya secara atomik ke `filesDir/adblock/domains.txt.gz` beserta `metadata.json` (tanggal pembaruan & jumlah domain).
  - Setelah tersimpan, daftar baru langsung disinkronkan via chunked Native Messaging ke WebExtension yang sedang aktif tanpa perlu me-restart aplikasi.
  - Jika unduhan gagal (misalnya offline atau timeout) atau hasil parsing kosong, daftar filter sebelumnya tetap dipertahankan dan aplikasi menampilkan pesan status error yang jelas di Panel AdBlock.

#### 2. Siklus Hidup Sesi Sementara, Izin Situs, Unduhan & Tautan Eksternal
- **Mode Privat Wajib:** Setiap `GeckoSession` dibuat dengan `GeckoSessionSettings.Builder().usePrivateMode(true)` dan `GeckoRuntime` dikonfigurasi dengan Enhanced Tracking Protection `AntiTracking.STRICT` (termasuk isolasi cookie lintas situs) serta `ContentBlocking.SafeBrowsing.DEFAULT`.
- **Peluncuran Aplikasi (`AndroidManifest.xml`):** Aplikasi hanya mendaftarkan `ACTION_MAIN` + `CATEGORY_LAUNCHER` (*launcher-only*), tanpa intent filter `ACTION_VIEW` untuk skema `http`/`https`.
- **Kebijakan Izin Situs (`PermissionDelegate`, *Usulan Desain*):** Untuk menjaga privasi maksimal serta tidak mencantumkan izin Android sensitif (`CAMERA`, `RECORD_AUDIO`, `ACCESS_FINE_LOCATION`) di `AndroidManifest.xml`, seluruh permintaan izin perangkat keras maupun pelacakan situs (lokasi, kamera, mikrofon, notifikasi, penyimpanan persisten) **ditolak otomatis** oleh aplikasi.
- **Penanganan Unduhan File (`ContentDelegate.onExternalResponse`):** Saat situs mengembalikan respons file unduhan, PrivaGecko **tidak** mengunduh atau menulis file apa pun di dalam aplikasi. Sebagai gantinya, aplikasi menampilkan dialog konfirmasi singkat berisi nama/URL file (disertai catatan bahwa aplikasi luar berjalan di luar sesi privat PrivaGecko) dengan pilihan **Buka di Pengunduh Eksternal**—yang membuka `Intent.ACTION_VIEW` melalui `Intent.createChooser` membawa URL dan MIME type agar pengguna dapat memilih aplikasi pengunduh seperti **1DM+**—atau **Batal**. Jika tidak ada aplikasi pengunduh yang cocok terpasang di perangkat, aplikasi menampilkan toast ramah bahwa tidak ada aplikasi pengunduh eksternal tersedia.
- **Penanganan Skema URI Eksternal (*Usulan Desain*):** Tautan berisiko atau intent aplikasi (`intent://`) tidak pernah otomatis meluncurkan aplikasi luar secara diam-diam; jika `intent://` memuat `browser_fallback_url` berskema `http`/`https`, URL fallback tersebut dibuka di tab tunggal PrivaGecko, jika tidak maka diblokir. Skema eksternal langsung seperti `tel:` atau `mailto:` hanya diproses setelah pengguna menyetujui dialog konfirmasi eksplisit (*"Buka tautan di aplikasi lain?"*).
- **Tombol `🗑️ Reset`:** Menutup `GeckoSession` yang sedang berjalan, memanggil `runtime.storageController.clearData(ClearFlags.ALL)`, menghapus state URL dan statistik blokir di RAM, membuat sesi privat baru yang bersih, kembali ke **Layar Awal**, dan menampilkan toast konfirmasi *"Sesi, cookie & histori terhapus"*.
- **Saat Keluar Aplikasi:**
  - Menekan tombol *Back* hingga keluar dari Layar Awal atau menggeser aplikasi keluar dari *Recent Apps* (`onTaskRemoved` melalui lightweight service siklus hidup + `onDestroy`) akan memicu penghapusan total `ClearFlags.ALL`.
- **Saat Pindah Aplikasi Sebentar (*Usulan Desain*):** Berpindah ke aplikasi lain di latar belakang (misalnya untuk mengaktifkan/mengganti server VPN atau menyalin OTP/tautan) **tidak** otomatis menghapus halaman yang sedang dibuka, sehingga alur penggunaan VPN bersama browser tetap nyaman.
- **Pertahanan Berlapis (*Cold Start Wipe*):** Setiap kali proses aplikasi baru dimulai (`Application` / `MainActivity` cold start), `runtime.storageController.clearData(ClearFlags.ALL)` tetap dijalankan lebih dulu sebelum halaman apa pun dimuat, guna menjamin tidak ada sisa data apabila proses sebelumnya dimatikan paksa oleh sistem Android.

#### 3. Alur Layar & Antarmuka Pengguna (1 Tab Minimalis, Bahasa Indonesia)
- **Struktur Bingkai Utama (Selalu Terlihat):** **Top Bar** dan **Bottom Bar** tetap tampil di semua kondisi layar (`Layar Awal`, `Halaman Browsing`, dan `Panel AdBlock`), mengapit area konten utama di bagian tengah.
- **Top Bar:**
  - **Pil Shield (`🛡️ <angka>` / `🛡️ Off`):** Menampilkan jumlah iklan/pelacak yang diblokir di halaman aktif (`0` saat di Layar Awal); mengetuknya membuka atau menutup **Panel AdBlock**.
  - **Bar Alamat & Pencarian:** Menampilkan ikon gembok HTTPS + host saat browsing, atau placeholder *"Cari via DuckDuckGo / URL..."* saat di Layar Awal. Mengetuk bar membuka input teks dengan keyboard; input yang tampak seperti domain/URL otomatis dilengkapi skema `https://`, sedangkan kata kunci pencarian otomatis diarahkan ke **DuckDuckGo** (`https://duckduckgo.com/?q=...`).
  - **Tombol Muat Ulang / Stop (`↻` / `✕`):** Memuat ulang halaman atau menghentikan pemuatan yang sedang berlangsung.
- **Progress Bar:** Garis indikator kemajuan tipis tepat di bawah Top Bar.
- **Tiga Tampilan Konten Utama (Di Antara Top Bar dan Bottom Bar):**
  1. **Layar Awal:** Ditampilkan saat pertama dibuka dan setelah Reset Sesi. Berisi ikon perisai, judul *"Sesi Privat Aktif"*, subjudul *"1 tab • Tidak menyimpan riwayat"*, kotak input pencarian cepat DuckDuckGo/URL, dan tiga chip status privasi (*"Histori hilang saat keluar"*, *"AdBlock aktif/nonaktif"*, *"Gecko ETP Aktif"*).
  2. **Halaman Browsing:** Area tampilan penuh `GeckoView`. Tautan dengan `target="_blank"` atau permintaan popup (`onNewSession`) diarahkan untuk dimuat pada **tab tunggal yang sama** agar tidak pernah menumpuk tab tersembunyi.
  3. **Panel AdBlock (Overlay Area Konten / Bottom Sheet Non-Destruktif):** Menggantikan/melapisi area konten utama saat pil Shield `🛡️` diketuk (tanpa menutup halaman di belakangnya; mengetuk pil Shield lagi atau tombol Back menutup panel dan kembali ke tampilan sebelumnya). Berisi saklar `AdBlock Offline + Online`, jumlah permintaan terblokir pada halaman aktif, daftar domain terblokir teratas (dari RAM), status sumber filter (`<jumlah> domain • Sumber: Bawaan / <tanggal update>`), tombol **Perbarui Filter** lengkap dengan indikator loading & pesan hasil, serta ringkasan status privasi (`Recent Apps: Tersembunyi`, `Mode: Private Gecko`).
- **Bottom Bar (4 Tombol):** `←` Kembali (atau kembali ke Layar Awal saat berada di halaman pertama sesi) | `→` Maju | `🛡️ On/Off` | `🗑️ Reset`.
- **Tema & Tampilan Sistem:** Menggunakan Material 3 dengan dukungan mode Terang/Gelap mengikuti pengaturan perangkat, serta `FLAG_SECURE` aktif pada window utama.

#### 4. Identitas Aplikasi & Target Build (*Usulan Desain*)
- **Nama Aplikasi:** `PrivaGecko`
- **Application ID:** `id.privagecko.browser`
- **Target ABI Default:** **`arm64-v8a`** menggunakan artefak `org.mozilla.geckoview:geckoview-arm64-v8a` (estimasi ukuran APK ~90 MB).
  - *Alasan:* Hampir seluruh ponsel Android modern sejak ~2018 memakai arsitektur ARM64; memilih `arm64-v8a` menghindari pembengkakan APK universal (`geckoview-omni`, ~240 MB). *(Dapat dengan mudah ditambahkan atau diganti ke `armeabi-v7a` jika ponsel target pengguna adalah perangkat 32-bit lama.)*
- **Konfigurasi SDK:** `minSdk = 26` (Android 8.0), `targetSdk = 35`, `compileSdk = 36`, menggunakan versi GeckoView stabil terbaru yang terverifikasi di Maven Mozilla (`162.0.20261204170453` atau versi stabil yang kompatibel dengan toolchain Android saat perencanaan).
- **Output & Distribusi APK:** Membangun APK rilis bertanda tangan (`assembleRelease`, non-`debuggable`, menggunakan keystore lokal yang dibuat saat build dan dikecualikan melalui `.gitignore` agar **tidak pernah** ter-commit ke repositori publik), memverifikasinya dengan `apksigner verify` dan `aapt2`, lalu membuat repositori **GitHub publik** (`privagecko`) dan mengunggah file APK ke **GitHub Release** (misalnya tag `v0.1.0`) agar dapat langsung diunduh ke ponsel pengguna.

---

## 6. Yang Diserahkan ke Implementor (What's Left to the Builder)

Hal-hal berikut sengaja diserahkan kepada tahap perencanaan implementasi (*writing-plans*) dan builder:
1. Penentuan versi pasti Android Gradle Plugin (AGP), Gradle wrapper, Kotlin, serta pustaka AndroidX/Material Components yang kompatibel dengan `geckoview-arm64-v8a` dan mirror Maven Central Google.
2. Pemilihan struktur UI Android native (disarankan Android View XML + Material Components agar ringan dan terhubung langsung ke view `GeckoView` tanpa wrapper tambahan) serta struktur paket Kotlin dan ViewModel/state management.
3. Implementasi skrip build-time (Python/Gradle task) untuk mengunduh, mem-parsing aturan `||domain^` dan `@@||domain^`, mendeduplikasi, menyertakan atribusi lisensi, dan mengompresi **AdGuard DNS Filter + ABPindo** ke `assets/adblock_ext/filters.txt.gz` dan `allowlist.txt`.
4. Desain rincian protokol pesan chunked Native Messaging (`start`, `chunk`, `commit`, `stats`, `toggle`) dan struktur lookup domain/subdomain di background script WebExtension agar pencarian ~203 ribu domain tetap cepat.
5. Rangkaian unit test JVM (parser filter AdGuard/ABPindo, logika pencocokan domain/subdomain + allowlist, resolver URL vs DuckDuckGo, penanganan URL unduhan/eksternal, logika chunking Native Messaging, serta state reset sesi) dan perintah verifikasi APK (`./gradlew testReleaseUnitTest assembleRelease` / `testDebugUnitTest`, `aapt2 dump badging`, `apksigner verify`).
6. Pembuatan keystore penandatanganan rilis lokal (terlindungi `.gitignore`, tidak pernah masuk git), inisialisasi repositori git yang bersih, pembuatan repositori **GitHub publik**, push kode sumber, dan publikasi APK terverifikasi ke **GitHub Release**.
