package com.example.cyclemartberemake.controller;

import com.example.cyclemartberemake.dto.request.CreatePaymentRequest;
import com.example.cyclemartberemake.dto.request.DeliveryUpdateRequest;
import com.example.cyclemartberemake.dto.response.CreatePaymentResponse;
import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.entity.Payment;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
@Tag(name = "Payment Management", description = "APIs for payment processing and history")
public class PaymentController extends BaseController {

    private final PaymentService paymentService;
    private final PaymentRepository paymentRepository;

    @GetMapping("/config")
    @Operation(summary = "Get payment feature configuration")
    public ResponseEntity<Map<String, Object>> getPaymentConfig() {
        return ResponseEntity.ok(Map.of("mockEnabled", paymentService.isMockEnabled()));
    }

    @PostMapping("/create")
    @Operation(summary = "Create VNPay payment")
    public ResponseEntity<CreatePaymentResponse> createPayment(
            @Valid @RequestBody CreatePaymentRequest request,
            HttpServletRequest httpRequest) {
        try {
            CreatePaymentResponse response = paymentService.createPayment(request);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(
                    CreatePaymentResponse.builder()
                            .success(false)
                            .message(e.getMessage())
                            .build());
        }
    }

    @GetMapping("/vnpay/return")
    @Operation(summary = "VNPay return URL callback")
    public ResponseEntity<?> handleVNPayReturn(@RequestParam Map<String, String> params) {
        try {
            paymentService.handleVNPayReturn(params);

            String orderId = params.get("vnp_TxnRef");
            Payment payment = paymentRepository.findByOrderId(orderId).orElse(null);
            String type = (payment != null && payment.getType() != null) ? payment.getType().name() : "OTHER";
            String status = (payment != null && payment.getStatus() != null) ? payment.getStatus().name() : "UNKNOWN";
            boolean isSuccess = payment != null && "SUCCESS".equals(status);

            return ResponseEntity.ok(Map.of(
                    "success", isSuccess,
                    "status", status,
                    "responseCode", params.getOrDefault("vnp_ResponseCode", ""),
                    "message", isSuccess ? "Thanh toán thành công" : "Thanh toán không thành công",
                    "type", type
            ));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/vnpay/ipn")
    @Operation(summary = "VNPay IPN callback")
    public ResponseEntity<String> handleVNPayIPN(@RequestParam Map<String, String> params) {
        try {
            paymentService.handleVNPayIPN(params);
            return ResponseEntity.ok("OK");
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("ERROR: " + e.getMessage());
        }
    }

    @PostMapping("/{orderId}/mock")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Simulate payment outcome in dev/mock mode (only when app.payment.mock=true)")
    public ResponseEntity<?> mockPayment(
            @PathVariable String orderId,
            @RequestParam(defaultValue = "00") String responseCode) {
        try {
            PaymentResponse response = paymentService.processMockPayment(orderId, responseCode);
            return ResponseEntity.ok(Map.of(
                    "success", "SUCCESS".equals(response.getStatus().name()),
                    "status", response.getStatus().name(),
                    "type", response.getType() != null ? response.getType().name() : "OTHER",
                    "payment", response
            ));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/history")
    @Operation(summary = "Get payment history of current user")
    public Page<PaymentResponse> getPaymentHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "desc") String direction) {
        Sort.Direction sortDirection = direction.equalsIgnoreCase("asc") ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(page, size, Sort.by(sortDirection, sort));

        return paymentService.getPaymentHistory(pageable);
    }

    @GetMapping("/history/as-seller")
    @Operation(summary = "Get order history where current user is the seller")
    public Page<PaymentResponse> getPaymentHistoryAsSeller(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return paymentService.getPaymentHistoryAsSeller(pageable);
    }

    @GetMapping("/history/status/{status}")
    @Operation(summary = "Get payment history by status")
    public Page<PaymentResponse> getPaymentHistoryByStatus(
            @PathVariable String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));
        return paymentService.getPaymentHistoryByStatus(status, pageable);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get payment detail by ID")
    public PaymentResponse getPaymentById(@PathVariable Long id) {
        return paymentService.getPaymentById(id);
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/cleanup-expired")
    @Operation(summary = "Cleanup expired pending payments (admin only)")
    public ResponseEntity<String> cleanupExpiredPayments() {
        try {
            paymentService.cleanupExpiredPayments();
            return ResponseEntity.ok("Cleanup completed successfully");
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("Cleanup failed: " + e.getMessage());
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/{id}/refund")
    @Operation(summary = "Refund a payment (admin only)")
    public ResponseEntity<?> refundPayment(
            @PathVariable Long id,
            @RequestParam String reason) {
        try {
            Long adminId = getCurrentUserId();
            PaymentResponse response = paymentService.refundPayment(id, reason, adminId);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a pending payment (user can cancel their own payment)")
    public ResponseEntity<?> cancelPayment(
            @PathVariable Long id,
            @RequestParam(defaultValue = "Hủy bởi người dùng") String reason) {
        try {
            PaymentResponse response = paymentService.cancelPayment(id, reason);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/{orderId}/order-status")
    @Operation(summary = "Update order status (admin only)")
    public ResponseEntity<?> updateOrderStatus(@PathVariable String orderId, @RequestParam String status) {
        return ResponseEntity.ok(paymentService.updateOrderStatus(orderId, status));
    }

    @PostMapping("/{id}/delivery")
    @Operation(summary = "Seller submits delivery evidence")
    public ResponseEntity<?> submitDelivery(
            @PathVariable Long id,
            @Valid @RequestBody DeliveryUpdateRequest request) {
        try {
            Long sellerId = getCurrentUserId();
            return ResponseEntity.ok(paymentService.submitDelivery(id, sellerId, request));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/{id}/confirm-received")
    @Operation(summary = "Buyer confirms order received")
    public ResponseEntity<?> confirmReceived(@PathVariable Long id) {
        try {
            Long buyerId = getCurrentUserId();
            return ResponseEntity.ok(paymentService.confirmReceived(id, buyerId));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/{id}/cancel-request")
    @Operation(summary = "Buyer requests cancellation before delivery")
    public ResponseEntity<?> cancelRequest(
            @PathVariable Long id,
            @RequestParam(defaultValue = "Người mua yêu cầu hủy") String reason) {
        try {
            Long buyerId = getCurrentUserId();
            return ResponseEntity.ok(paymentService.cancelRequest(id, buyerId, reason));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/order/{orderId}")
    @Operation(summary = "Get payment detail by VNPay Order ID")
    public ResponseEntity<PaymentResponse> getPaymentByOrderId(@PathVariable String orderId) {
        return ResponseEntity.ok(paymentService.getPaymentByOrderId(orderId));
    }

    @PostMapping("/direct")
    @Operation(summary = "Tạo đơn mua xe COD (xe chưa kiểm định) - không qua VNPay")
    public ResponseEntity<?> createDirectPayment(
            @RequestParam Long bikePostId,
            @RequestParam String address,
            @RequestParam(required = false) String description) {
        try {
            Long buyerId = getCurrentUserId();
            PaymentResponse response = paymentService.createDirectPayment(buyerId, bikePostId, address, description);
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/{id}/seller-confirm")
    @Operation(summary = "Seller xác nhận đơn COD → chuyển sang đang giao hàng")
    public ResponseEntity<?> sellerConfirmOrder(@PathVariable Long id) {
        try {
            Long sellerId = getCurrentUserId();
            return ResponseEntity.ok(paymentService.sellerConfirmOrder(id, sellerId));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/{id}/seller-reject")
    @Operation(summary = "Seller từ chối đơn COD → hủy đơn, ghi nhận lý do")
    public ResponseEntity<?> sellerRejectOrder(
            @PathVariable Long id,
            @RequestParam(defaultValue = "Seller từ chối đơn hàng") String reason) {
        try {
            Long sellerId = getCurrentUserId();
            return ResponseEntity.ok(paymentService.sellerRejectOrder(id, sellerId, reason));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/auto-cancel-cod")
    @Operation(summary = "Tự động hủy đơn COD quá hạn seller không phản hồi (admin/scheduler)")
    public ResponseEntity<String> autoCancelExpiredCod() {
        try {
            paymentService.autoCancelExpiredSellerConfirmations();
            return ResponseEntity.ok("Auto-cancel COD completed");
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("Error: " + e.getMessage());
        }
    }
}
