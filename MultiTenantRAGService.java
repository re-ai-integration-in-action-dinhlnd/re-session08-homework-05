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
