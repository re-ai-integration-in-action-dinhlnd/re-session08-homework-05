package com.rikkei.retail.crm;

import com.rikkei.retail.crm.dto.MultiTenantQueryResponse;
import com.rikkei.retail.crm.service.MultiTenantRAGService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.Map;

/**
 * Lớp khởi chạy ứng dụng Spring Boot - Rikkei CRM Multi-Tenant SaaS RAG Platform.
 */
@SpringBootApplication
public class CrmMultiTenantApplication {

    private static final Logger log = LoggerFactory.getLogger(CrmMultiTenantApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(CrmMultiTenantApplication.class, args);
    }

    @Bean
    public CommandLineRunner demoRunner(MultiTenantRAGService multiTenantRAGService) {
        return args -> {
            log.info("========== BẮT ĐẦU KIỂM THỬ RAG ĐA KHÁCH HÀNG MULTI-TENANT (BÀI 5) ==========\n");

            // 1. Nạp tài liệu riêng biệt cho Tenant A (Điện máy / Công nghệ)
            String tenantA = "tenant_tech_retail";
            String docContentA = """
                    CHÍNH SÁCH ĐỔI TRẢ THIẾT BỊ ĐIỆN TỬ - DOANH NGHIỆP TECH RETAIL:
                    - Khách hàng được quyền 1 ĐỔI 1 MÁY MỚI NGUYÊN SEAL trong vòng 7 ngày đầu tiên nếu phát sinh lỗi sọc màn hình hoặc chết nguồn.
                    - Từ ngày thứ 8 đến 30 ngày: Tiếp nhận thay thế linh kiện chính hãng miễn phí.
                    """;
            multiTenantRAGService.ingestDocument(tenantA, "DOC-TECH-001", docContentA, 
                    Map.of("title", "Chính sách bảo hành điện máy", "category", "TECH_POLICY"));

            // 2. Nạp tài liệu riêng biệt cho Tenant B (Thời trang / May mặc)
            String tenantB = "tenant_fashion_brand";
            String docContentB = """
                    QUY ĐỊNH ĐỔI HÀNG THỜI TRANG - THƯƠNG HIỆU FASHION BRAND:
                    - Khách hàng được đổi size hoặc đổi mẫu trong vòng 3 ngày kể từ khi mua hàng với điều kiện sản phẩm còn nguyên tem mác, hóa đơn và chưa qua giặt tẩy.
                    - Không áp dụng trả hàng hoàn tiền mặt dưới mọi hình thức, chỉ hỗ trợ đổi sang sản phẩm có giá trị tương đương hoặc cao hơn.
                    """;
            multiTenantRAGService.ingestDocument(tenantB, "DOC-FASHION-001", docContentB, 
                    Map.of("title", "Quy chế đổi hàng thời trang", "category", "FASHION_POLICY"));

            // -----------------------------------------------------------------------------------------
            // [THỬ NGHIỆM 1] Nhân viên Tenant A gửi truy vấn: "Chính sách đổi trả hàng hóa quy định thế nào?"
            // -----------------------------------------------------------------------------------------
            System.out.println(">>> [THỬ NGHIỆM 1] Nhân viên Tenant A (" + tenantA + ") tra cứu: \"Chính sách đổi trả hàng hóa quy định thế nào?\"");
            MultiTenantQueryResponse responseA = multiTenantRAGService.processQuery(tenantA, "Chính sách đổi trả hàng hóa quy định thế nào?");
            System.out.println("Kết quả phản hồi của Tenant A:\n" + responseA.answer());
            System.out.println("Tài liệu tham chiếu Tenant A: " + responseA.referenceDocIds());
            System.out.println("Xác nhận cách ly 100%: " + responseA.crossTenantIsolated());
            System.out.println("-----------------------------------------------------------------------------------------\n");

            // -----------------------------------------------------------------------------------------
            // [THỬ NGHIỆM 2] Nhân viên Tenant B gửi cùng câu hỏi: "Chính sách đổi trả hàng hóa quy định thế nào?"
            // -----------------------------------------------------------------------------------------
            System.out.println(">>> [THỬ NGHIỆM 2] Nhân viên Tenant B (" + tenantB + ") tra cứu: \"Chính sách đổi trả hàng hóa quy định thế nào?\"");
            MultiTenantQueryResponse responseB = multiTenantRAGService.processQuery(tenantB, "Chính sách đổi trả hàng hóa quy định thế nào?");
            System.out.println("Kết quả phản hồi của Tenant B:\n" + responseB.answer());
            System.out.println("Tài liệu tham chiếu Tenant B: " + responseB.referenceDocIds());
            System.out.println("Xác nhận cách ly 100%: " + responseB.crossTenantIsolated());
            System.out.println("-----------------------------------------------------------------------------------------\n");

            // -----------------------------------------------------------------------------------------
            // [THỬ NGHIỆM 3] Kiểm tra An ninh phòng thủ: Gửi request không có Tenant ID
            // -----------------------------------------------------------------------------------------
            System.out.println(">>> [THỬ NGHIỆM 3] Kiểm tra phòng thủ: Gửi request không kèm X-Tenant-ID...");
            try {
                multiTenantRAGService.processQuery("", "Chính sách bảo hành?");
            } catch (SecurityException ex) {
                System.out.println("[SECURITY GUARD] Chặn đứng thành công vi phạm: " + ex.getMessage());
            }
            System.out.println("=========================================================================================");
        };
    }
}
