# Advanced: Wireless ADB không phụ thuộc Shizuku

## Mục tiêu và phạm vi

Thay toàn bộ phụ thuộc runtime, API, provider và trải nghiệm Shizuku bằng kết nối ADB do AnyAuto quản lý. Advanced tiếp tục dùng worker UID shell để tạo virtual display, khởi chạy activity, chuyển input và truyền Surface; Standard vẫn là chế độ riêng. Không dùng Shizuku hay fork làm fallback. Tài liệu này là thiết kế, không phải xác nhận các PoC đã thành công.

Android 11 trở lên là phạm vi Wireless debugging ban đầu. Android 10 không có luồng pairing Wireless debugging tương đương; nếu cần hỗ trợ Advanced phải thiết kế bootstrap USB riêng. Không tuyên bố có thể thiết lập lần đầu bằng một chạm: người dùng phải bật Developer options, Wireless debugging, chấp nhận mạng và chủ động ghép cặp trong Settings. Chính sách thiết bị hoặc OEM có thể ngăn thao tác.

## Cơ sở và giới hạn

- Trên AOSP, `AdbService` quan sát `adb_wifi_enabled` và đưa thay đổi vào đường khởi động ADB Wi-Fi. Giá trị ghi thành công không đảm bảo mạng được tin cậy, daemon sẵn sàng hay kết nối thành công. Setting là API ẩn và có thể khác trên OEM. [Cách adbd khởi động](https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/docs/dev/how_adbd_starts.md)
- `WRITE_SECURE_SETTINGS` không có hộp thoại runtime cho app thường. Trên các bản hỗ trợ cấp quyền development, shell có thể thử `pm grant` cho quyền đã khai báo; phải kiểm tra kết quả và quyền thực tế. Không suy ra `MANAGE_DEBUGGING` cũng có thể được cấp. [Android permissions](https://developer.android.com/reference/android/Manifest.permission)
- Pairing key, quyền ghi setting, trạng thái mạng, phiên ADB và worker là các trạng thái độc lập. Pairing không đồng nghĩa đang kết nối; quyền không chứng minh daemon đang chạy. [ADB](https://developer.android.com/tools/adb)
- Trusted display, khởi chạy activity, input, keyboard và power hiện dựa vào quyền shell và API ẩn; tính tương thích theo phiên bản và OEM cần kiểm chứng. Không hứa tương đương trên mọi thiết bị.

## Onboarding và trạng thái

Màn hình Advanced giải thích quyền ADB rộng, yêu cầu Android 11+, và các bước người dùng sẽ thực hiện. Nút mở Developer options; hướng dẫn người dùng bật Wireless debugging, cho phép mạng, chọn pair bằng mã. Nhận mã qua giao diện thuận tiện, không ghi log. Chỉ self-connect tới loopback của chính thiết bị; mDNS chỉ dùng tìm cổng, không tin địa chỉ do discovery cung cấp. Khi discovery thất bại, người dùng nhập cổng, không nhập host tùy ý. Kiểm tra dải cổng và cố định đích loopback cho cả pairing và kết nối; khả năng adbd lắng nghe trên loopback phải được PoC trên từng nền tảng. Pairing port và connection port là hai endpoint khác nhau. Không tự thao tác Settings bằng Accessibility.

| Trạng thái | Hành động và chuyển tiếp |
| --- | --- |
| `NEEDS_SETUP` | Hướng dẫn mở Settings và chọn pairing; chuyển `PAIRING` khi có endpoint và mã. |
| `PAIRING` | Pair bằng khóa riêng; thành công chuyển `CONNECTING`. Mã sai/hết hạn cho nhập lại, không lưu mã. |
| `CONNECTING` | Tìm connection endpoint, TLS bằng khóa đã pair; timeout/mạng lỗi cho thử lại hoặc mở Settings. Không tự kết luận pairing bị thu hồi. |
| `VERIFY_SHELL` | Kiểm tra UID thực tế; yêu cầu UID 2000 trên thiết bị không root. Chỉ thử cấp `WRITE_SECURE_SETTINGS` sau opt-in riêng; kiểm tra exit status và quyền hiện tại độc lập. |
| `STARTING_WORKER` | Bootstrap worker, xác thực và kiểm tra phiên bản Binder; chỉ `READY` sau kiểm tra display và input thực tế bên dưới. |
| `READY` | Theo dõi Binder death; giải phóng display và chuyển sang phục hồi khi worker chết. Mất ADB transport không mặc định nghĩa worker đã chết. |
| `NEEDS_NETWORK_APPROVAL` | Hướng dẫn người dùng cho phép mạng trong Settings; không đoán từ một timeout đơn lẻ. |
| `PAIR_AGAIN` | Chỉ đưa ra sau bằng chứng xác thực thất bại hoặc người dùng chọn ghép lại; Forget/revoke yêu cầu pair mới. |
| `PERMISSION_DENIED` | Cho phép tiếp tục phiên hiện tại nếu worker hoạt động; giải thích việc bật lại tự động có thể không khả dụng. |
| `WORKER_FAILED` / `UNSUPPORTED` | Hiển thị bước thất bại, thông tin chẩn đoán không nhạy cảm, thử lại hoặc dùng Standard. |

Xin opt-in riêng, mặc định tắt, trước khi thử cấp `WRITE_SECURE_SETTINGS`; giải thích quyền ghi setting hệ thống và mục đích. Tự bật lại debugging là opt-in riêng, mặc định tắt, có công tắc tắt bất cứ lúc nào; tắt phải dừng các lần ghi/phục hồi tiếp theo. Cung cấp thao tác thu hồi quyền đã cấp: thử `pm revoke` qua shell khi có kết nối, kiểm tra lại quyền và báo rõ nếu chưa thu hồi được cùng hướng dẫn thủ công; xóa cờ opt-in không tự thu hồi quyền hệ thống. Không tự cấp lại sau khi thu hồi trừ khi người dùng chọn lại.

Quyền phải kiểm tra bằng `checkSelfPermission` mỗi lần cần, không tin cờ đã lưu. Khi có quyền và người dùng đã chủ động chọn tự phục hồi, có thể thử ghi setting, kiểm tra kết quả rồi đợi discovery và kết nối có timeout/backoff. Ghi `DEVELOPMENT_SETTINGS_ENABLED` không chứng minh Settings đã khôi phục đầy đủ; kiểm chứng riêng trước khi dựa vào nó. Nếu không thành công, yêu cầu người dùng bật lại trong Settings.

`READY` yêu cầu handshake thành công và kiểm tra chức năng thực: tạo trusted display có Surface, xác minh cờ/năng lực thực tế và truyền frame; kiểm tra input có đích đúng display bằng fixture do AnyAuto sở hữu, xác nhận sự kiện đến đích. Không inject vào app người dùng để thăm dò. Nếu không thể chứng minh trusted display hoặc input, báo lỗi năng lực thay vì READY; tách các tính năng tùy chọn như display thứ hai, keyboard và power thành capability được kiểm tra riêng. Xác minh lại sau khi worker/display được tạo lại.

## Worker và IPC

ADB chỉ bootstrap một `app_process` chạy từ APK hiện hành; xác minh UID, phiên bản và đường dẫn APK. Shell không làm UID của app trở thành shell. Giữ `IDisplayService` như hợp đồng điều khiển, nhưng thay tầng bind Shizuku bằng bootstrap và trao Binder được xác thực. Surface phải đi qua Binder/Parcelable: socket hoặc stdout ADB không tự truyền được Binder handle hay Surface.

Thiết kế handshake cần PoC: worker chuyển Binder đến một endpoint app được bảo vệ, kèm nonce ngẫu nhiên dùng một lần gắn với lần bootstrap; app kiểm tra danh tính caller UID shell, nonce, phiên bản giao thức và binder sống trước khi chấp nhận. Đây là phương án nghiên cứu, chưa chứng minh endpoint bảo vệ được hoặc có kênh nonce bí mật; không xem nonce hay endpoint là bảo đảm đã đạt. Worker chỉ chấp nhận UID đầy đủ của bản cài AnyAuto trong user/profile đã chọn, kiểm tra `Binder.getCallingUid()` tại mỗi giao dịch nhạy cảm. Tra UID từ PackageManager trong đúng user/profile, xác minh package và chữ ký dự kiến, không hardcode appId hay chấp nhận cùng appId ở profile khác. Xác định user/profile của worker và phạm vi khởi chạy activity; nếu không xác thực hoặc hỗ trợ được profile hiện tại thì báo unsupported. Không dựa riêng vào tên package, PID hay nonce truyền lộ qua command line; xác định kênh chuyển nonce không lộ và kiểm thử race/replay trước khi chốt thiết kế. Không công bố endpoint Binder không bảo vệ. Quyền DUMP hoặc UID shell không phân biệt được mọi tiến trình shell khác; threat model phải thừa nhận shell đã được ủy quyền có đặc quyền rộng.

Worker sở hữu display, Surface bản sao và tài nguyên power; app sở hữu compositor và bản Surface của mình. Theo dõi death recipient cả hai chiều, đóng display, wake lock, input và surface khi client chết; tránh worker mồ côi và đồng thời hai worker. Tái tạo display sau binder death thay vì dùng display ID cũ. Sau cập nhật, tra lại UID đầy đủ, user/profile, chữ ký và đường dẫn APK; ngừng worker cũ và khởi tạo bản mới, handshake từ chối mismatch. Gỡ/cài lại có thể thay UID, không tái sử dụng danh tính cache. Không giả định `nohup` hoặc đóng ADB stream bảo đảm lifecycle.

## Reboot, kết nối và bảo mật

Reboot kết thúc worker. Khi app mở hoặc Android cho phép công việc nền, thử phục hồi theo cài đặt người dùng; BootReceiver và network callbacks chỉ best effort, không bảo đảm chạy sau force-stop hay mọi OEM. Pairing phía Android có thể tồn tại qua reboot; khóa riêng trong dữ liệu app có thể mất khi gỡ app/xóa dữ liệu. Forget và revoke làm mất tin cậy; không khẳng định gỡ app tự xóa entry phía hệ thống. Đổi mạng có thể cần người dùng cho phép lại.

Lưu private key trong vùng riêng, không export, backup hoặc log; đánh giá khả năng dùng Android Keystore với thư viện ADB và xử lý mất khóa. Không log pairing code, khóa, nonce hay lệnh chứa bí mật. Hiển thị cách thu hồi pairing và tắt tự phục hồi. Giới hạn command bootstrap và kiểm soát input IPC, không tạo API shell tùy ý cho app khác. Tránh TCP 5555 không mã hóa làm mặc định. Kiểm tra license và bảo trì thư viện ADB trước khi chọn; không coi tên API ví dụ trong tài liệu nghiên cứu là hợp đồng đã xác minh.

## PoC và kiểm thử chấp nhận

Các điểm sau chưa được chứng minh trong dự án và phải đạt trước khi cam kết triển khai:

1. Pair/self-connect trên cùng thiết bị: mDNS, nhập cổng thủ công, Wi-Fi/mạng tin cậy, khóa và TLS; kiểm tra behavior khi mạng đổi hoặc bị chặn.
2. `pm grant` và kiểm tra quyền trên từng phiên bản/OEM; thử `putInt`, quan sát daemon/port thực tế, từ chối bởi policy, reboot và tắt Developer options. Phân biệt setting ghi thành công với kết nối thực sự.
3. Bootstrap `app_process` UID 2000, truy cập APK, trao Binder xác thực và truyền Surface; kiểm thử giả mạo, replay, caller khác, app chết, worker chết, APK update và cleanup. Xác minh cách truyền nonce an toàn trước khi chọn cơ chế.
4. Tạo hai display, mở/đóng app, touch đa điểm, phím, keyboard, lock/sleep, power và Surface resize/replacement; đo độ trễ, rò rỉ và tương thích Android Auto.
5. Kiểm tra Android 11, 13, 14, 16 và các OEM mục tiêu; xác minh trên thiết bị thật. Thử reboot, force-stop, mất mạng, đổi mạng, revoke/Forget, xóa dữ liệu, gỡ/cài lại, pairing code sai/hết hạn và user từ chối. Kiểm tra phục hồi không lặp vô hạn và thông báo đúng nguyên nhân.
6. Kiểm tra discovery trả host ngoài loopback bị bỏ qua, cổng sai và không có listener loopback; thử opt-in, từ chối, tắt tự phục hồi, revoke thất bại/thành công và không tự cấp lại. Thử nhiều user/work profile, UID khác, update và reinstall; xác nhận READY bị chặn khi trusted display hoặc input fixture thất bại.

Không sửa code hoặc build theo tài liệu này trước khi các giả thuyết trọng yếu được đánh giá. Các phát biểu về hành vi OEM cần dẫn chứng thiết bị cụ thể, không suy diễn từ AOSP.
