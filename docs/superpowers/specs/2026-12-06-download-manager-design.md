# Download manager (kiểu IDM) — thiết kế bản v1

Ngày: 2026-12-06. Trạng thái: **đã duyệt** (2026-12-06, gồm sparse file và lưu credential dạng thường trong v1). Tên project tạm: `downloader` (đổi tên dễ, chưa có code).

## 1. Mục đích

Một app Windows quản lý download giống IDM nhưng gọn: dán link, bấm tải. Tải song song nhiều kết nối khi server cho phép, file được cấp phát sẵn (không tải thành nhiều mảnh rồi nối), crash giữa chừng thì mở lại tải tiếp được. Giao diện Compose (JWM, không phải AWT), biên dịch ra exe native bằng GraalVM. Dự án này đồng thời chứng minh Compose + GraalVM dùng được cho app thật.

Người dùng: một người dùng cá nhân (chính chủ dự án), cần tải file từ link thường hoặc link cần xác thực.

## 2. Mục tiêu / không phải mục tiêu

**Mục tiêu v1**
- Thêm link, tải về thư mục chọn trước, có tên file tự suy ra.
- Tùy chọn nâng cao khi thêm: xác thực (Basic / Bearer / header tùy ý), cookie, số kết nối (mặc định 4).
- Chia đoạn song song khi server hỗ trợ `Range`; file cấp phát sẵn, mỗi đoạn ghi thẳng vào đúng vị trí.
- Lưu meta để resume sau crash / tắt app / mất mạng.
- Pause, resume, hủy, xóa khỏi danh sách; hiển thị tiến độ, tốc độ, ETA.
- Chạy được cả trên JVM (để dev, test) và trong exe native.

**Không phải mục tiêu v1** (để dành): tích hợp trình duyệt, lịch tải, tải hàng loạt/hàng đợi, video/stream (HLS/DASH), proxy, giới hạn tốc độ, kiểm tra checksum, tự chia lại đoạn khi đoạn khác xong sớm, mã hóa credential lưu trên đĩa, cập nhật tự động.

**Anti-goal**: một download báo "Hoàn thành" nhưng file sai/thiếu byte. Chậm hơn một chút còn hơn hỏng file.

## 3. Ràng buộc

- GraalVM Liberica NIK 22.3.5 (JDK 17), MSVC VS2019, Windows SDK 10.0.18362.0 (xem `build-native.bat` của `compose-graal-hello`). Build native ~2,5 phút, tốn ~5 GB RAM.
- Phiên bản bị ghim vì native: Kotlin 1.8.10, Compose 1.3.1, graalvm buildtools 0.9.20, JWM 0.4.13. Coroutines giữ ở 1.6.4.
- Native-image chỉ lộ thiếu cấu hình reflection/JNI/resource ở **lúc chạy**, không lúc build. Phải chạy bằng agent (`-Pagent run` rồi `metaDataCopy`) khi thêm tính năng.
- Cần đủ 9 DLL cạnh exe (awt, java, jvm bắt buộc; còn lại giữ cho an toàn).
- JWM không có hộp thoại chọn file/thư mục của AWT.

## 4. Các hướng đã cân nhắc

| Chủ đề | Lựa chọn | Đánh đổi | Chọn |
|---|---|---|---|
| HTTP client | **Ktor client + engine Java** | Coroutine-native, đã chạy trong exe native (spike); cần 1 dòng reflect-config tay cho `DefaultPool` | ✔ |
| | `java.net.http.HttpClient` trực tiếp | Ít phụ thuộc, nhưng phải tự bọc sang coroutine/stream | |
| | OkHttp / Apache HttpClient | Nhiều reflection, rủi ro native cao hơn | |
| Lưu meta | **File JSON mỗi download** | Đọc được bằng mắt, hợp lưu tiến độ, không dính JNI | ✔ |
| | SQLite | Mạnh cho truy vấn, nhưng JDBC/JNI khó với native, thừa cho v1 | |
| Cấp phát file | **Sparse file** (`StandardOpenOption.SPARSE`) + kiểm tra dung lượng trống trước | Không bị NTFS đứng khi ghi đoạn xa; không giữ chỗ đĩa | ✔ (cần bạn xác nhận) |
| | `setLength` thường | Giữ chỗ thật, nhưng lần ghi đầu vào đoạn xa bị zero-fill: đo được 0,25–0,8 s ở 100 MB (tỉ lệ ~12 ms/MB, file lớn có thể đứng hàng chục giây) | |
| | Tải mảnh rồi nối | Bị loại ngay từ đầu (IDM làm vậy, ta không) | |
| Chia đoạn | **N đoạn tĩnh, mỗi đoạn một coroutine** | Đơn giản, resume dễ; đoạn xong sớm thì kết nối nhàn rỗi | ✔ |
| | Chia động (cắt đoạn lớn nhất khi có kết nối rảnh) | Nhanh hơn, phức tạp hơn nhiều | để v2 |
| Cấu trúc code | **Hai module Gradle: `engine` (Kotlin thuần) + `app` (Compose/JWM/native)** | Test JVM nhanh, không kéo Compose | ✔ |
| | Một module, tách bằng package | Ít rủi ro native hơn, ranh giới lỏng hơn | phương án dự phòng |

## 5. Thiết kế

### 5.1 Quy trình một download
1. **Probe**: gửi `GET` với `Range: bytes=0-0`. `206` + `Content-Range: bytes 0-0/TOTAL` → hỗ trợ Range và biết tổng dung lượng (đáng tin hơn `Accept-Ranges` của HEAD). `200` → không Range: đóng body ngay, tải một luồng, **không resume**. Không có độ dài → tải một luồng, không resume. Ghi lại `ETag`, `Last-Modified`, tên file từ `Content-Disposition`, URL cuối sau redirect.
2. **Chuẩn bị file**: kiểm tra dung lượng trống ≥ TOTAL (không đủ → báo lỗi rõ ràng, chưa tạo file). Tạo file sparse đúng TOTAL byte, mở **một** `FileChannel`, mọi đoạn dùng chung và ghi bằng `write(buf, pos)`.
3. **Chia đoạn**: `min(N, ceil(TOTAL / 2 MiB))` đoạn bằng nhau (file nhỏ → ít kết nối hơn, tối thiểu 1). Mỗi đoạn có `start`, `end`, `pos` (byte kế tiếp cần ghi).
4. **Tải**: mỗi đoạn một coroutine trên `Dispatchers.IO`, gửi `Range: bytes=pos-end`. Ép **HTTP/1.1** cho các request tải (HTTP/2 có thể gộp mọi đoạn vào một kết nối, spike chưa kiểm chứng). Kiểm tra `206` và `Content-Range` khớp đoạn đã xin.
5. **Checkpoint meta** mỗi ~2 giây và khi pause/xong/lỗi: `fc.force(false)` **trước**, rồi ghi meta (file tạm + rename atomic). Nhờ đó meta không bao giờ "đi trước" dữ liệu; tệ nhất là tải lại vài giây đã tải.
6. **Hoàn tất**: mọi đoạn xong → `force`, đóng channel, kiểm tra tất cả `pos == end + 1` và kích thước file == TOTAL, rồi mới chuyển sang `Completed`.
7. **Lỗi mạng giữa chừng**: thử lại từng đoạn với backoff (tối đa vài lần), tiếp tục từ `pos`. `401/403/404/410` và lỗi đĩa (đầy, mất quyền) → `Failed` kèm lý do, giữ meta để người dùng sửa auth rồi resume.

### 5.2 Resume sau crash / mở lại app
- Khi khởi động đọc toàn bộ meta; download chưa xong hiện là **Paused** (không tự chạy).
- Khi resume: gửi các request Range kèm `If-Range: <ETag>` (nếu không có ETag thì `Last-Modified`). Server trả `200` (file đã đổi) → **cảnh báo và bắt đầu lại từ đầu**, không vá bừa. Kiểm tra file đích còn tồn tại và đúng kích thước; thiếu/sai → tải lại.
- Meta hỏng/không đọc được → bỏ qua file đó và ghi log, không làm app hỏng.

### 5.3 Meta (một file JSON mỗi download)
Thư mục dữ liệu: `%APPDATA%\<tên app>\downloads\<id>.json`. Nội dung (xác thực bằng `schemaVersion` để đổi định dạng sau này):
`id, schemaVersion, url, finalUrl, fileName, destPath, totalSize, etag, lastModified, rangeSupported, connections, chunks[{start,end,pos}], state, error, createdAt, completedAt, request{auth{type,...}, headers{}, cookie}`.
Dùng `kotlinx.serialization` (không dùng reflection, hợp native; phiên bản đã tương thích Kotlin 1.8.10, builder xác minh khi lập kế hoạch).

**Giới hạn đã biết:** credential (token, mật khẩu, cookie) phải lưu để resume được, v1 lưu **dạng thường** trong meta dưới profile người dùng. Mã hóa (DPAPI) để v2. Không đưa credential vào log.

### 5.4 Xác thực, cookie, redirect
- Basic → `Authorization: Basic …`; Bearer → `Authorization: Bearer …`; header tùy ý (tên: giá trị); cookie dán nguyên chuỗi `a=b; c=d` → header `Cookie`.
- Redirect được theo; **không gửi `Authorization`/`Cookie` sang host khác** sau redirect (rò rỉ credential). Phải có test.
- Tên file: `Content-Disposition` trước, rồi đoạn cuối của URL; làm sạch ký tự cấm và tên dành riêng của Windows (`CON`, `NUL`…); trùng tên thì thêm ` (1)`.

### 5.5 Mô hình trong engine
`DownloadManager` (danh sách, nạp/ghi meta, scope) → `DownloadTask` (vòng đời một download, phơi ra `StateFlow<DownloadState>`) → `SegmentWorker` (một đoạn) + `Probe`, `FileAllocator`, `MetaStore`. Engine không biết gì về Compose; UI chỉ quan sát `StateFlow` và gọi `add/pause/resume/cancel/remove`.

### 5.6 Giao diện (tối giản)
Một cửa sổ: danh sách download (tên, thanh tiến độ, đã tải/tổng, tốc độ, ETA, trạng thái, nút Pause/Resume/Cancel/Xóa/Mở thư mục) và nút **Thêm**. Hộp thoại Thêm: ô URL, ô thư mục lưu (text, mặc định thư mục Downloads của user, vì JWM không có hộp chọn thư mục), phần **Nâng cao** gập lại: kiểu xác thực, header tùy ý, cookie, số kết nối.

### 5.7 Native
- Cấu hình tay `io.ktor.utils.io.pool.DefaultPool` (field `top`) đặt tại `src/main/resources/META-INF/native-image/manual/reflect-config.json` (tách riêng để `metaDataCopy` không ghi đè).
- Chạy agent mỗi khi thêm tính năng chạm tới reflection/resource (JSON, file, network).
- Giữ nguyên `build-native.bat` và 9 DLL.

## 6. Kiểm thử

**Phần lớn chạy trên JVM** (không cần build native), engine là module thuần để test nhanh:
- Server giả dùng `com.sun.net.httpserver.HttpServer` của JDK (không thêm phụ thuộc), tự cài Range, ETag, đếm kết nối, cắt kết nối giữa chừng, bắt header nhận được.
- Ca cần có: tải song song đúng hash; server không Range → một luồng; resume sau "crash" (hủy engine không flush, nạp lại meta, tải tiếp, hash đúng); `ETag` đổi → tải lại từ đầu; ngắt kết nối giữa đoạn → thử lại; Basic/Bearer/header/cookie tới được server; auth **không** sang host khác khi redirect; `401`/`404` → `Failed`; dung lượng trống không đủ; tên file (Content-Disposition, ký tự cấm, trùng tên); meta hỏng bị bỏ qua.
- Test UI không bắt buộc ở v1.

**Native smoke test (nhỏ)**: exe mở được cửa sổ, và một tham số ẩn `--download <url> --out <path>` chạy engine không giao diện, tải xong, hash khớp với server giả. Chạy khi cần (build ~2,5 phút), không chạy mỗi lần sửa code.

## 7. Rủi ro cần kiểm tra sớm (việc đầu của kế hoạch)
1. **Nhập liệu trong JWM**: gõ, dán (clipboard), tiếng Việt/IME vào ô URL chưa được kiểm chứng; nếu không dùng được phải tìm cách khác (vd. nhận URL qua tham số dòng lệnh, hoặc sửa glue code).
2. **Sparse file trong exe native**: mới thử trên JVM.
3. **Cấu trúc hai module** với plugin native-image; nếu vướng thì lùi về một module.
4. **HTTP/2**: chưa có server h2 thật để thử; v1 ép HTTP/1.1 nên không ảnh hưởng.

## 8. Để người dựng tự quyết
Chi tiết giao diện (bố cục, màu), tần suất cập nhật tiến độ trên UI, giá trị backoff/số lần thử lại, kích thước buffer, định dạng hiển thị tốc độ/ETA, tên chính thức của app.

## 9. Các quyết định do Claude tự đưa ra (cần bạn xem lại)
Probe bằng `GET Range: 0-0` thay HEAD; ép HTTP/1.1; đoạn tối thiểu 2 MiB; checkpoint 2 s kèm `force`; `If-Range` khi resume; lưu credential dạng thường trong v1; `kotlinx.serialization`; hai module Gradle; thư mục lưu nhập bằng text; vị trí project `D:\project_dev\alt_idm\downloader`; sparse thay vì giữ chỗ đĩa.
