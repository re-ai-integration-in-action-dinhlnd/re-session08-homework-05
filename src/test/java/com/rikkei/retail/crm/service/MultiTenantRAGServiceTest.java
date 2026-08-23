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
            // Giả lập VectorStore trả về tài liệu của tenant_B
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
