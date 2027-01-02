# Restore From Zero — Android Guardian

Quick checklist for restoring **Android Guardian** on a brand-new Windows 11 PC using `rclone` backups in `gdrive:GuardianAssets` (primary) and `onedrive:GuardianAssets` (latest-only overwrite).

## 1. Install `rclone` and Restore Encrypted Config

```powershell
winget install --id Rclone.Rclone -e
```

Download `rclone.conf.enc` and `restore_rclone_conf.ps1` from Google Drive or OneDrive (`GuardianAssets/`), then run:

```powershell
powershell -ExecutionPolicy Bypass -File .\restore_rclone_conf.ps1
```

## 2. Clone the Repository (GitHub or Offline Bundle)

```powershell
git clone https://github.com/SuperFunnyShark1/Android-Guardian.git
# Or from the backed-up git bundle:
# rclone copyto gdrive:GuardianAssets/android-guardian-repo.bundle .\android-guardian-repo.bundle
# git clone .\android-guardian-repo.bundle Android-Guardian
```

## 3. Restore Gitignored Assets (Models + Quote Audio)

```powershell
cd Android-Guardian
powershell -ExecutionPolicy Bypass -File .\scripts\restore_assets.ps1
```

(`Install_to_Phone.bat` runs this automatically if any `.onnx` or `.ogg` assets are missing; pass `-SkipRestoreAssets` to skip.)

## 4. Restore the Permanent Signing Key

Install Android Studio first (it provides `keytool`), then run:

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\restore_keystore.ps1
```

It downloads `android-guardian-release.jks.enc`, asks for the **backup passphrase** and the **keystore password**, checks the certificate against `android\expected_cert_sha256.txt`, restores `%USERPROFILE%\.android\android-guardian-release.jks`, and creates `android\keystore.properties`. Never commit either of those two files.

(`Install_to_Phone.bat` runs this automatically if the key is missing.)

## 5. Prerequisites for Building From Source

- Android Studio (includes JDK 17+ / JBR), Android SDK Platform 36, **NDK `29.x`**
- Rust (`winget install --id Rustlang.Rustup -e`), Android targets, and `cargo-ndk`:
  ```powershell
  rustup target add aarch64-linux-android x86_64-linux-android
  cargo install cargo-ndk
  powershell -ExecutionPolicy Bypass -File .\scripts\build_rust_android.ps1
  ```

## 6. Build, Install & Manual On-Phone Steps

- Double-click **`Install_to_Phone.bat`**. It updates the installed app in place, and only installs an APK whose SHA-256 fingerprint matches `android\expected_cert_sha256.txt`.
- If it reports `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the phone has a build signed with an old `debug.keystore`. Once only: tap **Uninstall Android Guardian** in the app, finish its challenge, and run `Install_to_Phone.bat` again.
- Manual on-phone steps: enable **USB Debugging**, tap **Activate Tamper Guard**, download **Step 5** offline English speech model if needed, and temporarily remove Google/Samsung accounts only if provisioning **Device Owner**.

## Day-to-Day Backup Commands

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\pack_assets.ps1          # pack + upload changed assets
powershell -ExecutionPolicy Bypass -File .\scripts\backup_repo.ps1          # create + upload git bundle
powershell -ExecutionPolicy Bypass -File .\scripts\install_backup_hook.ps1  # optional non-fatal post-commit hook
powershell -ExecutionPolicy Bypass -File .\scripts\backup_rclone_conf.ps1   # encrypt + upload rclone.conf.enc
powershell -ExecutionPolicy Bypass -File .\scripts\backup_keystore.ps1      # encrypt + upload the signing keystore
```
