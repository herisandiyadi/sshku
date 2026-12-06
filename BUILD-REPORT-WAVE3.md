# SSHKU — Build Report Gelombang 3 (Wave 3)

Tanggal build: **5 Desember 2026**
Paket Android: **`id.sshku.app`**
Versi: **`2.0.0-wave3`** (`versionCode = 3`, naik dari `2` di Wave 2)
Output APK: `/home/hatch/workspace/goals/sshku-sprint-1/sshku-debug.apk`
Ukuran APK: **1.241.728 byte** (~1,2 MB; `classes.dex` tunggal 3.611.708 byte)
SHA-256 APK: `810adee67421ca01ced0a4e0f8b13e5d2809572d264c444b36160f71267fa0cd`

---

## 1. Stack & Reproducible Build

Aplikasi melanjutkan basis Wave 2 (**Kotlin native + Android Framework Views**, tanpa Gradle, tanpa Compose, tanpa AndroidX) dengan toolchain lokal:

- JDK: `~/workspace/jdk21`
- Android SDK: `~/workspace/android-sdk` (`platforms/android-35`, `build-tools/35.0.0`)
- Kotlin Compiler: `~/workspace/tools/kotlin-1.9.24/kotlinc` (**27 berkas `.kt`** di `app/src/main/java`, 0 error & 0 warning)
- SSH/SFTP: `com.github.mwiede:jsch:0.2.26` (`app/libs/jsch-0.2.26.jar`, kompresi `none`)
- AI Agent HTTPS: `javax.net.ssl.HttpsURLConnection` + `org.json` bawaan Android (nol dependensi eksternal tambahan)
- Enkripsi lokal: `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit) + `SHA-256` bersalt untuk PIN

### Perintah build bersih (reproducible)

```bash
cd ~/workspace/goals/sshku-sprint-1
./build.sh
```

Hasil eksekusi bersih `./build.sh` (tercatat di `build-wave3.log`): **exit code 0** (0 error, 0 warning, durasi 1 menit 55 detik).

---

## 2. Pemetaan Fitur Gelombang 3 per Task

### Task 1 — Docker Backend Interface + Connection Probe & Active Route Badge
Implementasi di `DockerBackend.kt`, `DockerService.kt`, `DockerTabView.kt`, `UiStateLogic.kt`, `Models.kt`:

1. **Abstraksi `DockerBackend`**:
   - Interface `DockerBackend` menstandarkan seluruh kontrak operasi Docker (probe, containers, logs, images, volumes, networks, exec, stats, compose, container creation).
   - `DockerSshBackend` mengimplementasikan seluruh operasi Docker melalui SSH exec.
   - `DockerService` berperan sebagai router & cache hasil probe per `serverId`, memilih backend aktif lewat `resolveBackend(server)` dan merutekan otomatis ke `DockerSshBackend`.
2. **Connection Probe (`DockerConnectionProbe`)**:
   - Satu round-trip SSH ringan mendeteksi:
     1. Ketersediaan binary `docker`, versi Docker CLI/Engine, dan kesiapan Docker daemon (`docker info`).
     2. Keberadaan `docker_commander_server` pada host (binary di PATH, proses berjalan via `pgrep`/`ps`, serta port default `8099` yang listening via `ss`/`netstat`).
   - Memetakan hasil probe ke `DockerRoute`:
     - `SSH_FALLBACK` (`Jalur: SSH Fallback`) — Docker siap, `docker_commander_server` tidak terdeteksi.
     - `COMMANDER_DETECTED_SSH_ROUTE` (`Commander terdeteksi → Jalur SSH`) — `docker_commander_server` terdeteksi di host, tetapi eksekusi tetap diarahkan aman lewat SSH karena tidak ada spesifikasi protokol HTTP/WS lintas bahasa yang terdokumentasi publik.
     - `UNAVAILABLE` (`Jalur: Docker Tidak Tersedia`) — Docker CLI tidak ditemukan atau daemon tidak aktif/izin ditolak.
3. **Active Route Badge di UI (`DockerTabView.kt`)**:
   - Bar status jalur aktif tampil di bagian atas tab Docker lengkap dengan badge berwarna (`POSITIVE`/`WARNING`/`DANGER`/`NEUTRAL`), versi Docker, tombol **Probe** ulang, dan dialog detail probe saat diketuk.

### Task 2 — Docker Network List & Management
Implementasi di `DockerService.kt`, `DockerBackend.kt`, `DockerTabView.kt`, `TierPolicy.kt`, `Models.kt`:

1. **Tier Gate & Sub-tab**:
   - Menambahkan `FeatureGate.DOCKER_NETWORKS` (tier **Pro**) dan sub-tab `Networks` di `DockerTabView`.
2. **Daftar & Filter Network**:
   - Menjalankan `docker network ls --format '{{json .}}'` dan mem-parsing `ID`, `Name`, `Driver`, `Scope`, `Internal`, dan `IPv6`, lengkap dengan kotak filter pencarian.
3. **Inspect Network**:
   - Menjalankan `docker network inspect <target>`, mem-parsing daftar container terhubung (`parseNetworkAttachedContainers`: nama + alamat IPv4) di bagian ringkasan atas, serta menampilkan JSON lengkap dengan tombol Salin.
4. **Create Network**:
   - Dialog pembuatan network baru: nama network (tervalidasi regex aman), driver (`bridge`/`overlay`/`macvlan`/`ipvlan`/`host`/`none`), subnet CIDR opsional, gateway opsional, dan checkbox `--internal`.
5. **Remove Network Terkonfirmasi & Proteksi Network Bawaan**:
   - Network bawaan Docker (`bridge`, `host`, `none`) dilindungi baik di UI maupun di `DockerSshBackend.removeNetwork` sehingga tidak dapat dihapus. Network kustom meminta dialog konfirmasi eksplisit sebelum menjalankan `docker network rm`.
6. **Connect & Disconnect Container**:
   - Dialog **Connect** menawarkan pilihan cepat dari daftar container server (atau input manual) + dialog konfirmasi eksplisit sebelum menjalankan `docker network connect`.
   - Dialog **Disconnect** otomatis memuat daftar container yang sedang terhubung lewat `docker network inspect`, menyediakan opsi `-f` (`--force`), dan meminta konfirmasi eksplisit sebelum menjalankan `docker network disconnect`.

### Task 3 — AI Test Connection per Provider
Implementasi di `AiAgentService.kt`, `SettingsTabView.kt`, `MainActivity.kt`, `Models.kt`:

1. **Endpoint Uji Ringan & Aman (`AiAgentService.testConnection`)**:
   - Menggunakan HTTPS `GET` tanpa konsumsi token generasi:
     - **OpenAI**: `GET https://api.openai.com/v1/models/<model>` dengan header `Authorization: Bearer <key>`.
     - **Google Gemini**: `GET https://generativelanguage.googleapis.com/v1beta/models/<model>` dengan header `x-goog-api-key: <key>`.
     - **Anthropic Claude**: `GET https://api.anthropic.com/v1/models` dengan header `x-api-key: <key>` & `anthropic-version: 2023-06-01`, sekaligus memeriksa apakah nama model terkonfigurasi tersedia dalam respons.
   - API key **tidak pernah** dimasukkan ke query URL, log, maupun pesan hasil. Seluruh respons dan pesan exception dilewatkan melalui `sanitizeSecret(...)`.
2. **UI di Pengaturan (`SettingsTabView.kt`)**:
   - Tombol **Uji Koneksi** per provider (OpenAI / Google Gemini / Anthropic Claude) dan tombol **Simpan & Uji** di dialog konfigurasi.
   - Menampilkan kartu hasil jelas (**✓ SUKSES** + HTTP status + latensi ms + verifikasi model, atau **✗ GAGAL** + penyebab berbahasa Indonesia seperti kunci kosong, HTTP 401/403, HTTP 404 model, HTTP 429 kuota, timeout, atau offline).

### Task 4 — AI Sequential Command Execution
Implementasi di `AiSequentialEngine.kt`, `AiAgentService.kt`, `TerminalTabView.kt`, `Models.kt`:

1. **Rencana Multi-Langkah (`generateCommandPlan` & `parseCommandPlanReply`)**:
   - Meminta provider BYOK mengembalikan rencana berurutan 1–5 langkah dalam JSON terstruktur (`{"summary": "...", "steps": [{"title": "...", "command": "...", "explanation": "..."}]}`), dengan fallback kompatibel untuk JSON single-command, array `commands`, dan blok kode bash multi-baris.
2. **Eksekusi Berurutan dengan Preview & Konfirmasi per Langkah**:
   - `AiSequentialEngine` mengunci urutan langkah (`stepIndex == currentStepIndex`, tidak bisa loncat langkah atau auto-run).
   - Setiap langkah aktif tampil dengan kotak perintah yang dapat disunting, badge risiko dinamis (`SAFE`/`CAUTION`/`DANGEROUS`/`DIBLOKIR`), analisis keamanan real-time, tombol **Konfirmasi & Jalankan (X/N)**, dan dialog konfirmasi eksplisit.
3. **Berhenti pada Kegagalan & Blocklist per Langkah**:
   - Setiap langkah dinilai oleh `AiCommandSafety.assess` saat rencana dibuat, saat disunting di preview, sebelum dialog konfirmasi (`precheckStepForExecution`), dan kembali di `AiAgentService.executeConfirmedCommand` (defense-in-depth).
   - Bila suatu langkah gagal (exit code ≠ 0, error SSH, abort, atau terkena blocklist), `AiSequentialEngine` langsung menghentikan rencana (`FAILED`/`BLOCKED`/`ABORTED`), menandai seluruh langkah tersisa sebagai `SKIPPED`, dan mencatat `haltedReason`.

### Task 5 — AI Task List & Task Detail Persisten
Implementasi di `AiTaskCodec.kt`, `AppPreferences.kt`, `TerminalTabView.kt`:

1. **Penyimpanan Persisten Tanpa API Key (`AiTaskCodec` + `AppPreferences`)**:
   - Menyimpan hingga 60 tugas AI (`AiCommandPlan`: prompt, ringkasan, daftar langkah, status, exit code, output ringkas, alasan berhenti, server, provider, model, timestamp) di `SharedPreferences` (`ai_tasks_json`).
   - Skema data tidak memiliki kolom API key dan `AiTaskCodec.sanitizePlan` melakukan scrubbing defensif terhadap seluruh API key aktif sebelum menulis JSON.
2. **Layar Daftar Tugas & Detail Tugas (`TerminalTabView.kt`)**:
   - Mode **Tugas AI (N)** di tab Terminal menyediakan layar **Daftar Tugas** (dengan pencarian teks dan chip filter status: `Semua`, `Selesai`, `Gagal`, `Diblokir`, `Berjalan`, `Rencana`).
   - Mengetuk kartu tugas membuka layar **Detail Tugas** lengkap (navigasi `← Daftar Tugas`, salin ringkasan, hapus tugas, metadata lengkap, rincian seluruh langkah 1..N beserta status/risiko/command/output ringkas, serta tombol **Lanjutkan di AI Agent →** untuk tugas yang masih memiliki langkah menunggu konfirmasi).

### Task 6 — Perluasan Uji JVM Docker/SFTP & Instrumented Widget Test
Implementasi di `UiStateLogic.kt`, `app/src/test/java/id/sshku/app/CoreLogicTest.kt`, `app/src/androidTest/java/id/sshku/app/DockerSftpWidgetTest.kt`:

1. **Ekstraksi Logika UI-State (`UiStateLogic.kt`)**:
   - `DockerUiState`: filter container/network, pemetaan badge rute aktif (`routeBadge`), aturan tier lock sub-tab, kondisi lifecycle polling stats (`shouldPollStats`: pause otomatis saat di latar/tab tersembunyi/tier < Premium), fallback cache saat error, dan proteksi hapus network bawaan.
   - `SftpUiState`: pembentuk breadcrumb path, filter/sort/dotfile, bulk selection khusus berkas (mengabaikan direktori), `preserveOnDirectoryError` (mempertahankan `currentPath` & daftar sebelumnya saat error), format badge antrean transfer, dan gerbang depth/server teaser Free.
2. **Uji JVM Diperluas (`CoreLogicTest.kt`)**:
   - Total **193 assertion** lulus seluruhnya (`ALL WAVE 3 CORE LOGIC & UI-STATE TESTS PASSED! (193 assertions)`), mencakup seluruh uji Wave 2 plus 6 suite baru Wave 3 (Docker backend/probe/routing, Docker Networks, AI Test Connection, AI Sequential Execution, AI Task List/Detail persistence tanpa API key, dan Docker/SFTP UI-state logic).
3. **Instrumented Widget Test (`DockerSftpWidgetTest.kt`)**:
   - Sumber test ditulis memakai `android.test.InstrumentationTestCase` (`testDockerTabEmptyStateAndSubTabChips` dan `testSftpTabEmptyStateAndFreeServerTwoLockCard`) dan **berhasil dikompilasi manual** tanpa emulator memakai `kotlinc` terhadap `android.jar` + `android.test.base.jar` + `android.test.runner.jar` + `app-classes.jar` (0 error, 0 warning, menghasilkan `DockerSftpWidgetTest.class` + 8 inner/lambda class).

---

## 3. Hasil Verifikasi Build, Pengujian & Keamanan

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
package: name='id.sshku.app' versionCode='3' versionName='2.0.0-wave3' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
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

- Total kelas di `classes.dex`: **1.893 kelas** (`id.sshku.app.*`: 579 kelas; `com.jcraft.jsch.*`: 329 kelas).
- Seluruh kelas inti Wave 3 terverifikasi **PRESENT** di `classes.dex`: `DockerBackend`, `DockerConnectionProbe`, `DockerSshBackend`, `DockerService`, `AiSequentialEngine`, `AiTaskCodec`, `DockerUiState`, `SftpUiState`, `AiConnectionTestResult`, `AiCommandPlan`, `DockerNetwork`, `DockerProbeResult`, `DockerRoute`.

### 3.5 Bukti Uji JVM & Kompilasi Widget Test

- **Uji JVM (`CoreLogicTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `json-20240303.jar` + `jsch-0.2.26.jar` + `android.jar`: **exit code 0**.
  - Eksekusi `java id.sshku.app.CoreLogicTestKt`: **`ALL WAVE 3 CORE LOGIC & UI-STATE TESTS PASSED! (193 assertions)`** (exit code 0).
- **Kompilasi Instrumented Widget Test (`app/src/androidTest/java/id/sshku/app/DockerSftpWidgetTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `jsch-0.2.26.jar` + `android.jar` + `android.test.base.jar` + `android.test.runner.jar`: **exit code 0** (0 error, 0 warning), menghasilkan `DockerSftpWidgetTest.class` beserta kelas lambda di `~/workspace/.work/sshku-wave3-android-tests/id/sshku/app/`.

### 3.6 Audit Keamanan & Kredensial Tertanam

- Pemindaian seluruh `app/src/main` dan string di `classes.dex` untuk pola API key (`sk-*`, `AIza*`, `sk-ant-*`) dan private key nyata: **BERSIH** (satu-satunya kecocokan adalah teks hint UI placeholder `"-----BEGIN OPENSSH PRIVATE KEY-----\n..."` di `ServerTabView.kt:328`).
- URL jaringan: **BERSIH** — tidak ada URL `http://` cleartext di kode aplikasi; seluruh endpoint AI menggunakan `https://` dan API key dikirim hanya via header HTTP.
- Manifest: `android:allowBackup="false"` dan `android:usesCleartextTraffic="false"` tetap terjaga.
- Logging: hanya 2 pemanggilan `Log.w` di `SshClientManager.kt` yang hanya mencatat `host:port` dan nama kelas exception — tidak pernah mencatat kredensial atau API key.

---

## 4. Keterbatasan Jujur (Known Limitations)

1. **Status Transport `docker_commander_server` (Tidak Mengarang Protokol)**:
   - `docker_commander` (`DockerHostServer` / `DockerHostRemote` dari paket Dart `docker_commander` di pub.dev) menjalankan `docker_commander_server` (port default `8099`) memakai protokol RPC internal Dart (`shelf`/`mercury_client`/WebSocket + `AuthenticationTable`) **tanpa spesifikasi protokol HTTP REST lintas bahasa yang terdokumentasi publik**.
   - Sesuai spesifikasi Wave 3, SSHKU **tidak mengarang endpoint HTTP palsu**: `DockerConnectionProbe` mendeteksi keberadaan binary/proses/port `8099` `docker_commander_server` secara nyata via SSH dan menampilkannya secara transparan pada badge jalur aktif (`Commander terdeteksi → Jalur SSH`), lalu merutekan seluruh eksekusi Docker secara otomatis dan aman melalui `DockerSshBackend`. Arsitektur interface `DockerBackend` sudah siap bila kelak spesifikasi protokol atau jembatan HTTP resmi tersedia.
2. **Eksekusi Runtime Instrumented Widget Test Membutuhkan Perangkat/Emulator Android**:
   - Sumber `app/src/androidTest/java/id/sshku/app/DockerSftpWidgetTest.kt` telah diverifikasi **kompilasi bersih** terhadap Android SDK 35 (`android.test.base.jar` + `android.test.runner.jar`), tetapi VM build ini tidak memiliki emulator Android atau perangkat fisik terhubung sehingga eksekusi runtime (`adb shell am instrument`) belum dapat dijalankan di VM ini. Seluruh logika UI-state Docker dan SFTP yang menjadi basis tampilan tersebut telah dieksekusi dan lulus di JVM (`CoreLogicTest.kt`, 193 assertion).
3. **Di Luar Ruang Lingkup Wave 3 (Tetap Seperti Wave 2)**:
   - Google Play Billing nyata (Paywall tetap mode sandbox lokal karena butuh Play Console), rilis beta & aset Play Store, biometrik AndroidX (App Lock memakai PIN lokal salted SHA-256), serta uji regresi end-to-end terhadap perangkat fisik, server SSH/Docker/SFTP nyata, dan API key BYOK nyata (OpenAI/Gemini/Claude).
