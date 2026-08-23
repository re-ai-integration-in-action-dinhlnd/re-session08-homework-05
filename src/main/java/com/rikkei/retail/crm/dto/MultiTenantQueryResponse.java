package com.rikkei.retail.crm.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * DTO đại diện cho kết quả phản hồi có gắn kèm thông tin Tenant ID và danh sách tài liệu độc quyền.
 */
public record MultiTenantQueryResponse(
        @JsonProperty("tenantId")
        String tenantId,

        @JsonProperty("query")
        String query,

        @JsonProperty("answer")
        String answer,

        @JsonProperty("referenceDocIds")
        List<String> referenceDocIds,

        @JsonProperty("matchedDocCount")
        int matchedDocCount,

        @JsonProperty("crossTenantIsolated")
        boolean crossTenantIsolated
) {
    public static MultiTenantQueryResponse success(String tenantId, String query, String answer, List<String> referenceDocIds) {
        return new MultiTenantQueryResponse(
                tenantId,
                query,
                answer,
                referenceDocIds,
                referenceDocIds != null ? referenceDocIds.size() : 0,
                true
        );
    }

    public static MultiTenantQueryResponse fallback(String tenantId, String query, String fallbackMessage) {
        return new MultiTenantQueryResponse(
                tenantId,
                query,
                fallbackMessage,
                List.of(),
                0,
                true
        );
    }
}
