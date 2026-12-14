# Kiểm thử thủ công pipeline SciGraphRAG V3 với model hiện tại

## Chuẩn bị

1. Trong `D:\capstone\BE\SciGraphRAG-BE`, kiểm tra `.env` có `CORE_GRAPH_PIPELINE_CONFIG_ID=scigraph-v3-full-openai-gpt54mini-te3small-2026-12`, cùng model/revision LLM và embedding ở Core và AI worker. Giữ khóa API trong `.env`, không đưa vào Git.
2. Chạy `docker compose up -d` và `docker compose ps`. Chờ PostgreSQL, RabbitMQ, Neo4j, Core, Gateway và AI API healthy; AI worker phải running.
3. Trong `D:\capstone\FE\SciGraphRAG-FE`, chạy `npm run dev` với `VITE_API_BASE_URL=http://localhost:8080`. Mở `http://localhost:5173`. Lệnh `npm run dev` dùng API thật; chỉ `npm run dev:mock` mới dùng dữ liệu giả.
4. Đăng nhập bằng tài khoản OWNER của project. Project phải ACTIVE, domain ontology phải có release đã publish, và hai paper PDF phải READY với parse/chunk artifact.

## Build và thông tin paper

1. Vào **Graph builds**, chọn hai paper rồi bấm **Start Full Build**. Ghi build ID. Khi thử lại sau một build ACTIVE, dùng REBUILD theo lựa chọn của giao diện.
2. Mở **Build details** ngay khi QUEUED/RUNNING. Bảng **Papers used for this build** phải có đúng hai paper. Mở từng hàng để xem paper ID, source ID, SHA-256, processing run/config và đường dẫn artifact. Refresh trang: danh sách và phiên bản nguồn vẫn giữ nguyên.
3. Theo dõi các trạng thái QUEUED → RUNNING → VALIDATING → ACTIVE. Nếu FAILED, xem job/stage history; build ACTIVE trước đó không bị thay thế. Không coi một build FAILED là bằng chứng pipeline đã chạy xong.
4. Khi ACTIVE, xem quality summary và graph: có entity, claim, evidence, vector embedding và cạnh `predicate_key`. Với build thực `159805cd-6853-4ce9-a6dc-168b3a6150cb`, dữ liệu kiểm thử gồm 1.371 entity, 1.958 claim và 511 chunk từ hai paper.
5. Mở **Graph explorer**. Overview phải tải tiếp các trang API để hiển thị quá 500 node nếu graph có nhiều hơn 500; thử search `PopQA`, mở neighborhood và evidence của một entity/claim. Giới hạn 500 là kích thước một request API, không phải giới hạn toàn graph trên UI.

## Truy vấn Q0–Q9

1. Vào **Research workspace**, tạo chat mới trên build ACTIVE, chọn chế độ **GRAPH**.
2. Gửi từng câu hỏi bên dưới. Mở DevTools → Network → response của yêu cầu QA để xem `retrievalSummary.planType`, `outcome`, `citations` và `evidencePaths`. Câu trả lời `ANSWERED` phải có citation thuộc paper trong build; nếu graph không đủ bằng chứng, `INSUFFICIENT_EVIDENCE` là kết quả hợp lệ.

| Kiểu plan cần kiểm tra | Câu hỏi mẫu trên build thực | Kết quả đã quan sát |
| --- | --- | --- |
| LINEAR | What is PopQA used to evaluate in retrieval-augmented generation research? | `ANSWERED`, 5 citations |
| VERIFY | Is PopQA used to evaluate factual question answering accuracy? | `INSUFFICIENT_EVIDENCE` |
| PARALLEL_COMPARE | Which benchmark has more questions, PopQA or PubHealth? | `INSUFFICIENT_EVIDENCE` |
| CONVERGING | Which method is used by both Self-RAG and CRAG? | `ANSWERED`, 5 citations |

3. Với một câu `ANSWERED`, mở citation/evidence để kiểm tra paper ID, offset nguồn và claim. Thử thêm câu không có trong hai PDF: hệ thống phải báo thiếu bằng chứng, không tạo citation giả.
4. Tạo REBUILD từ tập paper khác; chat cũ phải gắn build cũ và chỉ đọc. Fork chat sang build ACTIVE rồi hỏi lại, kiểm tra câu trả lời gắn build mới.
5. Thử chế độ **PROJECT** riêng: đây là luồng hỏi đáp theo context project, không phải phép thử Q0–Q9 của graph.

## Phân quyền và lịch sử

1. Đăng nhập thành viên chỉ có quyền xem: có thể xem Build details và graph theo quyền nhưng không thể Start Full Build/activate. Thành viên không có quyền graph phải bị từ chối.
2. Thử URL build ID của project khác: API không được lộ danh sách paper hoặc evidence.
3. Unlink một paper khỏi thư viện rồi mở lại build cũ: source snapshot và paper ID lịch sử vẫn còn; metadata hiện tại có thể thay đổi nên UI phải hiển thị giá trị dự phòng.

## Dấu hiệu đạt

- Build ACTIVE, job SUCCEEDED, artifact K8 qua kiểm định và graph truy vấn được trong Neo4j.
- Các plan LINEAR, VERIFY, PARALLEL_COMPARE, CONVERGING đều xử lý qua pipeline V3; kết quả có citation thật hoặc báo thiếu bằng chứng.
- Build details giữ đúng hai paper, source version và lịch sử sau refresh/rebuild; FE dùng API thật và không cắt graph ở 500 node.
