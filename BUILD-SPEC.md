# SSHKU Rebuild — Build Spec Sprint 1 (MVP)

Keputusan user 5 Des 2026: bangun ulang dari nol. Executor: agy CLI di VM ini (akun kiroone57). Orkestrasi & verifikasi: Muse.

## Stack (deviasi terpaksa dari PRD Flutter)
Gradle terblokir di VM ini (sandbox mencegat TCP loopback Java), jadi Flutter tidak bisa build di sini. Gunakan jalur manual yang sudah terbukti:
- Kotlin native, tanpa Gradle: aapt2 + kotlinc + d8 + apksigner.
- JDK: ~/workspace/jdk21/bin/java. SDK: ~/workspace/android-sdk (platform android-35, build-tools 35.0.0). kotlinc: ~/workspace/tools/kotlin-1.9.24/kotlinc/bin/kotlinc.
- Referensi pola build: ~/workspace/goals/aplikasi-clone-android/CATATAN-BUILD.md (baca bagian build manualnya).
- SSH/SFTP: JSch (com.github.mwiede:jsch) satu jar dari Maven Central; nonaktifkan kompresi bila jzlib tidak ada.
- Paket: id.sshku.app. minSdk 26, targetSdk 35. UI: Android Views programmatic (tanpa Compose, tanpa AndroidX besar; gunakan framework murni + Material via android.R bila perlu).

## Fitur MVP (Sprint 1A Docker + 1B SFTP + inti SSH minimal)
1. Daftar server: tambah/ubah/hapus (nama, host, port, username, password), tersimpan lokal (SharedPreferences). Password tidak ditulis ke log.
2. Terminal: layar exec sederhana — input command, output teks, riwayat sesi.
3. Docker: daftar container via `docker ps -a --format '{{json .}}'`; aksi start/stop/restart/rm dengan dialog konfirmasi; logs `docker logs --tail 200`; empty state bila docker tidak ditemukan (exit code/stderr dikenali).
4. SFTP: browser direktori dengan breadcrumb; download ke folder unduhan aplikasi; upload via pemilih berkas sistem; delete/rename/mkdir terkonfirmasi; info berkas (ukuran, izin, path).
5. Tier: pemilih tier lokal (Free/Pro/Premium) di Pengaturan untuk pengujian. Free SFTP = teaser: hanya server pertama, kedalaman maks 2, aksi berkas terkunci. Docker Sprint 1 seluruhnya Free.
6. Error states: timeout/disconnect/permission denied menampilkan penyebab + tombol coba lagi.

## Di luar MVP ini
Images/Volumes/Exec Docker, Stats/Compose/Wizard, editor SFTP, antrean transfer, billing nyata, AI Agent, grup server, app lock, backup.

## Keluaran wajib
- build.sh yang dapat diulang dari bersih.
- APK debug ter-sign: ~/workspace/goals/sshku-sprint-1/sshku-debug.apk
- BUILD-REPORT.md: perintah build, hasil verifikasi (aapt2 dump badging, apksigner verify, daftar kelas utama di dex), keterbatasan yang diketahui.
- Semua pekerjaan di bawah ~/workspace/goals/sshku-sprint-1/app/ (jangan /tmp untuk file besar).

## Verifikasi Muse setelah agy selesai
- APK ada, badging benar (paket id.sshku.app), tanda tangan valid.
- Dex memuat kelas JSch dan kelas aplikasi utama.
- Tidak ada kredensial uji yang tertanam di kode/APK.
