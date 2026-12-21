# SeatChain Tracking

Backend GPS độc lập dùng **Spring Boot 3.5.0, Java 17, Maven và PostgreSQL**, cùng nền tảng với BE capstone. Dịch vụ nhận tọa độ từ FBus GPS, lưu hành trình, ghép vị trí vào đường đi và tính ETA. App GPS không cần đăng nhập; mã kết nối do tài xế lấy từ BE capstone.

## Yêu cầu

- JDK 17 và Maven 3.9+.
- Một database PostgreSQL riêng, ví dụ `fbus_tracking`. **Không dùng chung database/Flyway history của BE capstone.**
- BE capstone đã áp dụng V10 và cung cấp các API `/api/tracking/*`.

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

Cấu hình: `{points:[[lat,lon],...],stops:[{stopId,pointIndex}],defaultSpeedKph:25}`. `pointIndex` bắt đầu từ 0. Hai bến đầu/cuối phải khớp hai đầu polyline; điểm dừng theo đúng thứ tự tuyến do BE chính kiểm tra.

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

## Hoàn thiện GPS

- V2 tách polyline cố định sang `route_body`, không ghi lại đường đi trong payload vị trí mỗi lần cập nhật. Snapshot cũ được nâng cấp khi ghi tiếp.
- V3 lưu tổng hợp theo chuyến trong `tracking_trip_metrics`; dọn tọa độ sau `GPS_RETENTION_DAYS` không xóa tổng quãng đường/lượt GPS.
- V4 nhận dữ liệu cũ còn trong thời hạn lưu để bổ sung tổng hợp; chạy lại không nhân đôi số liệu.
- `GET /v1/journeys?from=YYYY-MM-DD&to=YYYY-MM-DD&page=0`: lịch sử theo ngày bắt đầu ghi nhận, tối đa khoảng 31 ngày, cố định 10 mục/trang.
- `GET /v1/trips/{id}/history`: tổng hợp, đường đi và vệt GPS đã lấy mẫu; tối đa 2.000 điểm trả về. Các khoảng ngắt tín hiệu được tách đoạn, không vẽ đường giả nối qua khoảng trống. Hai API đều dùng khóa nội bộ.
- Giữ tiến độ ghép tuyến qua lần lệch tuyến; loại bước nhảy trên đường không phù hợp thời gian. Mất tín hiệu trên 90 giây làm mới cửa sổ vận tốc và đánh dấu hành trình thiếu dữ liệu.
- `speedKph` là vận tốc suy từ mẫu, xe đứng yên trả 0; vận tốc dự phòng chỉ dùng cho ETA và được ghi trong `basis`.
- Số km là ước tính từ phần đường GPS đã ghi, không tự lấp dữ liệu bị mất. Đổi thiết bị giữa chuyến có thể để lại khoảng chưa ghi; UI đánh dấu thiếu GPS.
- Kiểm thử HTTP cục bộ kiểm tra cấu hình tuyến → gửi tọa độ → ETA → gửi lại → lịch sử → chuyến kết thúc, không dùng database hoặc tọa độ production.

Triển khai BE chính với V10 trước, rồi tracking để Flyway áp dụng V2–V4, cuối cùng web và các app. Không sửa V1 đã triển khai. Kiểm tra thực địa sau build trên Android/iOS vẫn cần thiết; kiểm thử Java và đóng gói JS không chứng minh hệ điều hành sẽ duy trì GPS khi bị buộc dừng ứng dụng.

### Gửi bù khi đóng chuyến

Tracking xác thực qua `/api/tracking/upload-session`. Nếu capstone cũ chưa có API này, fallback `/api/tracking/session` chỉ hỗ trợ phiên còn hoạt động. BE chính V10 lưu thời điểm đóng chuyến/ngắt phiên. Mẫu ghi trước hoặc đúng mốc đó có thể gửi bù bằng token hiện tại còn hạn; mẫu sau mốc được ACK để dọn hàng đợi nhưng không lưu. Token bị thay bằng thiết bị khác vẫn bị từ chối. Không khôi phục vị trí live của chuyến đã kết thúc.

## Trạng thái vận hành và ETA

Xe chỉ được coi là đang di chuyển khi `inTransit` từ BE chính là `true`, sau thao tác di chuyển của tài xế. Khi dừng tại bến, không trả ETA đến các bến tiếp theo vì chưa biết thời điểm rời bến. Khi tài xế khởi hành, ETA chỉ tính quãng đường còn lại/vận tốc; không cộng thời gian dừng dự kiến. Các giá trị `dwellSeconds` trong JSON cũ được bỏ qua, không cần đổi schema hoặc sửa migration đã triển khai.

BE chính có thể gửi trạng thái hiện tại qua `POST /v1/live` (danh sách `tripId`, `sessionId`, `currentStopPosition`, `inTransit`) hoặc hai tham số `inTransit` và `currentStopPosition` trên GET `/v1/trips/{id}` và `/path`. Các API này vẫn cần khóa nội bộ; không chờ mẫu GPS mới và không ghi đè snapshot đã lưu. Tải lên GPS không tự chuyển trạng thái vận hành. Cập nhật tracking trước, rồi BE chính và FE; payload tuyến cũ vẫn được chấp nhận.
