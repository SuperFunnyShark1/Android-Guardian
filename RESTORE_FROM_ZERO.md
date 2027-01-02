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

## 4. Prerequisites for Building From Source

- Android Studio (includes JDK 17+ / JBR), Android SDK Platform 36, **NDK `29.x`**
- Rust (`winget install --id Rustlang.Rustup -e`), Android targets, and `cargo-ndk`:
  ```powershell
  rustup target add aarch64-linux-android x86_64-linux-android
  cargo install cargo-ndk
  powershell -ExecutionPolicy Bypass -File .\scripts\build_rust_android.ps1
  ```

## 5. Build, Install & Manual On-Phone Steps

- Double-click **`Install_to_Phone.bat`** (note: updating an existing phone install in place requires matching the signing keystore `%USERPROFILE%\.android\debug.keystore`).
- Manual on-phone steps: enable **USB Debugging**, tap **Activate Tamper Guard**, download **Step 5** offline English speech model if needed, and temporarily remove Google/Samsung accounts only if provisioning **Device Owner**.

## Day-to-Day Backup Commands

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\pack_assets.ps1          # pack + upload changed assets
powershell -ExecutionPolicy Bypass -File .\scripts\backup_repo.ps1          # create + upload git bundle
powershell -ExecutionPolicy Bypass -File .\scripts\install_backup_hook.ps1  # optional non-fatal post-commit hook
powershell -ExecutionPolicy Bypass -File .\scripts\backup_rclone_conf.ps1   # encrypt + upload rclone.conf.enc
```
