# SSHKU — Build Report Gelombang 5 (Wave 5 — Dukungan HTTP Base URL Custom AI untuk Semua Host)

Tanggal build: **5 Desember 2026**
Paket Android: **`id.sshku.app`**
Versi: **`2.0.0-wave5`** (`versionCode = 5`, naik dari `4` di Wave 4)
Output APK: `/home/hatch/workspace/goals/sshku-sprint-1/sshku-debug.apk`
Ukuran APK: **1.258.193 byte** (~1,2 MB; `classes.dex` tunggal 3.648.680 byte)
SHA-256 APK: `47104c79e4cc005ce3541d2f057c03b57a05b4730afa4b4503190efe32d0d44f`

---

## 1. Stack & Reproducible Build

Aplikasi melanjutkan basis Wave 4 (**Kotlin native + Android Framework Views**, tanpa Gradle, tanpa Compose, tanpa AndroidX) dengan toolchain lokal:

- JDK: `~/workspace/jdk21`
- Android SDK: `~/workspace/android-sdk` (`platforms/android-35`, `build-tools/35.0.0`)
- Kotlin Compiler: `~/workspace/tools/kotlin-1.9.24/kotlinc` (**27 berkas `.kt`** di `app/src/main/java`, 0 error & 0 warning)
- SSH/SFTP: `com.github.mwiede:jsch:0.2.26` (`app/libs/jsch-0.2.26.jar`, kompresi `none`)
- AI Agent HTTP/HTTPS: `java.net.HttpURLConnection` (melalui abstraksi `AiHttpTransport` / `DefaultAiHttpTransport`) + `org.json` bawaan Android (nol dependensi eksternal tambahan)
- Enkripsi lokal: `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit) + `SHA-256` bersalt untuk PIN
- Kebijakan jaringan Android: `android:usesCleartextTraffic="true"` + `res/xml/network_security_config.xml` (`<base-config cleartextTrafficPermitted="true" />` untuk mendukung Base URL Custom AI pada host mana pun, disertai `<domain-config cleartextTrafficPermitted="false">` untuk tetap memaksa HTTPS pada `api.openai.com`, `generativelanguage.googleapis.com`, dan `api.anthropic.com`)

### Perintah build bersih (reproducible)

```bash
cd ~/workspace/goals/sshku-sprint-1
./build.sh
```

Hasil eksekusi bersih `./build.sh` (tercatat di `build-wave5.log`): **exit code 0** (0 error, 0 warning, durasi 2 menit 19 detik).

---

## 2. Pemetaan Perubahan Gelombang 5 (HTTP Base URL untuk Semua Host pada Custom AI)

### 2.1 Pelonggaran Validasi `CustomBaseUrlValidation` & Guard Transport
Implementasi di `app/src/main/java/id/sshku/app/service/AiAgentService.kt`:

1. **`CustomBaseUrlValidation` & `validateAndNormalizeCustomBaseUrl(rawUrl)`**:
   - Menambahkan flag `isCleartextHttp: Boolean` di `CustomBaseUrlValidation` (sambil mempertahankan `isLocalHttp: Boolean` untuk membedakan host loopback `localhost`, `127.0.0.1`, `[::1]` dengan host jarak jauh/LAN).
   - **Skema `http://` kini diizinkan untuk host mana pun** — domain jarak jauh (`http://api.example.com/v1`), IP LAN (`http://192.168.1.10:11434`), IP publik (`http://203.0.113.42:8000/v1/chat/completions`), maupun loopback (`http://localhost:11434`, `http://127.0.0.1:8080`, `http://[::1]:11434`), termasuk skema huruf besar (`HTTP://...`) yang dinormalisasi menjadi `http://`.
   - Setiap Base URL dengan skema `http://` menandai `isCleartextHttp = true` dan mengisi `warningMessage` berbahasa Indonesia yang secara eksplisit memperingatkan bahwa **API key dan data permintaan terkirim tanpa enkripsi (cleartext)**.
   - Validasi struktural & keamanan tetap ditegakkan: menolak URL kosong, spasi, skema selain `http`/`https` (`ftp://`, `ws://`, `file://`, tanpa skema), host kosong, port di luar `1..65535`, kredensial tertanam (`user:pass@`), query string (`?`), dan fragment (`#`).
   - Normalisasi jalur `/v1` otomatis (`/v1/chat/completions` & `/v1/models`, bebas duplikasi `/v1/v1`) tetap bekerja identik untuk `http://` maupun `https://`.
2. **`DefaultAiHttpTransport.validateTransportUrl(urlString)` & `testConnection(...)`**:
   - Guard transport kini mengizinkan `https` dan `http` untuk host mana pun yang valid, sambil tetap melempar `SecurityException` untuk skema non-HTTP(S) (`ftp://`, `file://`, dll.) atau host kosong.
   - `instanceFollowRedirects = false` tetap aktif agar endpoint HTTPS tidak mengalami downgrade redirect diam-diam.
   - Hasil `testConnection(...)` menampilkan `warningMessage` cleartext untuk **semua** Base URL `http://` (`customUrlCheck?.isCleartextHttp == true`), bukan hanya `localhost`.

### 2.2 Konfigurasi Cleartext HTTP Android (Manifest & Network Security Config)
Implementasi di `app/src/main/AndroidManifest.xml` dan `app/src/main/res/xml/network_security_config.xml`:

1. `AndroidManifest.xml`:
   - Mengubah `android:usesCleartextTraffic="true"` dan tetap mempertahankan `android:allowBackup="false"` serta `android:networkSecurityConfig="@xml/network_security_config"`.
2. `res/xml/network_security_config.xml`:
   - Mengubah `<base-config cleartextTrafficPermitted="true" />` sehingga koneksi `http://` ke host mana pun (LAN IP, VPS, domain internal/publik, localhost) benar-benar diizinkan oleh stack jaringan Android pada `minSdk=26..targetSdk=35`.
   - Menambahkan `<domain-config cleartextTrafficPermitted="false">` dengan `includeSubdomains="true"` untuk `api.openai.com`, `generativelanguage.googleapis.com`, dan `api.anthropic.com` sebagai pertahanan berlapis agar ketiga provider AI bawaan tetap wajib HTTPS di level OS.

### 2.3 Peringatan Keamanan HTTP yang Jelas di UI
Implementasi di `app/src/main/java/id/sshku/app/ui/SettingsTabView.kt` dan `app/src/main/java/id/sshku/app/ui/TerminalTabView.kt`:

1. **Dialog Konfigurasi Custom (`SettingsTabView.showCustomAiConfigDialog`)**:
   - Menampilkan pratinjau real-time (`TextWatcher`) saat pengguna mengetik Base URL.
   - Bila Base URL memakai `http://` (host mana pun), muncul kotak banner peringatan amber mencolok (`httpWarningBanner`) yang menjelaskan bahwa **API key dan data permintaan terkirim tanpa enkripsi**.
   - Toast saat menyimpan juga menampilkan catatan `(⚠ HTTP tanpa enkripsi — API key tidak terenkripsi)`.
2. **Kartu Ringkasan AI Agent di Pengaturan (`SettingsTabView.renderAiSection`)**:
   - Badge status berubah menjadi amber (`HTTP • Key Aktif` atau `HTTP • Tanpa Key`) bila Custom AI dikonfigurasi dengan `http://`.
   - Banner peringatan amber **"⚠ Peringatan Keamanan: Base URL Memakai HTTP Tanpa Enkripsi"** tampil jelas di kartu ringkasan dengan penjelasan bahwa API key dan data permintaan terkirim tanpa enkripsi (cleartext).
   - Seksi Informasi Aplikasi (`renderInfoSection`) diperbarui ke versi fallback `2.0.0-wave5` dan ringkasan kebijakan jaringan terbaru.
3. **Layar AI Agent Terminal (`TerminalTabView.renderAiScreen`)**:
   - Sub-judul banner provider menandai **`⚠ HTTP Tanpa Enkripsi (<host>) • API key terkirim tanpa enkripsi!`** (warna amber).
   - Banner peringatan amber tambahan ditampilkan langsung di bawah banner provider sebelum kolom prompt ketika provider aktif adalah Custom AI berbasis `http://`.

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

### 3.2 `aapt2 dump badging sshku-debug.apk` & Manifest / Network Security XML

```text
package: name='id.sshku.app' versionCode='5' versionName='2.0.0-wave5' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
uses-permission: name='android.permission.INTERNET'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
application-label:'SSHKU'
launchable-activity: name='id.sshku.app.ui.MainActivity'  label='' icon=''
```

Verifikasi `aapt2 dump xmltree`:
- `AndroidManifest.xml`: `versionCode=5`, `versionName="2.0.0-wave5"`, `allowBackup=false`, `usesCleartextTraffic=true`, `networkSecurityConfig=@0x7f050000`.
- `res/xml/network_security_config.xml`: `base-config cleartextTrafficPermitted=true`; `domain-config cleartextTrafficPermitted=false` untuk `api.openai.com`, `generativelanguage.googleapis.com`, dan `api.anthropic.com` (`includeSubdomains=true`).

### 3.3 `zipalign -c -p 4 sshku-debug.apk`

- Hasil: **ZIPALIGN OK** (exit code 0).

### 3.4 Inventaris Kelas `classes.dex` (`dexdump`)

- Total kelas di `classes.dex`: **1.905 kelas** (`id.sshku.app.*`: 591 kelas; `com.jcraft.jsch.*`: 329 kelas).
- Seluruh kelas inti AI terverifikasi **PRESENT** di `classes.dex`: `AiProvider`, `AiAgentService`, `AiHttpTransport`, `DefaultAiHttpTransport`, `AiHttpResponse`, `CustomBaseUrlValidation`, `CustomModelValidation`, `AiHttpTestSpec`, `AiSequentialEngine`, `AiTaskCodec`, `AiCommandPlan`, `AiConnectionTestResult`.

### 3.5 Bukti Uji JVM Diperluas & Kompilasi Widget Test

- **Uji JVM (`app/src/test/java/id/sshku/app/CoreLogicTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `json-20240303.jar` + `jsch-0.2.26.jar` + `android.jar`: **exit code 0** (0 error, 0 warning).
  - Eksekusi `java id.sshku.app.CoreLogicTestKt`: **`ALL WAVE 5 CORE LOGIC, CUSTOM AI (HTTP/HTTPS) & UI-STATE TESTS PASSED! (346 assertions)`** (exit code 0; naik dari 307 assertion di Wave 4 → **+39 assertion bersih baru Wave 5**).
  - Cakupan tambahan Wave 5:
    - Validasi & normalisasi `http://` untuk domain jarak jauh (`http://api.example.com/v1`), IP LAN (`http://192.168.1.10:11434/v1`), skema huruf besar + subpath (`HTTP://10.0.0.5:8000/openai/`), IP publik dengan URL lengkap `/v1/chat/completions`, IPv6 loopback (`http://[::1]:11434`), dan domain remote berawalan `localhost.` (`isCleartextHttp=true`, `isLocalHttp=false`).
    - Verifikasi isi `warningMessage` pada setiap kasus HTTP (mengandung `"Peringatan"`, `"API key"`, `"tanpa enkripsi"`) serta `warningMessage == ""` pada HTTPS.
    - Penolakan skema tidak didukung (`ftp://`, `ws://`, `file://`), host kosong (`http://`, `http:///v1`, `http://:8080/v1`), kredensial tertanam (`http://user:pass@...`), query string, fragment, port tidak valid (`0`, `70000`, `99999`), dan spasi pada URL HTTP maupun HTTPS.
    - Verifikasi langsung `DefaultAiHttpTransport.validateTransportUrl(...)` (menerima HTTPS & HTTP untuk host lokal/LAN/remote; melempar `SecurityException` untuk `ftp://`, `file://`, dan host kosong).
    - Uji end-to-end deterministik via `AiHttpTransport` stub untuk `testConnection` pada IP LAN HTTP (termasuk peringatan cleartext API key di hasil uji) dan `generateCommandPlan` pada domain remote HTTP, serta penolakan skema non-HTTP(S) sebelum memanggil transport.
- **Kompilasi Instrumented Widget Test (`app/src/androidTest/java/id/sshku/app/DockerSftpWidgetTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `jsch-0.2.26.jar` + `android.jar` + `android.test.base.jar` + `android.test.runner.jar`: **exit code 0** (`WIDGET_TEST_COMPILE_OK`, 0 error, 0 warning).

### 3.6 Audit Keamanan & Kredensial Tertanam

- Pemindaian seluruh `app/src` dan `strings classes.dex` untuk pola API key nyata (`sk-*`, `AIza*`, `sk-ant-*`) dan private key nyata: **BERSIH** (`SRC_SECRETS_CLEAN` & `DEX_SECRETS_CLEAN`).
- Pemindaian `Log.*` di `app/src/main`: **BERSIH** (hanya 2 pemanggilan `Log.w` di `SshClientManager.kt` yang mencatat `host:port` dan nama kelas exception; tidak ada logging AI/API key).

---

## 4. Keterbatasan Jujur (Known Limitations)

1. **Belum Diuji Langsung pada Perangkat Android Fisik / Emulator di VM Ini**:
   - VM build ini tidak memiliki perangkat/emulator Android terhubung; verifikasi runtime Android `network_security_config.xml` terhadap server HTTP LAN/VPS nyata serta tampilan visual banner peringatan pada layar perangkat fisik perlu diverifikasi saat instalasi APK.
2. **Risiko Keamanan Melekat pada HTTP Cleartext**:
   - Karena `http://` kini diizinkan untuk host mana pun atas permintaan pengguna, lalu lintas Custom AI (termasuk header `Authorization: Bearer <API_KEY>` bila diisi dan isi prompt/rencana perintah) dikirim tanpa enkripsi TLS apabila pengguna memilih `http://`. Pengguna diperingatkan secara jelas di dialog konfigurasi, kartu Pengaturan AI, layar Terminal AI Agent, dan hasil Uji Koneksi, serta tetap disarankan memakai `https://` bila server mendukungnya.
3. **Keterbatasan Bawaan Gelombang Sebelumnya (Tetap Berlaku)**:
   - Eksekusi runtime instrumented test (`adb shell am instrument`) membutuhkan perangkat/emulator Android.
   - Integrasi `docker_commander_server` tetap dirutekan melalui `DockerSshBackend`, Google Play Billing tetap mode sandbox lokal, dan App Lock memakai PIN lokal salted SHA-256.
