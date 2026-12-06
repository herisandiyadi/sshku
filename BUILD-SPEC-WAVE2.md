# SSHKU — Build Spec Gelombang 2 (Semua Task Tersisa)

Keputusan user 5 Des 2026: lanjutkan hingga semua task. Basis: MVP Sprint 1 yang sudah terverifikasi (app/ + build.sh). Executor: agy CLI VM. Verifikasi: Muse.

## A. Docker Sprint 2–4 (task #9–#26)
- Images: daftar, pull (input nama), delete terkonfirmasi. Volumes: daftar baca. Exec: input command + output di container.
- Tier checker + lock widget Pro/Premium di semua layar berbayar; paywall UI dengan harga Pro $3.99/bln, Premium $9.99/bln; pembelian lokal sandbox (tanpa Play Billing nyata) + restore.
- Stats Premium: CPU/RAM polling berhenti saat aplikasi di latar. Compose: deteksi project, up/down/restart terkonfirmasi.
- Creation Wizard: image → nama → port → env → review → create. Formulas: daftar layanan populer satu ketuk dengan ringkasan.
- Error handling timeout/disconnect konsisten; caching daftar container.

## B. SFTP Sprint 2–3 (task #11–#23)
- Editor teks Premium: buka/simpan berkas teks, penyorotan sederhana yaml/json/env/sh, indikator belum tersimpan.
- Antrean transfer: pause/resume/cancel; bulk select + bulk download.
- Bookmark per server; permission editor chmod visual; disk usage (statvfs via df); copy/move antar direktori.
- Berkas besar streaming; resume transfer dari offset; sort/filter, grid/list, berkas tersembunyi.
- Error states: permission denied, timeout, connection lost mempertahankan posisi direktori.

## C. AI Agent Terminal (Premium, BYOK)
- Pengaturan: pilih provider OpenAI/Gemini/Claude, simpan API key lokal (tidak pernah ke log/riwayat).
- Input bahasa alami → command dari provider via HTTPS; preview wajib; semua command butuh konfirmasi eksplisit (tanpa auto-run).
- Blocklist pola destruktif ditolak sebelum eksekusi; klasifikasi risiko Safe/Caution/Dangerous tampil di preview.
- Abort task berjalan; maksimal satu background task per koneksi; riwayat command lokal.
- Kunci tidak valid / provider belum diatur: error jelas, bukan crash.

## D. Inti SSH yang belum ada di MVP
- Autentikasi SSH key: impor private key PEM (dengan passphrase opsional).
- Grup server; riwayat command persisten; quick commands tersimpan.
- App lock: PIN lokal (biometrik bila jar AndroidX Biometric dapat disertakan manual; bila tidak, PIN saja dan catat keterbatasan).
- Backup/restore konfigurasi server ke berkas JSON via pemilih berkas sistem.
- Password server disimpan terenkripsi AES-GCM dengan kunci Android Keystore; host key: simpan fingerprint pertama dan peringatkan bila berubah.

## Keluaran wajib
- build.sh tetap dapat diulang; APK baru menimpa sshku-debug.apk, versionCode naik.
- BUILD-REPORT-WAVE2.md: fitur per task (# Docker/SFTP/AI), hasil verifikasi build, keterbatasan jujur (termasuk billing sandbox dan status uji server nyata).
- Tidak ada kredensial/API key uji tertanam di kode atau APK.
