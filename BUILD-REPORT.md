# SSHKU MVP — Build Report (Sprint 1)

Tanggal build: **5 Desember 2026**
Paket Android: **`id.sshku.app`**
Versi: **`1.0.0-mvp`** (`versionCode = 1`)
Output APK: `/home/hatch/workspace/goals/sshku-sprint-1/sshku-debug.apk`
Ukuran APK: **981 KB** (981K; `classes.dex` 2.981.520 byte)
SHA-256 APK: `529a1c2e891144aaf845cd4c201bfd97cb9d4a2c38b9de2a0a05f03607002bc5`

---

## 1. Stack & Perintah Build

Sesuai `BUILD-SPEC.md` (Gradle terblokir oleh sandbox `other_tcp` di VM ini), aplikasi dibangun dengan **Kotlin native + Android Framework Views** (tanpa Gradle, tanpa Compose, tanpa AndroidX) memakai toolchain lokal:

- JDK: `~/workspace/jdk21`
- Android SDK: `~/workspace/android-sdk` (`platforms/android-35`, `build-tools/35.0.0`)
- Kotlin Compiler: `~/workspace/tools/kotlin-1.9.24/kotlinc`
- SSH/SFTP: `com.github.mwiede:jsch:0.2.26` (`app/libs/jsch-0.2.26.jar`, 548 KB; kompresi dinonaktifkan `compression.s2c=none`, `compression.c2s=none`)

### Perintah build bersih (reproducible)

```bash
cd ~/workspace/goals/sshku-sprint-1
./build.sh
```

Pipeline di dalam `build.sh`:
1. Verifikasi toolchain dan pastikan `app/libs/jsch-0.2.26.jar` tersedia (otomatis mengunduh dari Maven Central jika belum ada).
2. Hapus direktori `app/build/` dan APK lama untuk menjamin build dari bersih.
3. `aapt2 compile` pada `app/src/main/res` -> `app/build/app-res.zip`.
4. `aapt2 link` dengan `--min-sdk-version 26 --target-sdk-version 35 --version-code 1 --version-name 1.0.0-mvp` dan `--java app/build/gen`.
5. `kotlinc` (`-jvm-target 1.8`) mengompilasi 13 berkas `.kt` dengan `android.jar` + `jsch-0.2.26.jar`.
6. `javac --release 8` mengompilasi `R.java` hasil `aapt2 link`.
7. `d8 --min-api 26 --lib android.jar` menggabungkan `app-classes.jar`, `jsch-0.2.26.jar`, dan `kotlin-stdlib.jar` menjadi `classes.dex` tunggal.
8. Menyisipkan `classes.dex` ke APK, `zipalign -f -p 4`, lalu `apksigner sign` memakai `app/debug.keystore` -> `sshku-debug.apk`.
9. Verifikasi otomatis `apksigner verify --verbose`, `aapt2 dump badging`, dan `sha256sum`.

Hasil eksekusi bersih kedua `./build.sh`: **exit code 0** (0 error, 0 warning, durasi ~75 detik).

---

## 2. Ringkasan Fitur MVP Terimplementasi

Seluruh kode sumber berada di bawah `app/src/main/`:

1. **Daftar Server (`ServerTabView.kt`, `AppPreferences.kt`)**
   - Tambah, ubah, hapus server (`nama`, `host`, `port`, `username`, `password`) tersimpan lokal di `SharedPreferences` privat (`allowBackup=false`).
   - Dialog konfirmasi hapus selalu menyebut nama dan endpoint server.
   - `ServerConfig.toString()` menyensor password (`***`), dan tidak ada `Log.*` yang mencetak password.
2. **Terminal Exec (`TerminalTabView.kt`, `SshClientManager.kt`)**
   - Eksekusi perintah SSH via `ChannelExec`, tombol shortcut perintah umum, tampilan stdout/stderr + exit code, salin output, dan riwayat sesi (ketuk item untuk detail / jalankan ulang).
3. **Docker Sprint 1 — 100% Free (`DockerTabView.kt`, `DockerService.kt`)**
   - Daftar container via `docker ps -a --format '{{json .}}'` + pencarian/filter.
   - Aksi `start`, `stop`, `restart`, `rm` (termasuk peringatan `rm -f` untuk container yang sedang berjalan) — **semua aksi terkonfirmasi dengan dialog yang menyebut nama & short ID container**.
   - Viewer logs `docker logs --tail 200` (menangkap stdout + stderr) dengan muat ulang & salin.
   - Empty state khusus saat Docker tidak ditemukan (mendeteksi exit code `127` / pesan `command not found` / `docker: not found`), dibedakan dari izin ditolak (`permission denied`) dan daemon mati.
4. **SFTP Browser (`SftpTabView.kt`, `SftpService.kt`)**
   - Browser direktori dengan breadcrumb yang dapat diklik, tombol `Naik`, `Home`, `Muat Ulang`.
   - Unduh berkas ke folder unduhan aplikasi (`getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)` atau fallback `filesDir/downloads`).
   - Unggah berkas via pemilih berkas sistem (`Intent.ACTION_OPEN_DOCUMENT`) dengan dialog konfirmasi.
   - `Delete`, `Rename`, dan `Mkdir` dengan konfirmasi yang menyebut nama objek/path.
   - Dialog `Info Berkas` (nama, tipe, path lengkap, ukuran terformat + byte, izin string + oktal, waktu modifikasi).
5. **Tier Lokal (`SettingsTabView.kt`, `TierPolicy.kt`)**
   - Pemilih tier lokal `Free` / `Pro` / `Premium` di tab Pengaturan.
   - **Free SFTP = browse-only teaser**: hanya server pertama (`index == 0`), kedalaman maks 2 level dari direktori awal, semua aksi berkas (`upload`, `download`, `delete`, `rename`, `mkdir`) terkunci dengan pesan upgrade + tombol cepat ke Pengaturan.
   - **Docker Sprint 1**: terbuka penuh di semua tier (`Free`, `Pro`, `Premium`).
6. **Error States (`SshClientManager.kt`, `UiKit.kt`)**
   - Klasifikasi error terstruktur untuk timeout, disconnect, auth gagal, permission denied, host tidak terjangkau, docker tidak ditemukan, docker daemon mati, dan kesalahan SFTP — selalu menampilkan penyebab berbahasa Indonesia + detail aman + tombol **Coba Lagi**.

---

## 3. Hasil Verifikasi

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
package: name='id.sshku.app' versionCode='1' versionName='1.0.0-mvp' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
uses-permission: name='android.permission.INTERNET'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
application-label:'SSHKU'
application-icon-160:'res/mipmap-anydpi-v26/ic_launcher.xml'
application-icon-65534:'res/mipmap-anydpi-v26/ic_launcher.xml'
application: label='SSHKU' icon='res/mipmap-anydpi-v26/ic_launcher.xml'
launchable-activity: name='id.sshku.app.ui.MainActivity'  label='' icon=''
```

### 3.3 `zipalign -c -p 4 sshku-debug.apk`

- Hasil: **ZIPALIGN OK** (exit code 0).

### 3.4 Daftar Kelas Utama di `classes.dex` (`dexdump`)

Total kelas di `classes.dex`: **1.487 kelas** (`id.sshku.app.*`: 173 kelas termasuk inner/lambda; `com.jcraft.jsch.*`: 329 kelas).

**Kelas utama aplikasi (`id.sshku.app`):**
- `Lid/sshku/app/ui/MainActivity;`
- `Lid/sshku/app/ui/ServerTabView;`
- `Lid/sshku/app/ui/TerminalTabView;`
- `Lid/sshku/app/ui/DockerTabView;`
- `Lid/sshku/app/ui/SftpTabView;`
- `Lid/sshku/app/ui/SettingsTabView;`
- `Lid/sshku/app/ui/UiKit;`
- `Lid/sshku/app/ssh/SshClientManager;`
- `Lid/sshku/app/service/DockerService;`
- `Lid/sshku/app/service/SftpService;`
- `Lid/sshku/app/tier/TierPolicy;`
- `Lid/sshku/app/data/AppPreferences;`
- `Lid/sshku/app/model/ServerConfig;`
- `Lid/sshku/app/model/Tier;`
- `Lid/sshku/app/model/DockerContainer;`
- `Lid/sshku/app/model/DockerAction;`
- `Lid/sshku/app/model/DockerListResult;`
- `Lid/sshku/app/model/SftpEntry;`
- `Lid/sshku/app/model/SftpDirectoryListing;`
- `Lid/sshku/app/model/ExecOutput;`
- `Lid/sshku/app/model/TerminalHistoryEntry;`
- `Lid/sshku/app/model/SshError;`
- `Lid/sshku/app/model/SshResult;`

**Kelas utama JSch (`com.jcraft.jsch`):**
- `Lcom/jcraft/jsch/JSch;`
- `Lcom/jcraft/jsch/Session;`
- `Lcom/jcraft/jsch/Channel;`
- `Lcom/jcraft/jsch/ChannelExec;`
- `Lcom/jcraft/jsch/ChannelSftp;`
- `Lcom/jcraft/jsch/SftpATTRS;`
- `Lcom/jcraft/jsch/SftpException;`
- `Lcom/jcraft/jsch/UserInfo;`
- `Lcom/jcraft/jsch/UIKeyboardInteractive;`

### 3.5 Unit Test Logika Inti (JVM) & Audit Keamanan

- **Unit test (`app/src/test/java/id/sshku/app/CoreLogicTest.kt`)**: **LULUS (`ALL CORE LOGIC TESTS PASSED!`)** — memverifikasi `TierPolicy` (Docker Free, SFTP Free server #1 + maks kedalaman 2 + kunci aksi berkas, Pro/Premium bebas), `SftpService` path/breadcrumb/sanitize/size helpers, `DockerService` deteksi docker-not-found / permission-denied / daemon-unavailable + `shellQuote`, dan redaksi password pada `ServerConfig.toString()`.
- **Audit kredensial tertanam**: Tidak ada kredensial uji, password, private key, atau IP server nyata di kode sumber maupun APK (hanya string hint UI `"Contoh: 192.168.1.10 atau vps.domain.id"` di dialog input).
- **Audit logging**: Hanya dua panggilan `Log.w` di `SshClientManager.kt`, hanya mencatat `host:port` dan nama kelas exception — tidak pernah mencatat password.
- **Manifest**: `android:allowBackup="false"`, `android:usesCleartextTraffic="false"`, hanya izin `INTERNET` dan `ACCESS_NETWORK_STATE`.

---

## 4. Keterbatasan yang Diketahui (MVP Sprint 1)

1. **Belum diuji di perangkat Android / server SSH nyata dari VM ini**: VM tidak memiliki emulator Android dan sandbox memblokir koneksi TCP langsung dari proses Java, sehingga verifikasi end-to-end terhadap server SSH/Docker/SFTP nyata perlu dilakukan di perangkat Android fisik.
2. **Host Key Verification (`StrictHostKeyChecking=no`)**: Untuk kecepatan MVP, verifikasi fingerprint host key (`known_hosts` / TOFU prompt) belum diaktifkan. Direkomendasikan menambahkan penyimpanan fingerprint TOFU pada sprint berikutnya.
3. **Penyimpanan password di SharedPreferences lokal**: Password server disimpan di `SharedPreferences` privat aplikasi (`MODE_PRIVATE`, `allowBackup=false`) tanpa enkripsi Android Keystore/EncryptedSharedPreferences (karena keterbatasan tanpa AndroidX Security di build manual).
4. **Hanya autentikasi password / keyboard-interactive**: Autentikasi berbasis SSH private key (`.pem`/Ed25519) belum termasuk dalam ruang lingkup MVP ini.
5. **Koneksi per operasi (stateless SSH session)**: Setiap aksi exec/Docker/SFTP membuka dan menutup sesi SSH secara bersih agar bebas kebocoran koneksi di jaringan seluler, namun menambah latensi handshake per aksi.
6. **Hapus direktori SFTP (`rmdir`)**: Menghapus direktori hanya berhasil untuk direktori kosong sesuai perilaku standar SFTP `rmdir` (penghapusan rekursif belum diimplementasikan demi keamanan).
7. **Kompresi SSH dinonaktifkan**: `compression.s2c=none` dan `compression.c2s=none` sesuai `BUILD-SPEC.md`.
8. **Di luar cakupan MVP** (sesuai `BUILD-SPEC.md`): Images/Volumes/Exec Docker, Stats/Compose/Wizard, editor teks SFTP, antrean transfer multi-berkas, billing nyata, AI Agent, grup server, app lock, dan backup.
