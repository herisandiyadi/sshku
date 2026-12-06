# SSHKU — Build Spec Gelombang 3 (Task Kode Tersisa)

Keputusan user 5 Des 2026: lanjutkan gelombang 3 untuk task kode yang tersisa. Basis: gelombang 2 terverifikasi (2.0.0-wave2). Executor: agy CLI VM. Verifikasi: Muse.

## Ruang lingkup (dari 13 task Backlog; yang murni kode)
1. **Docker backend interface + connection probe**: abstraksi backend Docker (interface setara DockerService), probe mendeteksi ketersediaan Docker via SSH dan keberadaan docker_commander_server di host (proses/port), badge jalur aktif di UI (SSH fallback / commander terdeteksi), routing otomatis ke SSH bila commander tidak ada. Bila protokol docker_commander_server terdokumentasi publik dan dapat diimplementasikan sebagai klien HTTP, implementasikan; bila tidak, laporkan batasnya jujur di laporan — jangan mengarang protokol.
2. **Docker Network list & management**: daftar network, inspect, create, remove terkonfirmasi, connect/disconnect container.
3. **AI Test Connection**: tombol uji koneksi per provider di Pengaturan dengan hasil jelas (sukses/gagal + sebab), tanpa membocorkan API key.
4. **AI sequential command execution**: rencana multi-langkah dari AI dieksekusi berurutan; setiap langkah tetap preview + konfirmasi eksplisit; berhenti pada kegagalan; blocklist tetap berlaku per langkah.
5. **AI Task List & Task Detail**: riwayat tugas AI persisten (prompt, langkah, status, output ringkas) dengan layar daftar dan detail; tanpa API key di penyimpanan riwayat.
6. **Pengujian Docker/SFTP**: perluas uji JVM untuk logika UI-state Docker dan SFTP; bila instrumented widget test dapat dikompilasi manual tanpa emulator, sertakan sumbernya dan bukti kompilasi; bila tidak, catat batasnya jujur.

## Di luar ruang lingkup gelombang 3
- Google Play Billing nyata (butuh Play Console), beta release, Play Store assets, QA regresi penuh (butuh perangkat nyata).

## Keluaran wajib
- build.sh tetap dapat diulang; APK baru menimpa sshku-debug.apk, versionCode naik dari 2.
- BUILD-REPORT-WAVE3.md: pemetaan per task, hasil verifikasi build + uji JVM, dan keterbatasan jujur (termasuk status transport docker_commander dan widget test).
- Tidak ada kredensial/API key uji tertanam.
