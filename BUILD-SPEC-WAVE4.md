# SSHKU — Build Spec Gelombang 4 (Custom API Provider)

Permintaan user 5 Des 2026: tambahkan custom API untuk pilihan AI providers. Basis: gelombang 3 terverifikasi (2.0.0-wave3). Executor: agy CLI VM. Verifikasi: Muse.

## Ruang lingkup
- Pilihan provider baru **Custom (OpenAI-compatible)** di Pengaturan AI, sejajar OpenAI/Gemini/Claude.
- Field custom: Base URL (wajib HTTPS; terima juga http hanya untuk localhost/127.0.0.1 dengan peringatan jelas), API key (opsional untuk endpoint lokal tanpa auth), nama model.
- API key custom disimpan terenkripsi Android Keystore seperti provider lain; tidak pernah ke log, riwayat tugas, atau backup JSON.
- Semua alur AI yang ada berlaku untuk custom: Test Connection, preview wajib + konfirmasi eksplisit, blocklist, sequential execution, Task List/Detail (provider tercatat sebagai Custom + model, tanpa key).
- Format permintaan mengikuti OpenAI Chat Completions (`/v1/chat/completions` relatif terhadap Base URL yang dinormalisasi; tangani Base URL yang sudah berakhiran `/v1`).
- Validasi Base URL dan model sebelum simpan; error jaringan/HTTP ditampilkan jelas berbahasa Indonesia.
- Perluas uji JVM: normalisasi Base URL, parser respons custom, sanitasi key.

## Keluaran wajib
- build.sh tetap dapat diulang; APK baru menimpa sshku-debug.apk, versionCode naik dari 3.
- BUILD-REPORT-WAVE4.md: pemetaan fitur, hasil verifikasi build + uji JVM, keterbatasan jujur.
- Tidak ada kredensial/API key uji tertanam.
