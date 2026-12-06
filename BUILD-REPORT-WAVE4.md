# SSHKU — Build Report Gelombang 4 (Wave 4 — Custom AI Provider)

Tanggal build: **5 Desember 2026**
Paket Android: **`id.sshku.app`**
Versi: **`2.0.0-wave4`** (`versionCode = 4`, naik dari `3` di Wave 3)
Output APK: `/home/hatch/workspace/goals/sshku-sprint-1/sshku-debug.apk`
Ukuran APK: **1.258.193 byte** (~1,2 MB; `classes.dex` tunggal 3.645.892 byte)
SHA-256 APK: `6437951dfe29d1db217cf01a50150a4788f6fa3bfad8b9f24f6383361fd61cbf`

---

## 1. Stack & Reproducible Build

Aplikasi melanjutkan basis Wave 3 (**Kotlin native + Android Framework Views**, tanpa Gradle, tanpa Compose, tanpa AndroidX) dengan toolchain lokal:

- JDK: `~/workspace/jdk21`
- Android SDK: `~/workspace/android-sdk` (`platforms/android-35`, `build-tools/35.0.0`)
- Kotlin Compiler: `~/workspace/tools/kotlin-1.9.24/kotlinc` (**27 berkas `.kt`** di `app/src/main/java`, 0 error & 0 warning)
- SSH/SFTP: `com.github.mwiede:jsch:0.2.26` (`app/libs/jsch-0.2.26.jar`, kompresi `none`)
- AI Agent HTTP/HTTPS: `java.net.HttpURLConnection` (melalui abstraksi `AiHttpTransport` / `DefaultAiHttpTransport`) + `org.json` bawaan Android (nol dependensi eksternal tambahan)
- Enkripsi lokal: `AndroidKeyStore` (`AES/GCM/NoPadding`, 256-bit) + `SHA-256` bersalt untuk PIN
- Kebijakan jaringan Android: `android:usesCleartextTraffic="false"` + `res/xml/network_security_config.xml` (`cleartextTrafficPermitted="false"` global, dikecualikan khusus `localhost` dan `127.0.0.1` untuk endpoint Custom lokal)

### Perintah build bersih (reproducible)

```bash
cd ~/workspace/goals/sshku-sprint-1
./build.sh
```

Hasil eksekusi bersih `./build.sh` (tercatat di `build-wave4.log`): **exit code 0** (0 error, 0 warning, durasi 2 menit 12 detik).

---

## 2. Pemetaan Fitur Gelombang 4 (Custom OpenAI-compatible Provider)

### 2.1 Model & Penyimpanan Lokal Terenkripsi
Implementasi di `app/src/main/java/id/sshku/app/model/Models.kt`, `app/src/main/java/id/sshku/app/data/AppPreferences.kt`, `app/src/main/java/id/sshku/app/data/AiTaskCodec.kt`:

1. **Provider Baru `AiProvider.CUSTOM`**:
   - Menambahkan nilai enum `CUSTOM(key = "custom", label = "Custom", defaultModel = "", endpointHint = "https://api.example.com/v1")` sejajar `OPENAI`, `GEMINI`, dan `CLAUDE`.
   - Helper `settingsLabel()` menampilkan `Custom (OpenAI-compatible)` di layar Pengaturan, sementara `label` tetap `Custom` agar pencatatan riwayat & Task List/Detail konsisten menampilkan `Custom (<model>)`.
   - Helper `requiresApiKey()` mengembalikan `false` khusus `CUSTOM` sehingga endpoint lokal tanpa autentikasi tetap dapat digunakan.
2. **Penyimpanan Konfigurasi Custom & Enkripsi Keystore**:
   - `AppPreferences.getAiCustomBaseUrl()` / `setAiCustomBaseUrl(...)` menyimpan Base URL ternormalisasi di `SharedPreferences` (`ai_custom_base_url`).
   - `AppPreferences.getAiModel(AiProvider.CUSTOM)` / `setAiModel(...)` menyimpan nama model custom (`ai_model_custom`).
   - `AppPreferences.getAiApiKey(AiProvider.CUSTOM)` / `setAiApiKey(...)` menyimpan API key custom (opsional) terenkripsi **Android Keystore AES-256-GCM** melalui `CryptoBox` (`ai_api_key_custom`), persis seperti OpenAI/Gemini/Claude.
   - **Zero-leak defense-in-depth**:
     - `AppPreferences.upsertAiTask(...)` dan `AppPreferences.addAiHistoryEntry(...)` secara otomatis menyapu seluruh API key aktif (termasuk Custom) melalui `AiTaskCodec.scrubSecrets(...)` sebelum menulis JSON.
     - `BackupManager` tidak mengekspor API key maupun konfigurasi AI apa pun ke backup JSON.
     - `AiTaskCodec.filterTasks(...)` diperluas agar pencarian tugas juga mencocokkan nama provider (`Custom`) dan nama model.

### 2.2 Normalisasi Base URL, Validasi, Klien OpenAI-compatible & Error Berbahasa Indonesia
Implementasi di `app/src/main/java/id/sshku/app/service/AiAgentService.kt`, `app/src/main/AndroidManifest.xml`, `app/src/main/res/xml/network_security_config.xml`:

1. **Validasi & Normalisasi Base URL (`validateAndNormalizeCustomBaseUrl`)**:
   - **Wajib HTTPS** untuk seluruh host jarak jauh; menolak HTTP cleartext untuk domain/IP non-lokal (termasuk menolak spoofing prefix seperti `http://localhost.evil.invalid` atau `http://127.0.0.1.evil.invalid`).
   - **HTTP lokal diizinkan khusus `localhost` atau `127.0.0.1`** disertai flag `isLocalHttp = true` dan pesan peringatan bahasa Indonesia yang jelas.
   - Menolak kredensial tertanam di URL (`user:pass@`), query string (`?`), fragment (`#`), spasi, skema non-HTTP/HTTPS, serta port di luar `1..65535`.
   - **Normalisasi jalur `/v1` otomatis**:
     - `https://api.example.com` atau `https://api.example.com/` → `/v1/chat/completions` & `/v1/models`
     - `https://api.example.com/v1` atau `https://api.example.com/v1/` → `/v1/chat/completions` & `/v1/models` (tanpa duplikasi `/v1/v1`)
     - `https://openrouter.ai/api/v1/` → `https://openrouter.ai/api/v1/chat/completions` & `.../models`
     - `https://gateway.example.com/openai` → `https://gateway.example.com/openai/v1/chat/completions`
     - `https://api.example.com/v1/chat/completions` (jika user menempel URL lengkap) → dinormalisasi ke basis `/v1`.
2. **Validasi Model (`validateCustomModel`)**:
   - Wajib terisi (tidak kosong) dan bebas karakter kontrol sebelum disimpan atau dipanggil.
3. **Format Permintaan & Parser Respons OpenAI-compatible**:
   - Permintaan `POST` ke `<normalized>/v1/chat/completions` mengikuti skema OpenAI Chat Completions (`model`, `temperature: 0.1`, `messages: [system, user]`).
   - Header `Authorization: Bearer <key>` hanya dikirim bila API key diisi; dihilangkan sepenuhnya bila API key kosong.
   - `DefaultAiHttpTransport` menegakkan `validateTransportUrl(...)` saat runtime dan menonaktifkan redirect otomatis (`instanceFollowRedirects = false`) agar tidak terjadi downgrade HTTPS → HTTP diam-diam.
   - `extractOpenAiCompatibleContent(...)` mendukung respons standar `choices[0].message.content` (String), array blok konten `[{"type":"text","text":"..."}]`, fallback `choices[0].text`, serta pembersihan blok penalaran `<think>...</think>` sebelum ekstraksi rencana JSON.
   - `sanitizeSecret(...)` menghapus API key mentah maupun versi URL-encoded-nya dari seluruh body error dan pesan exception.
4. **Pemetaan Error HTTP & Jaringan Berbahasa Indonesia**:
   - Menangani HTTP `400`, `401/403`, `404`, `405`, `429`, `5xx`, serta `SocketTimeoutException`, `UnknownHostException`, `ConnectException`, `SSLException`, dan `SecurityException` dengan judul & penyebab berbahasa Indonesia yang jelas.

### 2.3 Integrasi Pengaturan AI & Seluruh Alur AI Agent
Implementasi di `app/src/main/java/id/sshku/app/ui/SettingsTabView.kt`, `app/src/main/java/id/sshku/app/ui/TerminalTabView.kt`:

1. **Pengaturan AI (`SettingsTabView.kt`)**:
   - Baris chip provider dibungkus `HorizontalScrollView` menampilkan **OpenAI**, **Google Gemini**, **Anthropic Claude**, dan **Custom (OpenAI-compatible)** sejajar.
   - Status badge untuk Custom membedakan `Siap (Key Aktif)`, `Siap (Tanpa Key)`, dan `Belum Diatur`.
   - Kartu ringkasan menampilkan Base URL, endpoint `/v1/chat/completions` hasil normalisasi, nama model, status API key terenkripsi/opsional, serta banner peringatan amber bila memakai HTTP lokal (`localhost`/`127.0.0.1`).
   - Dialog **Konfigurasi Custom (OpenAI-compatible)** memiliki field **Base URL**, pratinjau/peringatan real-time (`TextWatcher`), **Nama Model (wajib)**, **API Key (opsional)**, dan validasi sebelum simpan (dialog tetap terbuka menampilkan pesan error inline berbahasa Indonesia jika Base URL/model belum valid).
   - Tombol **Uji Koneksi**, **Simpan & Uji**, dan **Hapus Key** bekerja penuh untuk Custom (termasuk uji koneksi tanpa API key).
2. **Alur Terminal AI Agent & Tugas AI (`TerminalTabView.kt`)**:
   - Banner provider di tab AI Agent menampilkan `Provider: Custom (<model>)`, host endpoint, status API key opsional, dan indikator peringatan bila HTTP lokal.
   - `generateAiPlan()` memvalidasi Base URL + model untuk Custom tanpa mewajibkan API key, lalu meneruskan `customBaseUrl` ke `aiService.generateCommandPlan(...)`.
   - Seluruh alur keamanan & eksekusi yang ada tetap berlaku penuh untuk Custom: **preview wajib + edit + konfirmasi eksplisit per langkah**, **blocklist (`AiCommandSafety`)**, **sequential execution (`AiSequentialEngine`, berhenti saat gagal)**, **Abort**, serta **Task List & Task Detail persisten** (`Provider: Custom (<model>)`, tanpa API key).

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

### 3.2 `aapt2 dump badging sshku-debug.apk` & Manifest XML

```text
package: name='id.sshku.app' versionCode='4' versionName='2.0.0-wave4' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
uses-permission: name='android.permission.INTERNET'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
application-label:'SSHKU'
launchable-activity: name='id.sshku.app.ui.MainActivity'  label='' icon=''
```

Verifikasi `aapt2 dump xmltree`:
- `allowBackup=false`, `usesCleartextTraffic=false`, `networkSecurityConfig=@0x7f050000`
- `res/xml/network_security_config.xml`: `base-config cleartextTrafficPermitted=false`, `domain-config cleartextTrafficPermitted=true` hanya untuk `localhost` dan `127.0.0.1` (`includeSubdomains=false`).

### 3.3 `zipalign -c -p 4 sshku-debug.apk`

- Hasil: **ZIPALIGN OK** (exit code 0).

### 3.4 Inventaris Kelas `classes.dex` (`dexdump`)

- Total kelas di `classes.dex`: **1.905 kelas** (`id.sshku.app.*`: 591 kelas; `com.jcraft.jsch.*`: 329 kelas).
- Seluruh kelas inti AI & Wave 4 terverifikasi **PRESENT** di `classes.dex`: `AiProvider`, `AiAgentService`, `AiHttpTransport`, `DefaultAiHttpTransport`, `AiHttpResponse`, `CustomBaseUrlValidation`, `CustomModelValidation`, `AiHttpTestSpec`, `AiSequentialEngine`, `AiTaskCodec`, `AiCommandPlan`, `AiConnectionTestResult`.

### 3.5 Bukti Uji JVM Diperluas & Kompilasi Widget Test

- **Uji JVM (`app/src/test/java/id/sshku/app/CoreLogicTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `json-20240303.jar` + `jsch-0.2.26.jar` + `android.jar`: **exit code 0** (0 error, 0 warning).
  - Eksekusi `java id.sshku.app.CoreLogicTestKt`: **`ALL WAVE 4 CORE LOGIC, CUSTOM AI & UI-STATE TESTS PASSED! (307 assertions)`** (exit code 0; naik dari 193 assertion di Wave 3 → **+114 assertion baru Wave 4**).
  - Cakupan suite baru Wave 4 (Suite 15–18):
    - Normalisasi & validasi Base URL (HTTPS root, trailing slashes, sudah berakhiran `/v1`, subpath `/api/v1/`, subpath tanpa `/v1`, URL lengkap `/v1/chat/completions`, `http://localhost` & `http://127.0.0.1` dengan peringatan lokal, penolakan HTTP remote/LAN/spoofed host, penolakan userinfo/query/fragment/port invalid/spasi, validasi model).
    - Parser respons OpenAI-compatible (string `choices[0].message.content`, array content parts, penghapusan `<think>...</think>`, fallback `choices[0].text`, error-only payload & `extractProviderErrorMessage`).
    - Sanitasi API key (raw & URL-encoded, penghilangan header `Authorization` saat key kosong, pemetaan error HTTP & jaringan berbahasa Indonesia, persistensi tugas AI `Custom` + model tanpa key).
    - Alur end-to-end deterministik via `AiHttpTransport` stub (`testConnection` tanpa key & dengan key + redaksi error 401, `generateCommandPlan` POST `/v1/chat/completions`, integrasi `AiCommandSafety` blocklist & `AiSequentialEngine`, guard `DefaultAiHttpTransport.validateTransportUrl`).
- **Kompilasi Instrumented Widget Test (`app/src/androidTest/java/id/sshku/app/DockerSftpWidgetTest.kt`)**:
  - Kompilasi `kotlinc` terhadap `app-classes.jar` + `jsch-0.2.26.jar` + `android.jar` + `android.test.base.jar` + `android.test.runner.jar`: **exit code 0** (0 error, 0 warning).

### 3.6 Audit Keamanan & Kredensial Tertanam

- Pemindaian seluruh `app/src` dan `strings classes.dex` untuk pola API key nyata (`sk-*`, `AIza*`, `sk-ant-*`) dan private key nyata: **BERSIH** (`DEX_SECRETS_CLEAN`; kecocokan di sumber hanya placeholder hint UI `"-----BEGIN OPENSSH PRIVATE KEY-----\n..."` di `ServerTabView.kt:328` dan string dummy `TESTDATA` di `CoreLogicTest.kt:91`).
- Pemindaian literal `http://` di `app/src/main`: **BERSIH** (hanya URI namespace XML standar Android `http://schemas.android.com/apk/res/android` dan teks pesan validasi di `AiAgentService.kt:762`).
- Pemindaian `Log.*` di `app/src/main`: **BERSIH** (hanya 2 pemanggilan `Log.w` di `SshClientManager.kt` yang mencatat `host:port` dan nama kelas exception; tidak ada logging AI/API key).

---

## 4. Keterbatasan Jujur (Known Limitations)

1. **Belum Diuji Langsung terhadap Perangkat Android & Server OpenAI-compatible Eksternal/Lokal Nyata di VM Ini**:
   - VM build ini tidak memiliki emulator/perangkat Android terhubung dan lingkungan sandbox VM membatasi koneksi TCP loopback/eksternal langsung dari proses uji JVM; karena itu uji end-to-end `AiAgentService` di `CoreLogicTest.kt` dijalankan secara deterministik melalui abstraksi `AiHttpTransport` (dengan `DefaultAiHttpTransport.validateTransportUrl` diverifikasi terpisah), sementara verifikasi runtime UI pada perangkat fisik (termasuk dialog Custom AI, Android Keystore hardware-backed, serta pemanggilan jaringan nyata ke Ollama/LM Studio/OpenRouter/vLLM) perlu dilakukan saat instalasi APK di perangkat Android.
2. **Perilaku Endpoint `/v1/models` pada Server Custom yang Tidak Menyediakannya**:
   - Tombol **Uji Koneksi** untuk provider Custom menggunakan `GET <base>/v1/models` (ringan tanpa konsumsi token). Sebagian kecil gateway OpenAI-compatible yang hanya membuka `/v1/chat/completions` tanpa endpoint `/v1/models` dapat mengembalikan HTTP `404`/`405` saat Uji Koneksi meskipun `/v1/chat/completions` di tab AI Agent tetap dapat dipakai; pesan error HTTP 404/405 berbahasa Indonesia sudah menjelaskan hal ini.
3. **Keterbatasan Bawaan Gelombang Sebelumnya (Tetap Berlaku)**:
   - Eksekusi runtime instrumented test (`adb shell am instrument`) membutuhkan perangkat/emulator Android.
   - Integrasi `docker_commander_server` tetap dirutekan aman melalui `DockerSshBackend` (lihat `BUILD-REPORT-WAVE3.md`).
   - Google Play Billing nyata tetap mode sandbox lokal, App Lock memakai PIN lokal salted SHA-256 tanpa biometrik AndroidX.
