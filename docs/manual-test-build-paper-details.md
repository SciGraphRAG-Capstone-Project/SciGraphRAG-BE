# Kiểm thử thủ công: Paper của từng lần build

## 1. Xem giao diện bằng mock (chỉ khi chạy `npm run dev:mock`)

Kịch bản này chỉ dùng khi cần test giao diện độc lập. Khi chạy `npm run dev`, FE kết nối Gateway thật tại `http://localhost:8080` và không dùng mock.

1. Đăng nhập `owner@demo.scigraph.test` / `Research123!`.
2. Vào Project **Connected literature** → **Graph builds** → **Build 1**.
3. Ở bảng **Papers used for this build**, xác nhận có đúng hai Paper, tiêu đề, tác giả và năm.
4. Mở từng hàng để xem source version, SHA-256 và processing run/configuration.
5. Chọn một Paper khác và tạo build mới. Mở trang build mới để xác nhận danh sách Paper khớp lựa chọn.

Mock chỉ kiểm tra giao diện và luồng tương tác. Dữ liệu này là giả và có thể đặt lại khi tải lại trang.

## 2. Chuẩn bị kiểm thử với BE thật

1. Khởi động Docker Desktop. Tại `D:\capstone\BE\SciGraphRAG-BE`, tạo `.env` riêng từ
   `.env.example`; điền credential thực và cấu hình S3/model. Không commit `.env`.
2. Với pipeline `scigraph-v3-full-*` dùng model OpenAI hiện tại, kiểm tra Core và AI Worker
   pin cùng model, revision, chiều embedding và giới hạn output token. Không cần Ollama/BGE.
3. Chạy `docker compose up --build -d` và `docker compose ps`. Chỉ tiếp tục khi Postgres,
   RabbitMQ, Neo4j, Core, Gateway, AI API và AI Worker đều healthy.
4. Tại `D:\capstone\FE\SciGraphRAG-FE`, dừng FE mock; tạo `.env.local` với
   `VITE_API_BASE_URL=http://localhost:8080`, rồi chạy `npm run dev`.
5. Xác nhận `http://localhost:5173` và Gateway `http://localhost:8080` đáp ứng.

## 3. Ca kiểm thử chính

1. Đăng nhập tài khoản OWNER trong một Project ACTIVE. Trước khi build, tài khoản admin phải
   publish ít nhất một ontology release cho research domain của Project. Nếu API trả 409
   `DOMAIN_INACTIVE`, kiểm tra release còn ở trạng thái DRAFT trong trang quản trị Domain ontology.
2. Tải hai PDF khác nhau A, B. Đợi cả hai Paper đạt READY hoặc PARTIAL có parse/chunk artifact.
   Ghi lại tiêu đề, tác giả, năm, DOI nếu có và SHA-256 của PDF.
3. Vào Graph builds, chọn A và B, tạo Full Build. Ghi lại build number và build ID.
4. Mở trang build ngay khi QUEUED/RUNNING. Bảng Paper phải có đúng A và B; mở hàng để đối
   chiếu source ID, SHA-256, processing run/configuration. Tải lại trang, các dữ liệu vẫn còn.
5. Đợi build ACTIVE hoặc FAILED. Kiểm tra stage history, quality summary và bảng Paper vẫn
   hiển thị. Nếu FAILED, build cũ đang active không bị thay thế.
6. Gọi `GET /api/v1/projects/{projectId}/graph-builds/{buildId}` qua Gateway bằng phiên đăng
   nhập. `paperIds` và `papers[].paperId` phải khớp; `papers[].sourceSha256` phải khớp PDF đã
   dùng. Danh sách không được lẫn Paper từ Project khác.
7. Thêm PDF C, tạo rebuild từ A và C. Mở chi tiết cả hai build: build đầu vẫn là A+B; build sau
   là A+C. Kiểm tra build number, trạng thái ACTIVE/SUPERSEDED và thời điểm hoàn thành riêng.
8. Unlink Paper B khỏi Library rồi mở lại build đầu. Build vẫn ghi nhận B và phiên bản nguồn
   lịch sử. Thông tin thư mục hiện có của B có thể không còn; UI phải hiển thị giá trị dự phòng
   thay vì biến mất hoặc lỗi trang.
9. Đăng nhập thành viên có PROJECT_VIEW + GRAPH_VIEW: xem được chi tiết build nhưng không có
   nút tạo/activate. Thành viên không có GRAPH_VIEW phải bị từ chối. Thử build ID của Project
   khác: không được trả thông tin Paper.

## 4. Tiêu chí đạt

- Paper của mỗi build đúng với lựa chọn lúc tạo build; nguồn PDF và processing version không
  đổi sau refresh, rebuild hoặc unlink.
- Danh sách build vẫn phân trang; chi tiết build không cần gọi một API Paper cho từng hàng.
- API giữ kiểm tra quyền và phạm vi Project; FE không hiển thị Paper của build khác.
- Không coi mock là bằng chứng build KG thực: ca kiểm thử BE thật chỉ đạt khi worker xử lý PDF,
  build hoàn tất và API Gateway phản hồi như trên.
