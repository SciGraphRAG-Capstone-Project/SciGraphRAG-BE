# Tích hợp SciGraphRAG đầy đủ vào BE

Nhánh `feature/scigraph-full-kg-retrieval` dùng mã nghiên cứu ở commit
`543dd2c68ec3a7bfc6a16ab263366b2db9f39b58` cho hai luồng K0–K8 và Q0–Q9.
Chỉ K1 đổi nguồn thành văn bản PDF đã parse và kiểm tra theo Project/Paper/build.
Core tiếp tục giữ quyền truy cập, lịch sử build, trạng thái active và API hiện tại.

## Luồng build

1. Core tạo manifest bất biến và worker kiểm tra checksum, lineage của PDF và parse artifact.
2. `pdf_sources` chuyển `referenceText` thành `Source`; từ K2, mã SciGraphRAG gốc tách câu,
   chunk semantic, chạy prompt NER/OpenIE, merge tên, tạo `predicate_key` bằng spaCy 3.7.5 và
   `en_core_web_sm` 3.7.1, tạo bốn họ vector và xác minh K8 V01–V14.
3. K8 artifact đầy đủ được đóng gói vào object storage theo Project/build. Một bản chiếu ra
   Neo4j sản phẩm giữ các API graph, evidence và citation cũ; `SYNONYM_OF` cũng được chiếu.

## Luồng truy vấn

`GRAPH` QA của build V3 lấy đúng K8 artifact đã xác minh, chạy Q0/Q1 và `OnlinePipeline`
gốc với variant mặc định `sg_triple`, đầy đủ bốn kiểu plan, Q4–Q7, Q8 và khả năng Q8b.
Backend vector là `memory`, vốn là backend hợp lệ của mã nghiên cứu. Adapter cuối cùng đổi
research claim/evidence ID sang UUID của build, Paper ID và cấu trúc citation hiện tại.
`PROJECT` QA vẫn trả lời từ thư viện Paper của sản phẩm. Graph query, hidden path, curation
và finding validity vẫn chạy trên bản chiếu Neo4j của sản phẩm.

## Cấu hình triển khai

Các build mới dùng `CORE_GRAPH_PIPELINE_CONFIG_ID=scigraph-v3-full-...` và pin Core như mẫu
trong `.env.example`: Ollama `qwen3.5:9b`, BGE base en v1.5 đúng revision, 768 chiều,
cosine/normalize. `AI_SCIGRAPH_OLLAMA_URL` phải trỏ được tới Ollama từ hai container AI.
`AI_PROCESS_*` là model hosted riêng cho PDF processing và `PROJECT` QA. Docker image cài
spaCy vào môi trường Python riêng vì Docling VLM cần NumPy 2 còn spaCy 3.7.5 cần NumPy 1.
Model BGE tải qua `sentence-transformers` khi khởi chạy lần đầu; môi trường phải có cache
model hoặc quyền tải model đã pin.

## Đã kiểm tra

- BE unit tests: 146/146; test khép kín PDF → K8 → Q0–Q9 với model giả và citation Paper.
- Test end-to-end của repo nghiên cứu, chạy trên package đã đưa vào BE: 27/27.
- Ruff check/format và `docker compose config --quiet` đạt.

## Còn khác biệt hoặc chưa xác minh

- K1 nhận text từ Docling PDF thay cho trang benchmark. Normalize K1 có thể đổi offset khi
  text có CRLF, ký tự Unicode tổ hợp hoặc khoảng trắng đầu/cuối; page/offset citation cần
  kiểm tra với PDF thực chứa các trường hợp này.
- Q0–Q9 dùng vector backend `memory`; kết quả thuật toán giống tùy chọn chính thức của repo,
  nhưng chưa kiểm tra hiệu năng với Project lớn và chưa dùng Neo4j ANN nghiên cứu.
- Khi Q8 trả lời nhưng chỉ có seed passage, không có Claim có thể gắn citation API, adapter
  trả `INSUFFICIENT_EVIDENCE`; đây là ràng buộc API sản phẩm.
- Q8b có trong mã gốc nhưng mặc định tắt theo cấu hình nghiên cứu. Muốn bật phải pin một
  phiên bản cấu hình online mới.
- Chưa chạy Docker, Neo4j, Ollama/Qwen, BGE và PDF thật trong môi trường này vì Docker daemon
  không hoạt động và chưa có xác nhận về các model. Do đó chưa xác nhận khả năng tải model,
  spaCy image và độ chính xác trên dữ liệu thực nghiệm.
- Các API graph query/hidden path/curation không thuộc Q0–Q9 nghiên cứu; chúng vẫn dùng
  Neo4j sản phẩm và có thể cần mở rộng riêng nếu muốn đồng nhất mọi endpoint.

## Chạy lại kiểm tra

```powershell
cd ai-service
uv sync --locked --all-groups
uv run ruff format --check .
uv run ruff check .
uv run python -m mypy src
uv run python -m pytest -q -m 'not integration and not slow and not external' --no-cov
```

Khi Docker và các model đã sẵn sàng, chạy `docker compose up --build`, tạo Project và tải
PDF thật, đợi xử lý Paper xong, tạo build V3, kiểm tra quality summary, hỏi lần lượt câu
LINEAR, VERIFY, PARALLEL_COMPARE và CONVERGING; đối chiếu `citations` với Paper gốc.
