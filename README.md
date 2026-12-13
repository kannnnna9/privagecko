# PrivaGecko

Browser Android privasi ringan 1-tab berbasis **Mozilla GeckoView** (`arm64-v8a`) dengan sesi privat sementara (*ephemeral session*), penghapusan data otomatis, dan **AdBlock Hybrid** (filter bawaan AdGuard DNS Filter + ABPindo + pembaruan filter online).

## Fitur Utama (Rancangan)
- **Sesi Privat Permanen:** Setiap sesi menggunakan mode privat GeckoView, Enhanced Tracking Protection `STRICT`, Total Cookie Protection, SafeBrowsing, dan `FLAG_SECURE`.
- **AdBlock Hybrid (~203K Domain):** Daftar domain terkompresi dari AdGuard DNS Filter + ABPindo dibundel langsung di APK dan dapat diperbarui secara online lewat Panel AdBlock.
- **Ramah VPN:** Tidak menggunakan `VpnService` atau VPN lokal.
- **Launcher-Only & Tanpa Unduhan Lokal:** Tidak menangkap intent tautan sistem dan mengalihkan unduhan file ke aplikasi pengunduh eksternal.

## Struktur Awal Proyek
- `app/` — Modul aplikasi Android `:app` (`id.privagecko.browser`, `arm64-v8a`)
- `scripts/build_filters.py` — Skrip Python untuk mengunduh, menggabungkan, mendeduplikasi, dan mengompresi AdGuard DNS Filter + ABPindo ke `app/src/main/assets/adblock_ext/`
- `docs/superpowers/` — Dokumen desain dan rencana implementasi

## Mengompilasi Ulang Filter Bawaan
```bash
python3 -m unittest scripts/test_build_filters.py -v
python3 -m scripts.build_filters --output app/src/main/assets/adblock_ext
```

## Lisensi & Atribusi
Lihat [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) untuk daftar lisensi komponen pihak ketiga (Mozilla GeckoView MPL-2.0, AdGuard DNS Filter GPL-3.0, dan ABPindo GPL-3.0+ / CC-BY-SA-3.0+).
