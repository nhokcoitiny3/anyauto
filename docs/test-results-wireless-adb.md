# Kết quả kiểm thử Wireless ADB — 2026-12-02

- APK: `anyauto-test.apk`, version 0.23 (23), SHA-256 `AA9635D0F88B36CE715A72ABAEFBD53C8669AB55D496558C95B560E2EA0E96EA`.
- Thiết bị: OPPO PJZ110, Android 17 / API 37; kết nối ADB Wi-Fi. Công cụ: `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`.
- ID-01 **PASS một phần**: badging xác nhận `com.mag.anyauto2.test`; manifest có `com.mag.anyauto2.test.worker-handshake` và `com.mag.anyauto2.test.files`. Chưa kiểm tra đầy đủ chữ ký và component. `androidx.car.app.connection` xuất hiện trong manifest dưới dạng query; thiết bị có provider Android Auto tương ứng.
- ID-02 **PASS một phần**: người dùng xác nhận cài xong; PackageManager liệt kê cả `com.mag.anyauto2.test` và `com.mag.anyauto2`, provider test đúng authority và test version 0.23. Test mở được, hiển thị `Wireless worker stopped`. Chưa so sánh dữ liệu production trước/sau hoặc mở production; không clear, force-stop hoặc gỡ production.
- ADB-01 **BLOCKED**: chưa ghép cặp client test; cần người dùng mở Wireless ADB setup trong bản test, vào Developer options > Wireless debugging > Pair device with pairing code và hoàn tất nhập mã/cổng. Chưa có worker nên các ca Advanced/Surface/input chưa chạy.
- UI: màn hình chính test mở được. Khởi chạy trực tiếp `WirelessSetupActivity` từ shell bị từ chối vì activity không exported; đây là chính sách bảo vệ mong đợi, không phải crash. UI trên điện thoại thay đổi foreground trong lúc thao tác, nên không tiếp tục gửi tọa độ có thể tác động app khác.
- Standard, lifecycle nâng cao, DHU và xe **NOT RUN**; chưa có bằng chứng PASS. Không build trong phiên kiểm thử.

## Lượt kiểm thử trực tiếp tiếp theo

**Điều chỉnh phạm vi:** người dùng yêu cầu dừng kiểm thử Standard. Kết quả STD-01 bên dưới là quan sát đã thực hiện trước khi có yêu cầu này; không tiếp tục các ca Standard. Phạm vi còn lại chỉ gồm Advanced/Wireless ADB và an toàn production.

- ID-02 **PASS một phần**: PackageManager vẫn liệt kê cả prod và test; chỉ mở và thay đổi cài đặt app test. Chưa xác minh dữ liệu bên trong prod.
- ADB-03 **PASS một phần**: nút tìm connection port hiển thị cổng khớp mục Wireless debugging của máy. Chưa kiểm tra nhiều quảng bá, nhập tay hoặc kết nối.
- ADB-01 **BLOCKED**: Settings hiển thị hộp mã ghép cặp, nhưng khi chuyển khỏi Settings sang Recent Apps, hộp biến mất. Setup test không có ô nhập qua notification trong trạng thái đã quan sát; chưa hoàn tất pairing. Cần bố trí Settings và app test đồng thời (chia đôi màn hình nếu OEM hỗ trợ) để nhập mã khi hộp còn mở. Không ghi mã vào tài liệu hoặc log.
- STD-01 **PASS một phần**: chọn Standard hiện prompt MediaProjection; chọn Hủy trở lại app, hiện thẻ yêu cầu cho phép chia sẻ, không thấy crash. Chưa xác nhận phần cho phép/chia sẻ thực tế; chưa có xe/DHU.
- ADV-01 **PASS một phần**: picker mở được, tìm chuỗi `1.1.1.1` lọc được kết quả, chọn và Done trở lại màn hình chính. Chưa xác minh lưu sau khởi động lại hoặc nội dung trên xe.
- Các ca pairing sai/hết hạn, xác thực, cấp quyền, bootstrap, reconnect, preview/split/input, projection đầy đủ và crash/lifecycle **NOT RUN/BLOCKED**, không suy ra PASS. DHU/xe không có trong phiên.

## Thử chia đôi để ghép cặp

- Đã mở setup test và Recent Apps; có hai thẻ cùng nhãn AnyAuto (prod và test), không thể phân biệt chắc chắn qua nhãn UI. Trong lúc thao tác, foreground chuyển sang trang đặt lại hệ thống; đã dừng cử chỉ ngay, không chọn thao tác đặt lại, và đưa MainActivity của package test về tiền cảnh bằng component tường minh.
- Ghép cặp vẫn **BLOCKED**: chưa thiết lập được hai cửa sổ đồng thời và chưa chứng minh worker/TLS. Cần người dùng hỗ trợ đưa Settings Wireless debugging và AnyAuto test vào split-screen, hoặc một cơ chế nhập mã trong notification của bản test. Chưa chạy các ca phụ thuộc worker.

## APK mới có notification

- APK SHA-256 `34A0F6772D29FD05DA8A1B8CBC92878E6851292928677BFE07929917057F2A73`; badging xác nhận package `com.mag.anyauto2.test`, nhãn `AnyAuto Test`, authority worker và files thuộc test; chứng thư SHA-256 `6bee56fc19bbea7116f8d81a2cd76c64a4f94bee0be1b80d4417ccc25370982e`.
- Cập nhật **BLOCKED**: ADB mặc định báo hai server khác phiên bản xung đột và reset kết nối. Đã mở server SDK riêng trên cổng 5038, kết nối lại Wi-Fi và thử `install -r --no-incremental` đúng APK test; lệnh vẫn không trả kết quả sau hơn 20 giây, đã ngắt. Chưa xác nhận bản mới được cài; không tiến hành pairing hay đánh dấu notification PASS. Không thao tác production.
- Thử lại theo yêu cầu: kết nối server riêng báo `device`, nhưng cài lại vẫn treo hơn 30 giây; màn hình hiện launcher, không thấy prompt cài. Thử truyền APK riêng bằng `adb push` cũng treo và bị ngắt; đường dẫn file tạm trên máy không tồn tại sau đó. Kết luận giới hạn: lệnh ADB nhỏ có phản hồi nhưng truyền APK qua kết nối hiện tại chưa thành công; chưa xác định nguyên nhân gốc.
