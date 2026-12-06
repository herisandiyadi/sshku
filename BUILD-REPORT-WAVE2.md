# SSHKU — Build Report Gelombang 2 (Wave 2)

Tanggal build: **5 Desember 2026**
Paket Android: **`id.sshku.app`**
Versi: **`2.0.0-wave2`** (`versionCode = 2`, naik dari `1` di Sprint 1 MVP)
Output APK: `/home/hatch/workspace/goals/sshku-sprint-1/sshku-debug.apk`
Ukuran APK: **1.172.096 byte** (~1,2 MB; `classes.dex` tunggal 3.420.184 byte)
SHA-256 APK: `cf3dcb3646c1e65e96e4346084bb46633b67e19bfa8472d314de627b80445e89`

---

## 1. Stack & Reproducible Build

Aplikasi melanjutkan basis Sprint 1 MVP (**Kotlin native + Android Framework Views**, tanpa Gradle, tanpa Compose, tanpa AndroidX) dengan toolchain lokal:

- JDK: `~/workspace/jdk21`
- Android SDK: `~/workspace/android-sdk` (`platforms/android-35`, `build-tools/35.0.0`)
- Kotlin Compiler: `~/workspace/tools/kotlin-1.9.24/kotlinc` (mengompilasi 23 berkas `.kt` dengan 0 error & 0 warning)
- SSH/SFTP: `com.github.mwiede:jsch:0.2.26` (`app/libs/jsch-0.2.26.jar`, kompresi `none`)
- AI Agent HTTPS: `javax.net.ssl.HttpsURLConnection` + `org.json` bawaan Android (nol dependensi eksternal tambahan)
- Enkripsi lokal: `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit) + `SHA-256` bersalt untuk PIN

### Perintah build bersih (reproducible)

```bash
cd ~/workspace/goals/sshku-sprint-1
./build.sh
```

Hasil eksekusi bersih `./build.sh` (tercatat di `build-wave2.log`): **exit code 0** (0 error, 0 warning, durasi ~101 detik).

---

## 2. Pemetaan Fitur Gelombang 2 per Modul & Task

### A. Docker Sprint 2–4 (Task #9–#26)
Implementasi di `DockerService.kt`, `DockerTabView.kt`, `TierPolicy.kt`, `PaywallDialog.kt`, `UiKit.kt`, `AppPreferences.kt`:

1. **Containers (Free — Sprint 1 + Caching & Error Handling Gelombang 2)**
   - Daftar container dengan filter pencarian, aksi terkonfirmasi (`start`, `stop`, `restart`, `rm`/`rm -f`), dan viewer logs `--tail 200`.
   - **Caching daftar container per server** (`AppPreferences.saveDockerCache` / `getDockerCache`): cache langsung tampil dengan timestamp saat membuka tab dan tetap menjadi fallback informatif saat terjadi timeout/disconnect (disertai kartu error + tombol Coba Lagi).
2. **Images (Pro)**
   - Daftar image (`docker images --format '{{json .}}'`), **Pull Image** (dialog input nama image + validasi + eksekusi `docker pull`), dan **Delete terkonfirmasi** (`docker rmi` dengan opsi `docker rmi -f`).
3. **Volumes (Pro)**
   - Daftar baca (`docker volume ls --format '{{json .}}'`) beserta dialog inspeksi (`docker volume inspect <name>`).
4. **Container Exec (Pro)**
   - Dialog `Exec` pada container untuk memasukkan perintah + preset cepat (`ls -la`, `env`, `ps aux`, `cat /etc/os-release`) yang menjalankan `docker exec <target> sh -c <cmd>` dan menampilkan stdout/stderr + exit code + salin output.
5. **Tier Checker, Lock Widget & Paywall Sandbox**
   - `TierPolicy` + `FeatureGate` memeriksa batas fitur Free / Pro / Premium secara terpusat.
   - `UiKit.makeTierLockCard(...)` menampilkan kartu kunci Pro/Premium di semua sub-tab/layar berbayar dengan tombol menuju `PaywallDialog`.
   - `PaywallDialog.kt` menampilkan harga **Pro ($3.99/bln)** dan **Premium ($9.99/bln)**, pembelian lokal sandbox (label jelas tanpa Play Billing nyata), nomor struk sandbox lokal, serta tombol **Restore Pembelian**.
6. **Live Stats (Premium)**
   - Polling metrik CPU/RAM/Net I/O/Block I/O/PIDs (`docker stats --no-stream --format '{{json .}}'`) tiap 3,5 detik dengan tombol Jeda/Lanjut manual.
   - **Berhenti otomatis di latar**: `MainActivity.onPause()` / `onStop()` memanggil `dockerTab.setAppInForeground(false)` dan berpindah tab memanggil `dockerTab.onTabHidden()`, yang membatalkan seluruh callback polling `Handler`.
7. **Docker Compose (Premium)**
   - Deteksi project via `docker compose ls --all --format json` dengan fallback otomatis ke label container (`com.docker.compose.project`) agar kompatibel dengan Compose v2 maupun v1.
   - Aksi terkonfirmasi **Up (`up -d`)**, **Restart**, dan **Down** (menampilkan nama project dan pratinjau perintah di dialog konfirmasi).
8. **Container Creation Wizard (Premium)**
   - Stepper 5 langkah: `1. Image → 2. Nama Container & Restart Policy → 3. Port Mapping (host:container) → 4. Env Vars (KEY=VALUE) → 5. Review (menampilkan perintah docker run final) → Create`.
9. **Formulas 1-Ketuk (Premium)**
   - Katalog 8 layanan populer siap pakai (Nginx, Redis, PostgreSQL 16, MariaDB 11, MongoDB 7, Adminer, Uptime Kuma, Gitea) lengkap dengan ringkasan, port & env default, tombol **Deploy 1-Ketuk** terkonfirmasi, serta tombol **Ubah di Wizard**.

### B. SFTP Sprint 2–3 (Task #11–#23)
Implementasi di `SftpService.kt`, `SftpTransferManager.kt`, `SyntaxHighlighter.kt`, `SftpTextEditorDialog.kt`, `SftpTabView.kt`:

1. **Editor Teks Premium (`SftpTextEditorDialog.kt`, `SyntaxHighlighter.kt`)**
   - Buka dan simpan berkas teks UTF-8 langsung dari/ke server (batas aman 2 MB).
   - Penyorotan sintaks sederhana untuk **YAML/YML**, **JSON**, **ENV/INI/CONF**, dan **SH/BASH**.
   - Indikator perubahan belum tersimpan (`● Belum disimpan` vs `✓ Tersimpan`) + dialog konfirmasi bila menutup/memuat ulang saat ada perubahan belum disimpan.
   - Terkunci di bawah tier Premium dengan CTA Paywall.
2. **Antrean Transfer + Bulk Select & Bulk Download (`SftpTransferManager.kt`, `SftpTabView.kt`)**
   - Antrean unduh/unggah dengan status real-time (`Antre`, `Berjalan`, `Dijeda`, `Selesai`, `Gagal`, `Dibatalkan`), progress bar byte & persentase.
   - Kontrol **Jeda (Pause)**, **Lanjutkan dari Offset (Resume)**, dan **Batalkan (Cancel)** per item.
   - Mode **Pilih Banyak (Bulk Select)** dengan tombol Pilih Semua dan **Unduh Terpilih (N)** ke antrean transfer.
3. **Streaming Berkas Besar & Resume dari Offset (`SftpService.kt`)**
   - Unduh dan unggah memakai buffer streaming 32 KB (tidak memuat seluruh berkas ke RAM).
   - Resume unduhan membaca panjang berkas lokal yang sudah tersimpan lalu membuka `sftp.get(remotePath, null, offset)` dan menulis secara append.
   - Resume unggahan memeriksa ukuran berkas remote via `sftp.lstat`, melompat (`RandomAccessFile.seek(offset)`), lalu menulis dengan mode `ChannelSftp.APPEND`.
4. **Bookmark per Server, Chmod Visual, Disk Usage, Copy/Move**
   - **Bookmark per server**: simpan direktori aktif, lompat cepat, atau hapus bookmark per `serverId`.
   - **Chmod visual**: matriks 3×3 (`Owner`/`Group`/`Others` × `Read`/`Write`/`Exec`) tersinkronisasi langsung dengan oktal (`0755`) & simbolik (`rwxr-xr-x`), diterapkan via `sftp.chmod` terkonfirmasi.
   - **Disk Usage (`statvfs` via `df`)**: menjalankan `df -B1 -P <path>` via SSH exec dengan fallback `sftp.statVFS` untuk menampilkan filesystem, mount point, total, terpakai, tersedia, dan persentase.
   - **Copy & Move antar direktori**: dialog tujuan (bisa pilih cepat dari bookmark) + konfirmasi, menjalankan `cp [-r]` untuk copy dan `sftp.rename` untuk move.
5. **Sort/Filter, Grid/List, Berkas Tersembunyi & Error States**
   - Pencarian real-time di direktori aktif, pengurutan (Nama/Ukuran/Tanggal/Tipe), toggle tampilan **Grid 2 kolom / List**, dan toggle berkas tersembunyi (`.dot`).
   - Penanganan error `permission denied`, `timeout`, dan `connection lost` **mempertahankan posisi direktori aktif (`currentPath`)** dan daftar sebelumnya tanpa mereset browser.

### C. AI Agent Terminal (Premium, BYOK)
Implementasi di `AiCommandSafety.kt`, `AiAgentService.kt`, `TerminalTabView.kt`, `SettingsTabView.kt`:

1. **Pengaturan BYOK (`SettingsTabView.kt`, `AppPreferences.kt`)**
   - Pilihan provider **OpenAI**, **Google Gemini**, dan **Anthropic Claude** beserta kustomisasi nama model.
   - API key disimpan lokal terenkripsi **Android Keystore AES-256-GCM**, dikirim khusus lewat header HTTPS (`Authorization`, `x-goog-api-key`, `x-api-key` — tidak pernah di query URL), dan tidak pernah ditulis ke log, pesan error, backup JSON, maupun riwayat command.
2. **Natural Language → Command via HTTPS + Preview & Approval Wajib**
   - Memanggil endpoint HTTPS resmi masing-masing provider dan mem-parsing respons JSON/code-block menjadi pratinjau perintah + penjelasan.
   - **Tanpa auto-run**: hasil AI selalu tampil di kartu Preview terlebih dahulu dan memerlukan penekanan tombol **Konfirmasi & Jalankan** diikuti dialog konfirmasi eksplisit.
3. **Blocklist Destruktif & Klasifikasi Risiko (`AiCommandSafety.kt`)**
   - **Blocklist keras** (ditolak di UI maupun di `AiAgentService.executeConfirmedCommand`): `rm -rf /`, `--no-preserve-root`, fork bomb, `dd`/`mkfs`/`wipefs`/`shred` ke block device `/dev/*`, `chmod -R`/`chown -R` pada `/`, `curl|wget ... | sh|bash`, `shutdown`/`reboot`/`poweroff`/`halt`, `mv / /dev/null`.
   - Klasifikasi risiko **Safe** (hijau), **Caution** (kuning), dan **Dangerous** (merah) tampil dinamis di preview (otomatis diperbarui bila pengguna menyunting perintah di kotak preview).
4. **Abort, Batas 1 Background Task per Koneksi, Riwayat Lokal & Error Jelas**
   - `activeTasksByServer` membatasi maksimal 1 background task berjalan per server; tombol **Abort Task** memutus koneksi HTTPS atau menutup channel SSH aktif secara langsung.
   - Riwayat command AI disimpan lokal (tanpa API key).
   - Provider belum diatur / API key kosong / HTTP 401/403/404/429 / timeout / offline ditangani dengan pesan error berbahasa Indonesia yang jelas tanpa crash.

### D. Inti SSH (Fitur Tambahan di Atas MVP)
Implementasi di `CryptoBox.kt`, `TofuHostKeyRepository.kt`, `SshClientManager.kt`, `BackupManager.kt`, `PinLockOverlay.kt`, `ServerTabView.kt`, `TerminalTabView.kt`, `SettingsTabView.kt`, `MainActivity.kt`:

1. **Autentikasi SSH Key (PEM + Passphrase Opsional)**: pilih metode `Password` atau `SSH Key (PEM)` di form server, impor berkas `.pem`/private key via pemilih berkas sistem (`ACTION_OPEN_DOCUMENT`) atau tempel langsung, disertai passphrase opsional dan validasi header PEM.
2. **Grup Server**: setiap server memiliki atribut grup (default `Umum`), chip filter grup di tab Server, badge grup di kartu server, dan saran cepat grup yang sudah ada saat menambah/mengubah server.
3. **Riwayat Command Persisten**: riwayat eksekusi Terminal disimpan di `AppPreferences` (hingga 100 entri terbaru) dan dimuat ulang otomatis saat aplikasi dibuka kembali.
4. **Quick Commands Tersimpan**: daftar quick command tersimpan secara persisten dengan preset awal dan dialog tambah/ubah/hapus (ketuk `+ Quick Cmd`, `Kelola`, atau tekan lama tombol quick command).
5. **App Lock (PIN Lokal)**: PIN 4–6 digit disimpan sebagai hash `SHA-256` bersalt acak (bukan plaintext), mengunci aplikasi lewat overlay `PinLockOverlay` pada saat buka aplikasi dan saat kembali dari latar, dengan opsi aktifkan/ubah/nonaktifkan PIN di Pengaturan.
6. **Backup / Restore JSON via Pemilih Berkas Sistem**: ekspor melalui `ACTION_CREATE_DOCUMENT` (pilihan aman tanpa kredensial atau menyertakan kredensial; API key AI tidak pernah diekspor) dan impor melalui `ACTION_OPEN_DOCUMENT` dengan pratinjau ringkasan serta pilihan **Gabungkan (Merge)** atau **Timpa Semua (Replace)**.
7. **Enkripsi Password & Rahasia dengan Android Keystore AES-GCM**: `CryptoBox.kt` mengenkripsi password server, private key PEM, passphrase, dan API key AI memakai kunci AES-256-GCM di `AndroidKeyStore` (format `enc:v1:<iv>:<ciphertext>`), dengan migrasi transparan untuk data Sprint 1 lama.
8. **Host Key TOFU & Peringatan Perubahan**: menggantikan `StrictHostKeyChecking=no` dengan `TofuHostKeyRepository` (`StrictHostKeyChecking=yes`). Fingerprint `SHA256:...` disimpan otomatis pada koneksi pertama; bila berubah pada koneksi berikutnya, koneksi langsung diblokir (`ErrorKind.HOST_KEY_CHANGED`) dengan perbandingan fingerprint lama vs baru serta tombol konfirmasi eksplisit **Perbarui Host Key** dan menu **Kelola Host Keys** di Pengaturan.

---

## 3. Hasil Verifikasi Build & Pengujian

### 3.1 `apksigner verify --verbose sshku-debug.apk`

```text
Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): false
Verified using v4 scheme (APK Signature Scheme v4): false
Verified for SourceStamp: false
Number of signers: 1
```

### 3.2 `aapt2 dump badging sshku-debug.apk`

```text
package: name='id.sshku.app' versionCode='2' versionName='2.0.0-wave2' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
uses-permission: name='android.permission.INTERNET'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
application-label:'SSHKU'
launchable-activity: name='id.sshku.app.ui.MainActivity'  label='' icon=''
```

### 3.3 `zipalign -c -p 4 sshku-debug.apk`

- Hasil: **ZIPALIGN OK** (exit code 0).

### 3.4 Inventaris Kelas `classes.dex` (`dexdump`)

- Total kelas di `classes.dex`: **1.793 kelas** (`id.sshku.app.*`: 479 kelas termasuk inner/lambda; `com.jcraft.jsch.*`: 329 kelas).
- Kelas inti baru Gelombang 2 yang terverifikasi hadir di DEX: `CryptoBox`, `PinHasher`, `TofuHostKeyRepository`, `AbortSignal`, `BackupManager`, `FeatureGate`, `SftpTransferManager`, `AiCommandSafety`, `AiAgentService`, `PaywallDialog`, `PinLockOverlay`, `SyntaxHighlighter`, `SftpTextEditorDialog`, beserta pembaruan `DockerService`, `DockerTabView`, `SftpService`, `SftpTabView`, `TerminalTabView`, `ServerTabView`, `SettingsTabView`, dan `MainActivity`.

### 3.5 Unit Test Logika Inti (JVM)

- Eksekusi `app/src/test/java/id/sshku/app/CoreLogicTest.kt`: **LULUS (`ALL WAVE 2 CORE LOGIC TESTS PASSED!`)**.
- Cakupan pengujian:
  1. Redaksi rahasia pada `ServerConfig.toString()` (password, PEM key, passphrase) dan validasi format PEM.
  2. `CryptoBox` AES-256-GCM enkripsi/dekripsi, kompatibilitas migrasi plaintext lama, penolakan ciphertext yang dimodifikasi (tamper detection), serta `PinHasher` (salted SHA-256 & validasi 4–6 digit).
  3. `TofuHostKeyRepository`: simpan otomatis koneksi pertama (`OK`), deteksi tipe kunci (`ssh-ed25519`), verifikasi cocok (`OK`), dan pemblokiran kunci berubah (`CHANGED` + detail fingerprint lama vs baru).
  4. `TierPolicy` & `FeatureGate`: harga Pro `$3.99/bln`, Premium `$9.99/bln`, dan seluruh pembatasan Free/Pro/Premium untuk Docker, SFTP, dan AI Agent.
  5. Parser & builder `DockerService`: Images, Volumes, Stats, Compose JSON + perintah aksi Compose, perintah `docker run` Creation Wizard, dan daftar Formulas.
  6. Helper `SftpService` & `SyntaxHighlighter`: konversi oktal/simbolik `chmod`, parser output POSIX `df`, filter/sort/berkas tersembunyi, serta deteksi bahasa YAML/JSON/ENV/SHELL.
  7. `AiCommandSafety` & `AiAgentService`: pemblokiran seluruh pola destruktif (`rm -rf /`, fork bomb, `dd /dev/sda`, `curl | bash`, `reboot`), klasifikasi `SAFE`/`CAUTION`/`DANGEROUS`, parser JSON balasan LLM, sanitasi API key, dan pemetaan HTTP 401.
  8. `BackupManager`: roundtrip ekspor/impor JSON mode aman (tanpa rahasia) maupun mode lengkap (dengan rahasia).

### 3.6 Audit Keamanan & Kredensial Tertanam

- Pemindaian seluruh kode sumber `app/src/main` dan string dalam `classes.dex`: **BERSIH** — tidak ada API key OpenAI/Gemini/Claude, private key nyata, password uji, maupun alamat IP server nyata yang tertanam.
- Logging: hanya 2 pemanggilan `Log.w` di `SshClientManager.kt` yang hanya mencatat `host:port` dan nama kelas exception — tidak pernah mencatat password, PEM key, passphrase, atau API key.
- URL jaringan: seluruh endpoint AI Agent menggunakan `https://`; manifest tetap menjaga `android:usesCleartextTraffic="false"` dan `android:allowBackup="false"`.

---

## 4. Keterbatasan Jujur (Known Limitations)

1. **Billing Lokal Sandbox (Tanpa Google Play Billing Nyata)**: Pembelian Pro ($3.99/bln), Premium ($9.99/bln), dan Restore pada `PaywallDialog` adalah simulasi lokal tersimpan di `SharedPreferences` untuk pengujian seluruh tier lock & alur upgrade tanpa integrasi Play Billing Library / Google Play Console.
2. **App Lock Hanya Menggunakan PIN Lokal (Tanpa Biometrik AndroidX)**: Karena pipeline build manual tanpa Gradle/AAR tidak menyertakan dependensi transitif AndroidX Biometric (`androidx.biometric` + `fragment` + `appcompat`), App Lock diimplementasikan menggunakan PIN lokal 4–6 digit (disimpan sebagai hash SHA-256 bersalt).
3. **Status Pengujian Server Nyata & Provider AI Nyata**: Lingkungan VM build ini tidak memiliki emulator Android dan sandbox jaringan membatasi uji koneksi TCP/SSH end-to-end langsung dari aplikasi Android. Seluruh logika protokol, parser, kriptografi, TOFU host key, safety blocklist, dan build APK telah terverifikasi secara otomatis di VM, namun **uji end-to-end pada perangkat Android fisik terhadap server SSH/Docker/SFTP nyata dan API key BYOK nyata (OpenAI/Gemini/Claude)** tetap perlu dijalankan saat verifikasi perangkat oleh pengguna/Muse.
4. **Enkripsi Android Keystore di Perangkat Nyata**: `CryptoBox` memanfaatkan `AndroidKeyStore` (API 26+). Di JVM desktop, logika AES-GCM diuji melalui `encryptWithKey`/`decryptWithKey`; perilaku penyedia `AndroidKeyStore` spesifik vendor perlu diverifikasi pada perangkat Android fisik.
5. **Koneksi SSH Stateless per Operasi**: Sama seperti MVP, setiap operasi SSH/Docker/SFTP membuka dan menutup sesi secara bersih agar stabil pada perpindahan jaringan seluler, namun tidak menyediakan shell PTY interaktif penuh (mis. `vim`/`htop` interaktif) — perintah berjalan via `ChannelExec` dan `docker exec sh -c`.
6. **Upload Antrean SFTP Menyalin Berkas ke Cache Sementara**: Karena `Uri` dari Android Storage Access Framework tidak mendukung random-access seek secara seragam untuk resume offset unggahan, berkas yang dipilih disalin sementara ke `cacheDir/sftp_upload_stage` lalu otomatis dihapus setelah unggahan selesai.
