# Kế hoạch kiểm thử AnyAuto Wireless ADB

## Phạm vi và cách ghi kết quả

Mục tiêu: xác minh Advanced dùng Wireless ADB thay Shizuku, không làm hỏng Standard và các chức năng hiện có. Kế hoạch là tiêu chí kiểm thử, không khẳng định tính năng đã hoạt động. Mỗi ca ghi **PASS / FAIL / BLOCKED / NOT RUN**, phiên bản APK và hash, application ID, Android/API, hãng/model, user/profile, mạng, thời gian, bước tái hiện, kết quả thực tế và log đã loại bí mật. Không ghi mã ghép cặp, nonce, khóa, nội dung màn hình nhạy cảm vào báo cáo.

**Điện thoại** gồm thao tác UI, preview, headless và kiểm tra ADB có dây. **DHU** là Android Auto Desktop Head Unit nếu có; nó hữu ích nhưng không thay thế xe thật. **Xe** chỉ chạy khi xe đỗ an toàn. Những ca không có thiết bị tương ứng phải đánh dấu BLOCKED, không suy ra PASS.

## Điều kiện an toàn và môi trường

- Chưa build hoặc cài theo kế hoạch này cho đến khi được yêu cầu. Mọi APK thử trên máy thật phải có application ID **`com.mag.anyauto2.test`**, authority riêng theo ID đó và tên artifact phân biệt; không cài đè hoặc gỡ `com.mag.anyauto2`. Kiểm tra package và authorities trong **APK thực tế** trước khi cài, không chỉ đọc cấu hình; dừng nếu không đúng. Không dùng lệnh cài tự động mặc định khi chưa xác nhận ID.
- Sau khi được phép, dùng đúng `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`, xác định serial và chỉ định `-s <serial>` cho mọi lệnh. Xác nhận thiết bị, package test/prod và trạng thái trước/sau; không xóa dữ liệu hay gỡ production. Các ca revoke, reboot, force-stop, xóa dữ liệu hoặc thay đổi debugging làm thay đổi thiết bị: chỉ thực hiện trên thiết bị/profile thử nghiệm và theo phạm vi người dùng cho phép. Revoke ADB toàn hệ thống có thể ảnh hưởng các host khác; ưu tiên Forget đúng pairing test.
- Chuẩn bị ít nhất một app hiển thị được và một app có ô nhập, nội dung không nhạy cảm; mạng Wi-Fi được phép; bản prod hiện hữu nếu cần kiểm tra song song. Ghi baseline cài đặt, chế độ màn hình/keyboard, quyền, danh sách pairing và ứng dụng chọn trong prod để đối chiếu. Giữ cách khôi phục kết nối USB khi thử Wi-Fi.
- Ma trận mở rộng: Android 11, 13, 14, 16; Pixel/AOSP và các OEM mục tiêu; ghi chính xác mẫu được chạy. Android 10: Advanced phải báo không hỗ trợ Wireless pairing, Standard vẫn hoạt động. Kiểm tra profile khác chỉ khi có môi trường phù hợp.

## 1. Định danh và cài song song — điện thoại

| ID | Bước | Kết quả mong đợi |
| --- | --- | --- |
| ID-01 | Kiểm tra badging/manifest APK test, package, component đầy đủ, hai provider authorities và chữ ký; xác nhận ID `.test` trước khi cài. | Đúng ID test, authority duy nhất, component trỏ lớp thực tế. Sai thì dừng, không cài. |
| ID-02 | Khi được phép, cài test song song prod; mở từng app và thay một cài đặt/chọn app trong test. | Cả hai vẫn mở, dữ liệu và cài đặt tách biệt; prod không bị thay thế. |
| ID-03 | Pair và khởi chạy worker test khi prod hiện diện. Kiểm tra UID và provider đích; thử cập nhật/reinstall test khi được phép. | Worker dùng APK, UID, authority của test; không điều khiển/cấp quyền/đổi cấu hình prod; sau cập nhật không dùng worker cũ. |
| ID-04 | Kiểm tra đường FileProvider/luồng update test và nhãn app. | URI test không trỏ provider prod; không tự cài APK production. Không thực hiện cài update ngoài phạm vi cho phép. |

## 2. Setup, pairing và bảo mật — điện thoại

| ID | Bước | Kết quả mong đợi |
| --- | --- | --- |
| ADB-01 | Mở Advanced khi chưa pair, tắt Shizuku; làm theo hướng dẫn, bật developer options và wireless debugging, chấp nhận mạng; nhập pairing port và mã hợp lệ rồi connection port riêng. | Pair, self-connect, worker shell và UI trạng thái đúng; không cần Shizuku. Đối chiếu UID shell và handshake, không coi kết nối ADB đơn thuần là READY. |
| ADB-02 | Thử mã sai, hết hạn, rỗng, không đủ chữ số; cổng sai, ngoài dải, pairing port dùng để connect và ngược lại. | Báo lỗi rõ, không ghi cờ đã pair khi thất bại; có thể thử lại, không crash hoặc loop. |
| ADB-03 | Dò mDNS và nhập cổng thủ công; nếu có, quảng bá nhiều ADB service/cổng sai trước cổng đúng, rồi thử mạng không có discovery. | Không tin host mDNS, chỉ kết nối loopback; các ứng viên không ngăn cổng đúng; nhập tay hoạt động hoặc thông báo lỗi có thể khôi phục. |
| ADB-04 | Từ chối mạng, tắt wireless debugging, ngắt/đổi Wi-Fi, captive network, cổng không lắng nghe; thử lại khi mạng hợp lệ. | Timeout hữu hạn, trạng thái đúng nguyên nhân có thể xác định; không tự kết luận pairing bị revoke chỉ vì timeout. |
| ADB-05 | Forget pairing test hoặc revoke test có chủ đích; thử lại, rồi pair mới. | Không báo READY bằng credential cũ; hướng dẫn ghép lại; lần mới hoạt động. Không thu hồi pairing của host khác. |
| SEC-01 | Kiểm tra logcat, crash report, UI và dữ liệu backup thử nghiệm trong các ca thành công/lỗi. | Không lộ mã, private key, nonce hoặc lệnh chứa bí mật; khóa không lưu ở vùng chia sẻ. |
| SEC-02 | Thử gọi provider từ app khác UID, challenge sai/hết hạn/replay, publish sai pha, Binder sai descriptor, thao tác Worker từ UID khác; thử song song hai bootstrap. | Từ chối, không lấy được worker/Surface, không làm hủy phiên hợp lệ; không có remote shell tùy ý. Fixture thử nghiệm phải cô lập; UID shell đã được cấp quyền vẫn có đặc quyền rộng. |
| SEC-03 | Xem trạng thái `WRITE_SECURE_SETTINGS` của test trước/sau: mặc định; từ chối; opt-in cấp; tắt tự phục hồi; thu hồi quyền qua luồng hỗ trợ. | Không cấp hoặc ghi setting khi chưa opt-in tương ứng; phân biệt tắt tính năng với thu hồi quyền; báo kết quả thực, không cấp nhầm prod, không tự cấp lại sau revoke. |
| SEC-04 | Nếu môi trường hỗ trợ, chạy trong user/profile khác; thử UID/authority sai và cập nhật hoặc gỡ/cài lại test có chủ đích. | Xác thực đúng user, UID, chữ ký và APK hiện hành; profile không hỗ trợ báo rõ, không chấp nhận Binder của profile khác. |

## 3. Worker, khôi phục và vòng đời — điện thoại

| ID | Bước | Kết quả mong đợi |
| --- | --- | --- |
| LIFE-01 | Tạo preview/display, sau đó giết worker shell thử nghiệm; quan sát trạng thái và kết nối lại. | Binder death được phát hiện; Surface/display/wakelock cũ được giải phóng; display mới có ID hợp lệ, không có hai worker hoặc dùng ID cũ. |
| LIFE-02 | Hủy/đóng setup khi đang discovery, pair, kết nối, ghi nonce và chờ handshake; xoay màn hình hoặc đưa app nền ở mỗi bước. | Hủy hữu hạn, không publish worker sau khi hủy, không worker mồ côi hoặc giữ tài nguyên; có thể thử lại. |
| LIFE-03 | Ngắt ADB transport khi worker đang hoạt động; sau đó giết riêng app test, force-stop test, mở lại; reboot nếu được phép. | Mất transport không tự coi worker chết; app chết giải phóng worker. Force-stop không hứa tự chạy; sau mở lại/reboot phục hồi hoặc hướng dẫn đúng, không vòng lặp vô hạn. |
| LIFE-04 | Bắt đầu setup thủ công đồng thời tự reconnect, lặp nhanh Start/Cancel; thử timeout và Binder chết giữa publish và nhận. | Không phiên nào hủy/chiếm Binder phiên khác; tối đa một worker được nhận; không rò worker hoặc treo UI. |
| LIFE-05 | Thử bật/tắt opt-in recovery, từ chối quyền, thay đổi Wi-Fi và debugging sau reboot. | Chỉ ghi setting khi được chọn và còn quyền; thao tác tắt ngăn lần ghi tiếp theo; không suy ra adbd sẵn sàng chỉ vì ghi thành công. |
| LIFE-06 | Để preview hoặc xe hoạt động, đổi kích thước/Surface, đóng và mở lại nhiều lần, chuyển app nền/foreground; quan sát tài nguyên trước/sau. | Không màn hình đen kéo dài, leak Surface/display/wakelock, crash hoặc tăng tài nguyên liên tục; không tiết lộ frame cũ. |
| LIFE-07 | Thu thập crash report bằng lỗi có kiểm soát trong môi trường test; copy/clear, khởi động lại. | Báo cáo hữu ích, không có bí mật; clear chỉ xóa báo cáo test, app mở bình thường. |

## 4. Advanced, preview và điều khiển — điện thoại; DHU/xe như ghi chú

| ID | Bước | Kết quả mong đợi |
| --- | --- | --- |
| ADV-01 | Chọn/bỏ chọn, tìm kiếm nhiều ứng dụng; đóng mở app, xác nhận danh sách, thứ tự và lựa chọn còn đúng. | Chỉ app được chọn xuất hiện; search chính xác, lựa chọn được lưu và không ảnh hưởng prod. |
| ADV-02 | Dùng Try/preview mở app, chuyển app, xoay/resize và đóng preview; thử app dọc và app bảo vệ nội dung. | Frame đúng Surface, tỷ lệ và input đúng; app dọc hiển thị hợp lý; nội dung bảo vệ có thể đen theo chính sách hệ thống và được ghi nhận riêng. |
| ADV-03 | Trên fixture, chạm, kéo, scroll, fling, pinch/đa điểm, Back và keyboard; so sánh tọa độ ở mép và sau resize. | Sự kiện tới đúng display và vị trí, không chạm nhầm màn hình điện thoại hoặc pane kia; keyboard mở/đóng đúng trường và vị trí đã chọn. |
| ADV-04 | Tạo split, chọn app trái/phải, đổi pane mục tiêu, hoán đổi, đóng từng app, thoát split và mở lại. | Hai Surface độc lập; nội dung, focus, input và keyboard theo đúng pane; đóng một pane không phá pane còn lại; không còn display thừa sau thoát. |
| ADV-05 | Kiểm tra trusted display và input fixture trước READY; thử từ chối capability hoặc lỗi tạo display. | Chỉ báo READY sau khi thực sự chứng minh được capability bắt buộc; lỗi có thể giải thích và không điều khiển sai display. |
| ADV-06 | Thử keyboard trên điện thoại/trên xe, Keep phone screen on, khóa/mở khóa, ngủ/thức và rời phiên. | Hành vi đúng setting và khả năng thiết bị; phone/power trở lại bình thường khi rời; ghi nhận display group và giới hạn OEM. Cần xe để xác nhận hành vi thực khi kết nối xe. |
| ADV-07 | **DHU và xe:** mở từ Android Auto, Apps, Back, Keyboard, Close, ẩn/hiện thanh, đổi bên, full screen; vào/ra dashboard. | Frame và điều khiển đúng; nội dung dashboard hiển thị; không cướp điều hướng hiện hữu. Kiểm tra DHU và xe độc lập. |
| ADV-08 | **Xe:** touch, scroll, pinch nếu host hỗ trợ; thử rotary/touchpad, pan, click, scroll cạnh, ẩn pointer sau timeout, nút Back xe. | Host gửi sự kiện được xử lý đúng; pane/bar/focus chính xác, không click ngoài ý muốn. Ghi rõ phần cứng và sự kiện host không hỗ trợ. |
| ADV-09 | **Xe:** ngắt/cắm USB hoặc rời/kết nối lại Android Auto, chuyển app xe, nhận cuộc gọi/điều hướng, đổi kích thước surface/dashboard. | Không treo hoặc để màn hình điện thoại tối ngoài ý muốn; khôi phục phiên hoặc hiển thị hành động cần thiết, không rò display. |

## 5. Standard và chức năng chung — điện thoại; DHU/xe như ghi chú

| ID | Bước | Kết quả mong đợi |
| --- | --- | --- |
| STD-01 | Chọn Standard không bật ADB/Shizuku; từ chối rồi cho phép screen sharing. | Từ chối không crash; cho phép hiển thị đúng màn hình, báo trạng thái rõ. Không yêu cầu ADB cho Standard. |
| STD-02 | Bật/tắt Accessibility; thử tap, swipe, Back; thu hồi projection và Accessibility giữa phiên. | Hình vẫn chia sẻ khi không có Accessibility; điều khiển chỉ hoạt động sau đồng ý, thu hồi dừng khả năng tương ứng và hướng dẫn khôi phục. |
| STD-03 | Dùng split-screen của điện thoại, khóa/mở, chuyển app; đổi Standard ↔ Advanced và mở lại phiên xe. | Standard phản chiếu đúng nội dung được cho phép; tài nguyên chế độ cũ được giải phóng; không còn worker hoặc projection ngoài ý muốn. |
| STD-04 | **DHU và xe:** lặp lại chia sẻ, touch, swipe, Back và ngắt kết nối. | Nội dung và điều khiển tương ứng điện thoại; xử lý rời xe/thu hồi an toàn. |
| UI-01 | Kiểm tra Help, trạng thái lỗi, cài cho xe, lựa chọn thanh điều hướng, keyboard, cập nhật tự động/bằng tay và không có mạng. | Nội dung đúng Wireless, không yêu cầu Shizuku; setting được lưu; thông báo lỗi rõ; không tự cài APK hay sửa production. |

## Thứ tự chạy và điều kiện nghiệm thu

1. Chốt snapshot mã/APK và kiểm tra ID/authority (ID-01), sau đó mới cài test nếu đã được yêu cầu. Ghi nhận mọi giới hạn và quyền được phép thay đổi.
2. Chạy ADB-01/02/04, SEC-01/02, LIFE-01/02/04 và ADV-02/03/05 trên điện thoại trước. Nếu pairing, Binder/Surface hoặc xác thực thất bại, dừng phụ thuộc vào Advanced và ghi BLOCKED các ca sau.
3. Chạy phần còn lại trên điện thoại, rồi DHU nếu có, cuối cùng xe thật khi đỗ. Kiểm tra Standard độc lập ngay cả khi Advanced bị chặn.
4. Chấp nhận thay Shizuku chỉ khi các ca bắt buộc trên thiết bị mục tiêu đạt, không còn lỗi P0/P1, không làm hỏng prod, và có bằng chứng cho trusted display/input, lifecycle và handshake; các OEM/API/xe chưa chạy phải liệt kê rõ. Không xem build thành công, UID 2000 hay Binder sống là bằng chứng đủ.
