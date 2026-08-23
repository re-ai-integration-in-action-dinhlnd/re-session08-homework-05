package com.rikkei.retail.crm.controller;

import com.rikkei.retail.crm.dto.MultiTenantQueryRequest;
import com.rikkei.retail.crm.dto.MultiTenantQueryResponse;
import com.rikkei.retail.crm.service.MultiTenantRAGService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * REST Controller tiếp nhận các yêu cầu tra cứu RAG đa doanh nghiệp (Multi-tenant SaaS).
 */
@RestController
@RequestMapping("/api/v1/crm/multi-tenant")
public class MultiTenantRagController {

    private static final Logger log = LoggerFactory.getLogger(MultiTenantRagController.class);

    private final MultiTenantRAGService multiTenantRAGService;

    public MultiTenantRagController(MultiTenantRAGService multiTenantRAGService) {
        this.multiTenantRAGService = multiTenantRAGService;
    }

    /**
     * Endpoint tra cứu RAG cô lập theo Tenant ID lấy từ Request Header "X-Tenant-ID".
     */
    @PostMapping("/query")
    public ResponseEntity<MultiTenantQueryResponse> queryTenantKnowledge(
            @RequestHeader(value = "X-Tenant-ID", required = false) String tenantId,
            @Valid @RequestBody MultiTenantQueryRequest request) {

        log.info("API Controller tiếp nhận request từ Tenant: [{}]", tenantId);
        MultiTenantQueryResponse response = multiTenantRAGService.processQuery(tenantId, request.query());
        return ResponseEntity.ok(response);
    }
}
