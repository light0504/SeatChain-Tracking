# SeatChain Tracking

Backend GPS độc lập dùng **Spring Boot 3.5.0, Java 17, Maven và PostgreSQL**, cùng nền tảng với BE capstone. Dịch vụ nhận tọa độ từ FBus GPS, lưu hành trình, ghép vị trí vào đường đi và tính ETA. App GPS không cần đăng nhập; mã kết nối do tài xế lấy từ BE capstone.

## Yêu cầu

- JDK 17 và Maven 3.9+.
- Một database PostgreSQL riêng, ví dụ `fbus_tracking`. **Không dùng chung database/Flyway history của BE capstone.**
- BE capstone đã áp dụng V9 và cung cấp các API `/api/tracking/*`.

## Chạy local

1. Tạo database `fbus_tracking`.
2. Sao chép `.env.example` thành `.env`, điền thông tin PostgreSQL. File này được Spring đọc trực tiếp khi chạy từ thư mục dự án. Biến môi trường có ưu tiên cao hơn file.
3. Đặt `CAPSTONE_API_URL`, mặc định `http://localhost:8080/api`.
4. Đặt `TRACKING_INTERNAL_KEY` thành chuỗi ngẫu nhiên ít nhất 32 ký tự; dùng cùng giá trị ở BE capstone. Không đặt khóa này vào FE/app GPS.
5. Trong BE chính đặt `TRACKING_SERVICE_URL=http://localhost:8090`.
6. Chạy:

```powershell
mvn spring-boot:run
```

Dịch vụ mặc định chạy cổng **8090**, kiểm tra `GET /health`. Flyway tự tạo các bảng GPS bằng `V1__Tracking_schema.sql`. Đây là V1 của database tracking riêng, độc lập với V9 quản lý quyền GPS trong BE chính.

## Build và chạy JAR

```powershell
mvn clean verify
java -jar target/seatchain-tracking-1.0.0.jar
```

Dockerfile dùng JDK/JRE 17. Khi deploy, cấp các biến trong `.env.example`; địa chỉ capstone phải truy cập được từ container tracking. Database PostgreSQL phải được lưu bền vững bên ngoài container ứng dụng. Không còn phụ thuộc Node.js hoặc SQLite.

## API giữ nguyên cho FE và BE chính

- `POST /v1/points`: app GPS gửi header `X-Tracking-Token`, body `{points:[{id,latitude,longitude,accuracy,timestamp}]}`.
- `GET /v1/live`: danh sách vị trí, không gửi lại polyline.
- `GET /v1/trips/{tripId}`: vị trí và ETA một chuyến.
- `GET /v1/trips/{tripId}/path`: kèm đường đi đã chụp cho phiên.
- `GET/PUT /v1/routes/{routeId}`: cấu hình đường đi.

Các API đọc/cấu hình `/v1/*` dùng `X-Internal-Key`, chỉ BE chính gọi. `/v1/points` dùng token GPS riêng; tracking xác thực với capstone cho mỗi lô. Response giữ nguyên JSON thô để BE chính và các app hiện tại tiếp tục sử dụng. Không thêm lớp `statusCode/message/data` ở tracking. Không có dữ liệu trả về thì response là JSON `null`.

Mỗi lần gửi tối đa 100 mẫu và 512 KB; giới hạn 30 lần/phút/token/instance. Timestamp dùng epoch milliseconds, không cũ quá 24 giờ hoặc tương lai quá 30 giây. Dữ liệu trùng `(sessionId,id)` chỉ lưu một lần. Các lô cùng phiên được khóa và xử lý trong transaction; gửi đồng thời không làm ghi đè vị trí mới bằng mẫu cũ. Lưu điểm mới bằng JDBC batch để giảm round trip database.

## ETA và cấu hình đường đi

Cấu hình: `{points:[[lat,lon],...],stops:[{stopId,pointIndex,dwellSeconds}],defaultSpeedKph:25}`. `pointIndex` bắt đầu từ 0. Hai bến đầu/cuối phải khớp hai đầu polyline; điểm dừng theo đúng thứ tự tuyến do BE chính kiểm tra.

Phiên chụp đường đi khi lần đầu có cấu hình hợp lệ. Sửa cấu hình không thay đường đi của phiên đang chạy. Chưa cấu hình vẫn nhận vị trí nhưng không tạo ETA giả.

- Ghép tọa độ vào đường đi trong bán kính 150 m.
- Dùng vận tốc suy ra từ quãng đường trên tuyến trong cửa sổ 120 giây; chưa đủ mẫu thì dùng vận tốc dự phòng.
- ETA tính theo quãng đường còn lại và thời gian dừng bến, bỏ qua bến đã rời.
- Mẫu cũ, tọa độ nhảy bất thường hoặc độ chính xác kém không thay vị trí mới nhất.
- Không hiển thị ETA khi lệch tuyến hoặc mất tín hiệu quá 90 giây.
- Chưa dùng dữ liệu giao thông công cộng.

## Lưu trữ và vận hành

PostgreSQL riêng có các bảng `tracking_routes`, `tracking_snapshots`, `tracking_points`, `tracking_guards`. BE capstone vẫn chỉ giữ phiên/quyền truy cập, không giữ tọa độ liên tục. Mẫu GPS và snapshot được dọn sau 7 ngày, cấu hình `GPS_RETENTION_DAYS` từ 1 đến 90; cấu hình tuyến được giữ lại.

Khi deploy dùng HTTPS, không ghi mã kích hoạt/token vào log. App GPS chỉ cần URL BE chính và URL tracking; FE hiện tại không phải đổi payload/API khi chuyển từ bản Node sang Spring Boot. Chưa có dữ liệu SQLite trong thư mục dự án lúc chuyển đổi; dịch vụ mới không tự nhập database SQLite bên ngoài.

## Kiểm thử

`mvn test` chạy H2 ở chế độ PostgreSQL, database tạm độc lập và không đọc `.env`. Bao gồm hình học, ETA, Flyway, API JSON, xác thực capstone, đồng thời, chống trùng, rollback, giới hạn dữ liệu/tần suất và dọn dữ liệu. Không thay thế kiểm thử chạy nền trên điện thoại thật hoặc kiểm thử tải production.

## Swagger

Mở `/swagger-ui/index.html`, OpenAPI JSON tại `/v3/api-docs`. Tài liệu không yêu cầu đăng nhập; dữ liệu GPS vẫn kiểm tra quyền như trước. Nút **Authorize** có hai loại khóa: `gpsToken` gửi qua `X-Tracking-Token` và `internalKey` gửi qua `X-Internal-Key`. Không dùng JWT đăng nhập thay cho token GPS.
