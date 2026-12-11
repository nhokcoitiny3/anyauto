# Tích hợp AnyAuto OEM vào AOSP image

## Mục đích và phạm vi

Tài liệu này dành cho OEM hoặc đội phát hành AOSP image muốn cung cấp một
**AnyAuto OEM flavor** có `android.permission.WRITE_SECURE_SETTINGS`. Đây là
đường phân phối hệ thống có kiểm soát; không phải hướng dẫn biến APK tải về
thành ứng dụng đặc quyền. Bản Play/test thông thường vẫn phải hoạt động trong
Android sandbox và coi capability này là không có.

Mục tiêu của quyền là các điều khiển đã được phê duyệt trong AnyAuto: trạng
thái Developer options, tùy chọn USB debugging đi kèm, và recovery Wireless
debugging do người dùng bật. Quyền không được dùng để cung cấp remote shell,
ghi khoá Settings tuỳ ý, hoặc thay đổi policy thiết bị.

## Phân phối image

`WRITE_SECURE_SETTINGS` là quyền `signature|privileged|development|...` trên
AOSP. Một APK trong `/system/app` chỉ là system app, không tự trở thành
privileged app. OEM phải preinstall APK OEM trong thư mục `priv-app` của image
partition, ví dụ:

```
/product/priv-app/AnyAutoOem/AnyAutoOem.apk
```

`/system_ext/priv-app` là lựa chọn thay thế khi ownership của sản phẩm thuộc
system extension; chỉ chọn **một** partition cho package trong một product.
Không đặt bản sao cùng package ở nhiều partition. Không dùng `/vendor` cho
quyền nền tảng này trừ khi policy/platform của OEM chứng minh rõ quyền và
partition đó hợp lệ.

Package name, certificate và authority của OEM flavor phải được xác định ngay
từ đầu. Giữ package name khác Play/test khi signer hoặc kênh update khác nhau;
điều này tránh update user-space thay thế nhầm APK đặc quyền.

## Privapp allowlist cùng partition

Image phải mang file allowlist trong `etc/permissions` **cùng partition** với
APK. Ví dụ với placement `/product`:

```
/product/etc/permissions/privapp-permissions-anyauto.xml
```

Nội dung tối thiểu, dùng package name OEM thật:

```xml
<permissions>
    <privapp-permissions package="com.example.anyauto.oem">
        <permission name="android.permission.WRITE_SECURE_SETTINGS" />
    </privapp-permissions>
</permissions>
```

Chỉ allowlist `WRITE_SECURE_SETTINGS`; không sao chép danh sách quyền của app
khác hoặc cấp sẵn các quyền shell, cross-user, install/package management.
Trên Android 9+ allowlist không đầy đủ cho privileged permission có thể làm
thiết bị không boot. Tên package, APK placement và allowlist vì vậy là một
thay đổi atomic trong cùng image review. Các quyền mới được yêu cầu ở bản
update cần được đánh giá và allowlist rõ ràng; không xem bản update là quyền
tự động mở rộng đặc quyền.

## Signing và ownership cập nhật

OEM/ROM owner quản lý khóa ký của APK preinstall, khóa ký image và kênh OTA.
Mọi update thay thế package preinstalled phải có signer tương thích với APK
đang cài; signer khác bị Package Manager từ chối. OTA image cũng phải do khóa
được thiết bị tin cậy ký.

Chọn một trong các mô hình sau và ghi nó vào release contract:

1. **OEM OTA only:** đặc quyền chỉ thay đổi qua OTA OEM. Đây là mô hình ưu tiên
   vì OEM review toàn bộ mã chạy với quyền settings.
2. **OEM-controlled compatible app updates:** chỉ dùng nếu OEM quản lý signer,
   version policy và review bảo mật cho từng APK update. Cần kiểm thử privilege
   sau mỗi update và rollback.
3. **Play flavor tách biệt:** package/signing/update channel độc lập, không có
   privileged permission. Đây là mô hình an toàn cho phân phối đại trà.

Không phát hành APK OEM đặc quyền qua một channel mà ownership signer hoặc
quyền phê duyệt bản cập nhật không rõ. Không chia sẻ private signing key vào
repository ứng dụng hay CI không được kiểm soát.

## Ranh giới bảo mật của AnyAuto OEM

- Chỉ bật capability sau `checkSelfPermission(WRITE_SECURE_SETTINGS)` thực sự
  trả về granted. Allowlist, preference, hoặc exit code shell không phải nguồn
  chân lý.
- Giữ `ADB_CONNECTED`, `WORKER_CONNECTED` và
  `SECURE_SETTINGS_GRANTED` là các capability tách biệt. Worker không được
  ngắt chỉ vì settings capability bị từ chối.
- Mọi thao tác Settings là allowlist cố định trong mã, chạy sau opt-in của
  người dùng và có kiểm tra kết quả. Không expose generic key/value writer,
  arbitrary command, exported component hoặc network API để điều khiển quyền.
- Tắt Developer options có thể dừng Wireless debugging/Advanced; UI phải cảnh
  báo trước, dừng recovery tự động, và xác nhận trạng thái sau thao tác.
- Log/diagnostics không chứa pairing code, private key, nonce hoặc raw shell
  command/output. Thay đổi privileged code cần security review riêng.

## Ma trận xác minh phát hành

| Nhóm | Kiểm tra | Kết quả PASS |
| --- | --- | --- |
| Image layout | Kiểm tra đường dẫn APK và XML trong artifact image. | APK ở đúng `priv-app`; XML ở `etc/permissions` cùng partition; không có bản sao package. |
| Allowlist | So package name/quyền thực tế với XML; boot production image. | Chỉ có `WRITE_SECURE_SETTINGS`; không privapp violation, không boot failure. |
| Identity | Kiểm tra certificate, package, version và update/rollback path. | Update signer tương thích; signer khác bị từ chối; package Play/test không thay thế OEM. |
| Permission | Mở OEM flavor trên user build và kiểm tra Android permission state. | `checkSelfPermission` granted chỉ ở OEM flavor; Play/test vẫn denied an toàn. |
| Chức năng | Bật/tắt từng settings capability đã phê duyệt; kiểm tra return value và reboot. | Chỉ đúng setting thay đổi; trạng thái được xác minh lại; failure không báo thành công. |
| Isolation | Chạy Advanced khi secure settings capability unavailable/disabled. | ADB/worker giữ lifecycle riêng; controls đặc quyền bị vô hiệu hoá rõ ràng. |
| Security | Fuzz exported components/IPC và review diagnostics. | Không có arbitrary settings/shell path, cross-user write hoặc rò bí mật. |
| Maintenance | Chạy smoke/regression sau OTA, update APK và rollback ở từng OEM/API target. | Không mất quyền ngoài dự kiến, không loop recovery và có đường khôi phục được ghi nhận. |

## Quyết định trước khi ship

OEM release owner cần phê duyệt package identity, partition, allowlist, signer
ownership, OTA/update model, danh sách settings cho phép ghi, threat model và
ma trận thiết bị/API. Nếu một điều kiện chưa đạt, phát hành flavor sandboxed và
hiển thị controls đặc quyền là unavailable; không dùng nó làm lý do nới rộng
quyền hoặc bypass policy của thiết bị.
