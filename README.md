# NTaudio Update (Android 9+ TV Box)

Ứng dụng cập nhật & quản lý APK tự động siêu nhẹ (**709 KB**, `minSdk 28` / Android 9+, tối ưu D-Pad cho Android TV Box).

- **Link `update.json` mặc định (tự kéo online):**
  `https://raw.githubusercontent.com/nguyentrung22021996-lgtm/Update/main/update.json`
- **File APK phát hành sẵn (`priv-app` / cài thường):**
  `rom_integration/NTaudioUpdate.apk`
- **File cấp quyền hệ thống `priv-app`:**
  `rom_integration/privapp-permissions-com.ntaudio.updater.xml`

## 1. Tích hợp vào ROM Android Box (Cài & Gỡ ngầm 100%)
1. Chép `rom_integration/NTaudioUpdate.apk` vào:
   - `/system/priv-app/NTaudioUpdate/NTaudioUpdate.apk` *(hoặc `/product/priv-app/NTaudioUpdate/NTaudioUpdate.apk`)* — phân quyền thư mục `0755`, file `0644`.
2. Chép `rom_integration/privapp-permissions-com.ntaudio.updater.xml` vào:
   - `/system/etc/permissions/` *(hoặc `/product/etc/permissions/` tương ứng với phân vùng chứa APK)* — phân quyền `0644`.

Ngoài `priv-app`, app tự động nhận diện thêm **Device Owner** (`adb shell dpm set-device-owner com.ntaudio.updater/.receiver.AdminReceiver`), **Root (`su`)**, hoặc **cài chuẩn 1 chạm** trên Box thường.

## 2. Cách thêm ứng dụng vào kho cập nhật Online
1. Vào mục **Releases → Draft a new release** trên GitHub, đính kèm các file `.apk` rồi bấm **Publish release**.
2. Chuột phải vào từng file `.apk` → **Copy link address**.
3. Mở file [`update.json`](update.json) ở nhánh `main`, thêm mục ứng dụng mới theo mẫu trong [`github_sample/update.json`](github_sample/update.json) rồi lưu (**Commit changes**).
4. Mọi Android Box khi mở app **Update** sẽ tự động kiểm tra phiên bản, tải và cài đặt ngầm các app mới/cập nhật.

## 3. Cách phát hành bản tự cập nhật mới cho chính app Update
1. Tăng `versionCode` và `versionName` trong `app/build.gradle.kts`.
2. Build bản Release ký bằng đúng keystore gốc (`ntaudio_release.keystore`) và chép đè lên `rom_integration/NTaudioUpdate.apk`.
3. Cập nhật `versionCode`, `versionName` và `sha256` của `com.ntaudio.updater` trong `update.json` rồi push lên `main`.
