# Bàn giao AnyAuto — 02/12/2026

## Cách phối hợp và sở thích

- Bốn phiên: Điều phối, Architect, Developer và Reviewer. Điều phối tiếp nhận yêu cầu, giao việc, tổng hợp; Developer sửa code và build; Reviewer review độc lập; Architect thiết kế và ghi tài liệu khi cần.
- Workspace chung `C:\Users\lehon\StudioProjects\AnyAuto`; giữ mọi thay đổi chưa commit, không reset hoặc xóa. Tình trạng Git có nhiều thay đổi và file mới; không tự cho đó là rác.
- Người dùng tự kiểm thử điện thoại hiện nay; không tự thao tác thiết bị nếu chưa được yêu cầu. Không cần kiểm thử Standard khi đang xử lý Advanced.
- Bản test dùng package `com.mag.anyauto2.test`, nhãn `AnyAuto Test`, không ghi đè production. Sau mỗi build test, tải APK mới lên thư mục Drive `https://drive.google.com/drive/folders/1GS3yowh7hzw7dO97Gb8oZFcDfYiw2l-q`, thay file cũ. Xác nhận tải hoàn tất trước khi nói đã tải xong; nếu còn chạy phải nêu rõ. Developer là người build. Người dùng không muốn hỏi lại có dùng bản mới nhất hay không.

## Kiến trúc và yêu cầu quan trọng

- Advanced dùng Wireless ADB tích hợp thay cho ứng dụng Shizuku. Điện thoại không root. Người dùng muốn ghép nối bằng mã sáu số trong thông báo, app tự phát hiện cổng; đã yêu cầu bỏ giao diện nhập/chọn cổng thủ công. Cần giữ thông báo lỗi hữu ích khi discovery thất bại.
- Khi ADB và worker hoạt động, app có chức năng cấp `WRITE_SECURE_SETTINGS` để bật/tắt Developer options, có tùy chọn đi kèm USB debugging, tile/widget/shortcut. Phải kiểm tra quyền Android thực tế, không báo thành công giả.
- Màn preview điện thoại và Android Auto, chia đôi, đổi vị trí, reset, hạn chế che màn hình là các yêu cầu trước đó. Tham khảo code và các tài liệu trong `docs/` để biết chi tiết; không suy đoán mọi tính năng đã được kiểm chứng.

## Trạng thái đang xử lý

- Người dùng xác nhận worker Advanced đã kết nối. Log mới nhất khi cấp quyền là `secure settings grant DENIED permission absent`: mã DENIED bao gồm SecurityException/denied/Denial, còn Android báo quyền chưa cấp. Chưa xác định lý do chính xác và không thể kết luận do mất ADB hay OEM.
- Reviewer kiểm tra các APK test gần đây có khai báo `WRITE_SECURE_SETTINGS`. Developer đã build bản chẩn đoán mới phân loại thêm lỗi, ghi user ID, exit code, APK hash; chưa test thực tế và chưa chứng minh lỗi đã được sửa.
- APK chẩn đoán: `C:\Users\lehon\AppData\Local\Temp\anyauto-grant-diagnostic-a140c39ec45a453c8802c04e94efed1f\anyauto-test.apk`, SHA-256 `558284C01C2527328ECF7FBC0F45154C815F2E38552DB98ABB69CEF5CEC7F6F3`, version 0.23/code 23. Drive Version 14 đã bắt đầu upload; tại thời điểm bàn giao chưa xác nhận hoàn tất. Sau khi tải hoàn tất, chờ người dùng thử và cung cấp Pairing diagnostics mới để xác định nguyên nhân thực tế.
- Tài liệu liên quan: `docs/advanced-wireless-adb.md`, `docs/test-plan-wireless-adb.md`, `docs/test-results-wireless-adb.md`. Đọc thêm source và xác minh tình trạng mới trước khi thực hiện.

## Các phiên cũ

- Điều phối: `01a2187a-6cab-7f40-bf38-90d29e6121ab`
- Architect: `01a235d5-d8c1-7132-b12e-e90729e0c9e7`
- Developer: `01a235d5-cc0b-73f2-b3c7-bef83e7cda06`
- Reviewer: `01a235d5-c2db-7f50-abe4-d43fb50399da`
