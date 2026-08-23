package com.rikkei.retail.crm.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;

/**
 * DTO đại diện cho yêu cầu tra cứu từ nhân viên thuộc một Tenant cụ thể.
 */
public record MultiTenantQueryRequest(
        @JsonProperty("query")
        @NotBlank(message = "Nội dung câu hỏi không được để trống")
        String query
) {
    public MultiTenantQueryRequest {
        if (query != null) {
            query = query.trim();
        }
    }
}
