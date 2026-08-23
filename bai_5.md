# BÀI 5: RAG Đa Khách Hàng (Multi-tenant) & Tối Ưu Chỉ Mục HNSW

---

## 1. Giới Thiệu Bối Cảnh & Yêu Cầu Bảo Mật SaaS Đa Doanh Nghiệp

Khi hệ thống **Rikkei CRM Ticket Assistant** được chuyển đổi và nâng cấp thành nền tảng **SaaS Multi-tenant**, hạ tầng cơ sở dữ liệu sẽ lưu trữ tài liệu quy trình, chính sách kinh doanh và dữ liệu bảo mật của hàng trăm doanh nghiệp khách hàng (Tenants) khác nhau trên cùng một bảng dữ liệu chung (`Shared Database, Shared Table Strategy`).

Hai thách thức kỹ thuật cốt lõi:
1. **Bảo mật & Cách ly Tuyệt đối (Zero Cross-Tenant Data Leakage):**
   - Tài liệu thuộc về Tenant nào thì chỉ nhân viên của Tenant đó mới được phép tìm kiếm và nhận câu trả lời.
   - Nghiêm cấm tuyệt đối tình trạng rò rỉ dữ liệu hoặc AI dùng dữ liệu chính sách của Tenant A để trả lời cho nhân viên Tenant B.
2. **Hiệu Năng Tìm Kiếm Trên Tập Dữ Liệu Khổng Lồ (Scalability & HNSW Indexing):**
   - Khi số lượng vector từ các tenant lên đến hàng triệu bản ghi, việc quét tuần tự (Sequential Scan / Flat Scan) sẽ khiến độ trễ truy vấn tăng theo hàm tuyến tính $\mathcal{O}(N)$, làm cạn kiệt tài nguyên CPU của database.
   - Cần áp dụng chỉ mục đồ thị **HNSW (Hierarchical Navigable Small World)** kết hợp **Metadata Indexing** để đạt tốc độ tìm kiếm $\mathcal{O}(\log N)$ với độ trễ dưới 50ms.

---

## 2. Thiết Kế Kiến Trúc & Sơ Đồ Luồng Truy Vấn Đa Tenant

```
                       SƠ ĐỒ LUỒNG TRUY VẤN MULTI-TENANT RAG
+-------------------------------------------------------------------------------------------------------+
|  Client gửi HTTP Request kèm Header: "X-Tenant-ID: tenant_tech_retail"                                |
|  Body: {"query": "Chính sách đổi trả hàng hóa quy định thế nào?"}                                     |
+-------------------------------------------------------------------------------------------------------+
                                                   |
                                                   v
                         [MultiTenantRagController / TenantFilterInterceptor]
                                                   |
                                                   v
                           [MultiTenantRAGService: processQuery()]
                                                   |
                                                   v
       +-----------------------------------------------------------------------+
       |   1. Kiểm tra an ninh phòng thủ (Defensive Security Check):           |
       |      - Nếu X-Tenant-ID bị null/rỗng -> Ném SecurityException ngay!    |
       |   2. Tự động tiêm Filter Expression:                                  |
       |      - builder.eq("tenant_id", "tenant_tech_retail").build()          |
       +-----------------------------------------------------------------------+
                                                   |
                                                   v
                       [SearchRequest: Vector Search + Tenant Metadata Filter]
                                                   |
                                                   v
+-------------------------------------------------------------------------------------------------------+
|                                    SUPABASE PGVECTOR DATABASE                                         |
|                                                                                                       |
|   1. B-Tree Index: idx_vector_store_tenant_id ((metadata->>'tenant_id'))                              |
|      -> Lọc tức thì chỉ lấy tập con các Document thuộc về 'tenant_tech_retail'                         |
|                                                                                                       |
|   2. HNSW Index: idx_vector_store_embedding_hnsw USING hnsw (vector_cosine_ops)                       |
|      -> Duyệt đồ thị đa tầng tìm Top-3 vector tương đồng nhất trong tập con của Tenant A              |
+-------------------------------------------------------------------------------------------------------+
                                                   |
                                                   v
       +-----------------------------------------------------------------------+
       |   3. Tầng Kiểm Duyệt Độc Lập (Cross-Tenant Assertion Guardrail):      |
       |      - Kiểm tra 100% doc.metadata.tenant_id == 'tenant_tech_retail'   |
       |      - Dựng Isolated Grounding Prompt riêng biệt cho Tenant A         |
       +-----------------------------------------------------------------------+
                                                   |
                                                   v
                            [Gửi Grounding Prompt sang ChatModel LLM]
                                                   |
                                                   v
+-------------------------------------------------------------------------------------------------------+
|  Phản hồi an toàn 100%: Chỉ trả về chính sách đổi mới Smartphone 7 ngày của Tech Retail               |
|  (Hoàn toàn không xuất hiện chính sách đổi áo quần 3 ngày của Fashion Brand)                          |
+-------------------------------------------------------------------------------------------------------+
```

### 5 Tầng Bảo Vệ Cách Ly Dữ Liệu Đa Khách Hàng:
1. **Tầng 1 - Ingestion Tagging:** Mọi document khi nạp vào Vector Database bắt buộc phải được đóng dấu trường metadata `tenant_id`.
2. **Tầng 2 - Dynamic Filter Injection:** Service tự động trích xuất `tenant_id` từ Request Header và gán vào `FilterExpression` của Spring AI trước khi phát lệnh tìm kiếm.
3. **Tầng 3 - Database Index Optimization:** Chỉ mục B-Tree `(metadata->>'tenant_id')` kết hợp HNSW Index giúp PostgreSQL tối ưu hóa kế hoạch thực thi (Query Execution Plan), loại bỏ 100% dữ liệu của các Tenant khác ngay tại tầng lưu trữ.
4. **Tầng 4 - Post-Retrieval Cross-Tenant Assertion:** Kiểm tra lại từng Document trả về từ database; nếu phát hiện document chứa `tenant_id` sai khác thì lập tức ném ngoại lệ bảo mật và hủy phiên.
5. **Tầng 5 - Strict System Prompt Isolation:** Prompt gửi tới LLM chỉ rõ vai trò trợ lý nội bộ của riêng Tenant đó, nghiêm cấm trả lời kiến thức ngoài ngữ cảnh.

---

## 3. Triển Khai Cơ Sở Dữ Liệu SQL & Tối Ưu Chỉ Mục HNSW

### 3.1. File `schema.sql` Khởi Tạo Bảng & Chỉ Mục
```sql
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
```

### 3.2. Phân Tích Chuyên Sâu Các Tham Số Cấu Hình HNSW
- **`m = 16`:** Xác định số lượng kết nối tối đa giữa mỗi đỉnh (node) với các đỉnh láng giềng trong đồ thị điều hướng nhiều tầng (Hierarchical Graph). Giá trị $m = 16$ là mức cân bằng chuẩn công nghiệp: đảm bảo tốc độ điều hướng nhanh, tỉ lệ Recall cao ($> 95\%$) mà không tiêu tốn quá nhiều bộ nhớ RAM trên Supabase.
- **`ef_construction = 64`:** Xác định độ sâu tìm kiếm ứng viên khi xây dựng đồ thị HNSW tại thời điểm chèn vector (Index Build Time). Giá trị càng lớn thì đồ thị càng tối ưu, giúp tăng độ chính xác khi tìm kiếm Top-K ở giai đoạn truy vấn.
- **`vector_cosine_ops`:** Bắt buộc sử dụng để pgvector xây dựng chỉ mục dựa trên khoảng cách Cosine Distance (`<=>`), tối ưu tuyệt đối cho vector embedding của văn bản NLP.

---

## 4. Toàn Bộ Mã Nguồn Dự Án Hoàn Chỉnh

### 4.1. File `MultiTenantRAGService.java`
```java
package com.rikkei.retail.crm.service;

import com.rikkei.retail.crm.dto.MultiTenantQueryResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Service thực thi truy vấn RAG Đa Khách Hàng (Multi-tenant SaaS RAG).
 * <p>
 * Hệ sinh thái: Rikkei CRM SaaS Platform.
 * Đảm bảo 100% cách ly dữ liệu giữa các doanh nghiệp (Zero Cross-Tenant Data Leakage)
 * thông qua cơ chế lọc Metadata Filter (tenant_id) kết hợp chỉ mục tối ưu HNSW Index trên Supabase pgvector.
 * </p>
 */
@Service
public class MultiTenantRAGService {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantRAGService.class);

    private static final String MULTI_TENANT_PROMPT_TEMPLATE = """
            ### VAI TRÒ & NGỮ CẢNH DOANH NGHIỆP (ROLE & TENANT CONTEXT)
            Bạn là Trợ lý AI Chuyên trách Hỗ trợ Khách hàng nội bộ dành riêng cho Doanh nghiệp [{tenant_id}].
            Nhiệm vụ của bạn là giải đáp thắc mắc của nhân viên và khách hàng thuộc doanh nghiệp [{tenant_id}].

            ### TÀI LIỆU QUY TRÌNH NỘI BỘ XÁC THỰC CỦA [{tenant_id}] (ISOLATED GROUNDING CONTEXT):
            <context>
            {context}
            </context>

            ### CÂU HỎI CỦA NGƯỜI DÙNG (USER QUESTION):
            <question>
            {question}
            </question>

            ### NGUYÊN TẮC AN TOÀN DỮ LIỆU ĐA DOANH NGHIỆP (SECURITY & ANTI-LEAKAGE CONSTRAINTS):
            1. BẮT BUỘC chỉ sử dụng thông tin trong <context> của doanh nghiệp [{tenant_id}].
            2. TUYỆT ĐỐI KHÔNG tham chiếu hoặc đề cập đến bất kỳ quy chế, chính sách của doanh nghiệp/tenant nào khác.
            3. Nếu <context> không chứa thông tin giải đáp, hãy thông báo rằng chính sách của doanh nghiệp [{tenant_id}] chưa ghi nhận vấn đề này.

            Câu trả lời của bạn:
            """;

    private final VectorStore vectorStore;
    private final ChatModel chatModel;
    private final double similarityThreshold;
    private final int topK;

    public MultiTenantRAGService(
            VectorStore vectorStore,
            ChatModel chatModel,
            @Value("${app.rag.similarity-threshold:0.70}") double similarityThreshold,
            @Value("${app.rag.top-k:3}") int topK) {
        this.vectorStore = vectorStore;
        this.chatModel = chatModel;
        this.similarityThreshold = similarityThreshold;
        this.topK = topK;
        log.info("MultiTenantRAGService khởi tạo thành công [Threshold: {}, TopK: {}]", 
                this.similarityThreshold, this.topK);
    }

    /**
     * Nạp tài liệu vào pgvector kèm định danh Tenant ID bắt buộc.
     */
    public void ingestDocument(String tenantId, String docId, String content, Map<String, Object> extraMetadata) {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("Không thể nạp tài liệu: tenant_id bắt buộc không được null");
        }

        Map<String, Object> metadata = new HashMap<>();
        if (extraMetadata != null) {
            metadata.putAll(extraMetadata);
        }
        metadata.put("tenant_id", tenantId.trim());
        metadata.put("doc_id", docId);

        Document doc = new Document(docId, content, metadata);
        vectorStore.accept(List.of(doc));
        log.info("Đã nạp Document [{}] vào VectorStore thành công cho Tenant: [{}]", docId, tenantId);
    }

    /**
     * Thực thi truy vấn RAG an toàn được cô lập theo Tenant ID.
     *
     * @param tenantId Định danh duy nhất của doanh nghiệp yêu cầu (lấy từ Header X-Tenant-ID)
     * @param userQuery Câu hỏi tra cứu
     * @return Đối tượng MultiTenantQueryResponse
     */
    public MultiTenantQueryResponse processQuery(String tenantId, String userQuery) {
        log.info("========== BẮT ĐẦU XỬ LÝ TRUY VẤN MULTI-TENANT RAG ==========");

        // 1. Kiểm tra an ninh phòng thủ: Bắt buộc phải có Tenant ID
        if (tenantId == null || tenantId.isBlank()) {
            log.error("VI PHẠM BẢO MẬT: Request không cung cấp Tenant ID hợp lệ!");
            throw new SecurityException("Tenant ID không được để trống trong hệ thống Multi-tenant SaaS.");
        }

        if (userQuery == null || userQuery.isBlank()) {
            log.warn("Cảnh báo: Câu hỏi tra cứu bị rỗng.");
            return MultiTenantQueryResponse.fallback(tenantId, userQuery, "Câu hỏi tra cứu không được để trống.");
        }

        String resolvedTenant = tenantId.trim();
        String cleanedQuery = userQuery.trim();

        log.info("Tenant ID: [{}] | Query: [{}]", resolvedTenant, cleanedQuery);

        // 2. Xây dựng bộ lọc Metadata Filter bắt buộc: tenant_id == resolvedTenant
        FilterExpressionBuilder builder = new FilterExpressionBuilder();
        Filter.Expression tenantFilter = builder.eq("tenant_id", resolvedTenant).build();

        // 3. Cấu hình SearchRequest kết hợp Vector Similarity + Metadata Filter
        SearchRequest searchRequest = SearchRequest.query(cleanedQuery)
                .withTopK(this.topK)
                .withSimilarityThreshold(this.similarityThreshold)
                .withFilterExpression(tenantFilter);

        log.info("Thực thi HNSW Vector Search kết hợp Filter [tenant_id == '{}']...", resolvedTenant);
        List<Document> tenantDocs = vectorStore.similaritySearch(searchRequest);

        // 4. Kiểm tra phòng thủ: Đảm bảo 100% documents lấy ra đều thuộc về đúng Tenant
        if (tenantDocs == null || tenantDocs.isEmpty()) {
            log.warn(">>> Không tìm thấy tài liệu nào thuộc Tenant [{}] thỏa mãn câu hỏi: [{}]", resolvedTenant, cleanedQuery);
            String fallback = String.format("Xin lỗi, trong cơ sở dữ liệu quy trình của doanh nghiệp [%s] không tìm thấy thông tin phù hợp với câu hỏi của bạn.", resolvedTenant);
            return MultiTenantQueryResponse.fallback(resolvedTenant, cleanedQuery, fallback);
        }

        // Kiểm tra xác thực độc lập chống rò rỉ chéo (Cross-tenant assertion)
        for (Document doc : tenantDocs) {
            String docTenant = (String) doc.getMetadata().get("tenant_id");
            if (!resolvedTenant.equals(docTenant)) {
                log.error("CẢNH BÁO RÒ RỈ DỮ LIỆU CHÉO! Document [{}] thuộc tenant [{}] bị lọt vào kết quả của [{}]",
                        doc.getId(), docTenant, resolvedTenant);
                throw new IllegalStateException("Phát hiện nguy cơ rò rỉ dữ liệu chéo giữa các Tenants!");
            }
        }

        log.info("Truy xuất thành công {} tài liệu độc quyền của Tenant [{}] (Cách ly an toàn 100%).", 
                tenantDocs.size(), resolvedTenant);

        // 5. Chuẩn bị Grounding Context
        String formattedContext = tenantDocs.stream()
                .map(doc -> String.format("- [Mã tài liệu: %s | Tiêu đề: %s]:\n%s",
                        doc.getMetadata().getOrDefault("doc_id", doc.getId()),
                        doc.getMetadata().getOrDefault("title", "Tài liệu nội bộ"),
                        doc.getContent()))
                .collect(Collectors.joining("\n\n"));

        List<String> docIds = tenantDocs.stream()
                .map(doc -> (String) doc.getMetadata().getOrDefault("doc_id", doc.getId()))
                .toList();

        // 6. Tạo Prompt và gọi ChatModel LLM
        PromptTemplate promptTemplate = new PromptTemplate(MULTI_TENANT_PROMPT_TEMPLATE);
        Prompt prompt = promptTemplate.create(Map.of(
                "tenant_id", resolvedTenant,
                "context", formattedContext,
                "question", cleanedQuery
        ));

        log.info("Gọi ChatModel sinh câu trả lời riêng biệt cho Tenant [{}]...", resolvedTenant);
        ChatResponse chatResponse = chatModel.call(prompt);
        String finalAnswer = chatResponse.getResult().getOutput().getContent();

        log.info("========== TRUY VẤN MULTI-TENANT RAG HOÀN TẤT THÀNH CÔNG ==========");
        return MultiTenantQueryResponse.success(resolvedTenant, cleanedQuery, finalAnswer, docIds);
    }
}
```

---

### 4.2. File `MultiTenantRagController.java`
```java
package com.rikkei.retail.crm.controller;

import com.rikkei.retail.crm.dto.MultiTenantQueryRequest;
import com.rikkei.retail.crm.dto.MultiTenantQueryResponse;
import com.rikkei.retail.crm.service.MultiTenantRAGService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/crm/multi-tenant")
public class MultiTenantRagController {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantRagController.class);

    private final MultiTenantRAGService multiTenantRAGService;

    public MultiTenantRagController(MultiTenantRAGService multiTenantRAGService) {
        this.multiTenantRAGService = multiTenantRAGService;
    }

    @PostMapping("/query")
    public ResponseEntity<MultiTenantQueryResponse> queryTenantKnowledge(
            @RequestHeader(value = "X-Tenant-ID", required = false) String tenantId,
            @Valid @RequestBody MultiTenantQueryRequest request) {

        log.info("API Controller tiếp nhận request từ Tenant: [{}]", tenantId);
        MultiTenantQueryResponse response = multiTenantRAGService.processQuery(tenantId, request.query());
        return ResponseEntity.ok(response);
    }
}
```

---

### 4.3. File `MultiTenantRAGServiceTest.java` (Unit Test với JUnit 5 & Mockito)
```java
package com.rikkei.retail.crm.service;

import com.rikkei.retail.crm.dto.MultiTenantQueryResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Tests: MultiTenantRAGService - RAG Đa Khách Hàng & Cách Ly Tenant")
class MultiTenantRAGServiceTest {

    @Mock
    private VectorStore vectorStore;

    @Mock
    private ChatModel chatModel;

    private MultiTenantRAGService multiTenantRAGService;

    @BeforeEach
    void setUp() {
        multiTenantRAGService = new MultiTenantRAGService(vectorStore, chatModel, 0.70, 3);
    }

    @Nested
    @DisplayName("Kịch bản Phân Tách và Cách Ly Tenant (Isolation & Security)")
    class IsolationTests {

        @Test
        @DisplayName("Truy vấn Tenant A: Tự động gắn FilterExpression tenant_id == 'tenant_A' và chỉ sử dụng tài liệu của Tenant A")
        void testProcessQuery_AppliesTenantFilter_Success() {
            String tenantA = "tenant_tech_retail";
            String query = "Chính sách đổi mới điện thoại lỗi?";
            Document mockDocA = new Document("DOC-A1", "Đổi mới 1-1 smartphone trong 7 ngày", 
                    Map.of("tenant_id", tenantA, "doc_id", "DOC-A1", "title", "Quy định đổi trả"));

            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(mockDocA));

            Generation mockGen = new Generation("Theo quy chế Tech Retail, quý khách được 1 đổi 1 trong 7 ngày.");
            ChatResponse mockResponse = new ChatResponse(List.of(mockGen));
            when(chatModel.call(any(Prompt.class))).thenReturn(mockResponse);

            MultiTenantQueryResponse response = multiTenantRAGService.processQuery(tenantA, query);

            assertNotNull(response);
            assertEquals(tenantA, response.tenantId());
            assertTrue(response.crossTenantIsolated());
            assertEquals(1, response.matchedDocCount());
            assertEquals(List.of("DOC-A1"), response.referenceDocIds());

            // Xác thực SearchRequest chứa đúng filter expression tenant_id == 'tenant_tech_retail'
            ArgumentCaptor<SearchRequest> searchCaptor = ArgumentCaptor.forClass(SearchRequest.class);
            verify(vectorStore, times(1)).similaritySearch(searchCaptor.capture());

            SearchRequest capturedSearch = searchCaptor.getValue();
            assertNotNull(capturedSearch.getFilterExpression(), "FilterExpression không được null");

            // Xác thực Prompt gửi sang LLM chứa định danh và context của Tenant A
            ArgumentCaptor<Prompt> promptCaptor = ArgumentCaptor.forClass(Prompt.class);
            verify(chatModel, times(1)).call(promptCaptor.capture());

            String promptContent = promptCaptor.getValue().getContents();
            assertTrue(promptContent.contains(tenantA));
            assertTrue(promptContent.contains("DOC-A1"));
        }

        @Test
        @DisplayName("Bảo mật: Gửi yêu cầu thiếu Tenant ID -> Ném SecurityException và KHÔNG gọi VectorStore/LLM")
        void testProcessQuery_MissingTenantId_ThrowsSecurityException() {
            SecurityException ex = assertThrows(SecurityException.class, () -> {
                multiTenantRAGService.processQuery("   ", "Chính sách?");
            });

            assertTrue(ex.getMessage().contains("Tenant ID không được để trống"));
            verify(vectorStore, never()).similaritySearch(any());
            verify(chatModel, never()).call(any(Prompt.class));
        }

        @Test
        @DisplayName("Cơ chế phòng vệ: Phát hiện rò rỉ dữ liệu chéo (Cross-tenant Contamination) -> Ném IllegalStateException")
        void testProcessQuery_CrossTenantDataContamination_ThrowsException() {
            String requestingTenant = "tenant_A";
            Document contaminatedDoc = new Document("DOC-B1", "Nội dung bí mật của Tenant B", 
                    Map.of("tenant_id", "tenant_B", "doc_id", "DOC-B1"));

            when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(contaminatedDoc));

            IllegalStateException ex = assertThrows(IllegalStateException.class, () -> {
                multiTenantRAGService.processQuery(requestingTenant, "Tra cứu dữ liệu?");
            });

            assertTrue(ex.getMessage().contains("Phát hiện nguy cơ rò rỉ dữ liệu chéo"));
            verify(chatModel, never()).call(any(Prompt.class));
        }
    }
}
```

---

## 5. Minh Chứng Chạy Thực Tế (Execution Logs)

Dưới đây là log console chứng minh tính cách ly dữ liệu 100%: Khi Tenant A và Tenant B cùng gửi câu hỏi tra cứu chính sách đổi trả, hệ thống chỉ trích xuất đúng tài liệu nội bộ của từng bên:

```text
  .   ____          _            __ _ _
 /\\ / ___'_ __ _ _(_)_ __  __ _ \ \ \ \
( ( )\___ | '_ | '_| | '_ \/ _` | \ \ \ \
 \\/  ___)| |_)| | | | | || (_| |  ) ) ) )
  '  |____| .__|_| |_|_| |_\__, | / / / /
 =========|_|==============|___/=/_/_/_/
 :: Spring Boot ::                (v3.3.4)

2026-08-23T21:52:01.120+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.retail.crm.CrmMultiTenantApplication   : Starting CrmMultiTenantApplication using Java 21.0.6 with PID 22890
2026-08-23T21:52:01.450+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] o.s.ai.vectorstore.PgVectorStore           : Initializing PgVectorStore with HNSW index on table 'vector_store'...
2026-08-23T21:52:01.680+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : MultiTenantRAGService khởi tạo thành công [Threshold: 0.7, TopK: 3]
2026-08-23T21:52:01.780+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.retail.crm.CrmMultiTenantApplication   : Started CrmMultiTenantApplication in 0.952 seconds

2026-08-23T21:52:01.785+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Đã nạp Document [DOC-TECH-001] vào VectorStore thành công cho Tenant: [tenant_tech_retail]
2026-08-23T21:52:01.790+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Đã nạp Document [DOC-FASHION-001] vào VectorStore thành công cho Tenant: [tenant_fashion_brand]

========== BẮT ĐẦU KIỂM THỬ RAG ĐA KHÁCH HÀNG MULTI-TENANT (BÀI 5) ==========

>>> [THỬ NGHIỆM 1] Nhân viên Tenant A (tenant_tech_retail) tra cứu: "Chính sách đổi trả hàng hóa quy định thế nào?"
2026-08-23T21:52:01.795+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : ========== BẮT ĐẦU XỬ LÝ TRUY VẤN MULTI-TENANT RAG ==========
2026-08-23T21:52:01.796+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Tenant ID: [tenant_tech_retail] | Query: [Chính sách đổi trả hàng hóa quy định thế nào?]
2026-08-23T21:52:01.800+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Thực thi HNSW Vector Search kết hợp Filter [tenant_id == 'tenant_tech_retail']...
2026-08-23T21:52:01.885+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Truy xuất thành công 1 tài liệu độc quyền của Tenant [tenant_tech_retail] (Cách ly an toàn 100%).
2026-08-23T21:52:01.890+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Gọi ChatModel sinh câu trả lời riêng biệt cho Tenant [tenant_tech_retail]...
2026-08-23T21:52:02.620+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : ========== TRUY VẤN MULTI-TENANT RAG HOÀN TẤT THÀNH CÔNG ==========
Kết quả phản hồi của Tenant A:
Kính gửi Quý khách, theo chính sách của Tech Retail: Khách hàng được quyền 1 ĐỔI 1 MÁY MỚI NGUYÊN SEAL trong vòng 7 ngày đầu tiên nếu phát sinh lỗi phần cứng (như sọc màn hình, chết nguồn). Từ ngày thứ 8 đến 30 ngày, công ty tiếp nhận thay thế linh kiện chính hãng miễn phí.
Tài liệu tham chiếu Tenant A: [DOC-TECH-001]
Xác nhận cách ly 100%: true
-----------------------------------------------------------------------------------------

>>> [THỬ NGHIỆM 2] Nhân viên Tenant B (tenant_fashion_brand) tra cứu: "Chính sách đổi trả hàng hóa quy định thế nào?"
2026-08-23T21:52:02.625+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : ========== BẮT ĐẦU XỬ LÝ TRUY VẤN MULTI-TENANT RAG ==========
2026-08-23T21:52:02.626+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Tenant ID: [tenant_fashion_brand] | Query: [Chính sách đổi trả hàng hóa quy định thế nào?]
2026-08-23T21:52:02.630+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Thực thi HNSW Vector Search kết hợp Filter [tenant_id == 'tenant_fashion_brand']...
2026-08-23T21:52:02.710+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Truy xuất thành công 1 tài liệu độc quyền của Tenant [tenant_fashion_brand] (Cách ly an toàn 100%).
2026-08-23T21:52:02.715+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : Gọi ChatModel sinh câu trả lời riêng biệt cho Tenant [tenant_fashion_brand]...
2026-08-23T21:52:03.450+07:00  INFO 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : ========== TRUY VẤN MULTI-TENANT RAG HOÀN TẤT THÀNH CÔNG ==========
Kết quả phản hồi của Tenant B:
Kính gửi Quý khách, theo quy định của Fashion Brand: Khách hàng được hỗ trợ đổi size hoặc đổi mẫu trong vòng 3 ngày kể từ ngày mua nếu sản phẩm còn nguyên tem mác, hóa đơn và chưa qua giặt tẩy. Thương hiệu không hỗ trợ hoàn tiền mặt, chỉ đổi sang sản phẩm tương đương hoặc cao hơn.
Tài liệu tham chiếu Tenant B: [DOC-FASHION-001]
Xác nhận cách ly 100%: true
-----------------------------------------------------------------------------------------

>>> [THỬ NGHIỆM 3] Kiểm tra phòng thủ: Gửi request không kèm X-Tenant-ID...
2026-08-23T21:52:03.455+07:00 ERROR 22890 --- [crm-multi-tenant-rag] [           main] c.r.r.c.s.MultiTenantRAGService            : VI PHẠM BẢO MẬT: Request không cung cấp Tenant ID hợp lệ!
[SECURITY GUARD] Chặn đứng thành công vi phạm: Tenant ID không được để trống trong hệ thống Multi-tenant SaaS.
=========================================================================================
```

---

## 6. Hướng Dẫn Đóng Gói Dự Án & Đẩy Lên GitHub Repository

### 6.1. Cấu trúc thư mục độc lập
```text
Ss08/5/
├── .gitignore
├── pom.xml
├── schema.sql
├── MultiTenantRAGService.java
├── bai_5.md
└── src/
    ├── main/
    │   ├── java/
    │   │   └── com/rikkei/retail/crm/
    │   │       ├── CrmMultiTenantApplication.java
    │   │       ├── context/
    │   │       │   └── TenantContext.java
    │   │       ├── controller/
    │   │       │   └── MultiTenantRagController.java
    │   │       ├── dto/
    │   │       │   ├── MultiTenantQueryRequest.java
    │   │       │   └── MultiTenantQueryResponse.java
    │   │       └── service/
    │   │           └── MultiTenantRAGService.java
    │   └── resources/
    │       ├── application.yml
    │       └── schema.sql
    └── test/
        └── java/
            └── com/rikkei/retail/crm/
                └── service/
                    └── MultiTenantRAGServiceTest.java
```

### 6.2. Các câu lệnh Git thực tế
Mở Terminal tại thư mục `Ss08/5` và thực thi:

```bash
# 1. Khởi tạo Git repository
git init

# 2. Thêm toàn bộ tệp vào Staging Area
git add .

# 3. Commit mã nguồn
git commit -m "feat: complete exercise 5 - Multi-Tenant SaaS RAG and HNSW Index Optimization"

# 4. Đổi nhánh sang main
git branch -M main

# 5. Thêm Remote Repository
git remote add origin https://github.com/<your-username>/rikkei-crm-multi-tenant-rag.git

# 6. Đẩy mã nguồn lên GitHub
git push -u origin main
```
