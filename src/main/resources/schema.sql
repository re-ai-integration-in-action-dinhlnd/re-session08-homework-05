-- =========================================================================================
-- SCRIPT KHỞI TẠO BẢNG VECTOR_STORE & CHỈ MỤC HNSW TRÊN SUPABASE PGVECTOR (MULTI-TENANT SAAS)
-- Dự án: Rikkei Retail CRM Ticket Assistant (Session 08 - Bài 5)
-- =========================================================================================

-- 1. Kích hoạt extension vector và uuid
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

-- 2. Khởi tạo bảng vector_store chuẩn hóa lưu trữ Document Chunks, Metadata JSONB và Vector Embeddings
CREATE TABLE IF NOT EXISTS vector_store (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    content TEXT NOT NULL,
    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    embedding vector(768) NOT NULL
);

-- 3. Tạo chỉ mục HNSW (Hierarchical Navigable Small World) tối ưu hóa truy vấn Cosine Distance
-- Giải thích tham số:
-- - m = 16: Số lượng cạnh liên kết tối đa của mỗi đỉnh đồ thị (đạt độ cân bằng giữa tốc độ tìm kiếm và dung lượng RAM).
-- - ef_construction = 64: Kích thước danh sách ứng viên động trong quá trình xây dựng đồ thị, tăng độ chính xác tìm kiếm k-NN.
CREATE INDEX IF NOT EXISTS idx_vector_store_embedding_hnsw 
ON vector_store USING hnsw (embedding vector_cosine_ops)
WITH (m = 16, ef_construction = 64);

-- 4. Tạo chỉ mục B-Tree trên trường phân cấp Tenant (metadata->>'tenant_id')
-- Giúp PostgreSQL Pre-filter và Partitioning logic theo từng Tenant siêu tốc trước khi tính toán Vector Distance.
CREATE INDEX IF NOT EXISTS idx_vector_store_tenant_id 
ON vector_store ((metadata->>'tenant_id'));

-- 5. Tạo chỉ mục GIN (Generalized Inverted Index) trên trường metadata JSONB
-- Hỗ trợ truy vấn kết hợp nhiều điều kiện lọc động: category, source_file, created_at,...
CREATE INDEX IF NOT EXISTS idx_vector_store_metadata_gin 
ON vector_store USING gin (metadata jsonb_path_ops);
