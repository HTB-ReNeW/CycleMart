package com.example.cyclemartberemake.controller;

import com.example.cyclemartberemake.dto.response.BikePostResponse;
import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.dto.response.UserInfoResponseDTO;
import com.example.cyclemartberemake.entity.UserTracking;
import com.example.cyclemartberemake.repository.UserTrackingRepository;
import com.example.cyclemartberemake.service.BikePostService;
import com.example.cyclemartberemake.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import com.example.cyclemartberemake.entity.Users;
import com.example.cyclemartberemake.service.UserService;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
@Tag(name = "Admin Management", description = "APIs for admin operations")
public class AdminController {

    private final BikePostService bikePostService;
    private final PaymentService paymentService;
    private final UserService userService;
    private final UserTrackingRepository userTrackingRepository;

    // ================= USER MANAGEMENT =================

    @GetMapping("/users")
    @Operation(summary = "Get all users for admin")
    public ResponseEntity<Page<UserInfoResponseDTO>> getAllUsers(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir) {
        Sort.Direction direction = sortDir.equalsIgnoreCase("asc") ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(page, size, Sort.by(direction, sortBy));

        return ResponseEntity.ok(userService.getAllUsers(pageable));
    }

    @PutMapping("/users/{id}/ban")
    @Operation(summary = "Ban a user account")
    public ResponseEntity<UserInfoResponseDTO> banUser(
            @PathVariable Long id,
            @RequestParam(required = false) String reason) {
        return ResponseEntity.ok(userService.banUser(id, reason));
    }

    @PutMapping("/users/{id}/unban")
    @Operation(summary = "Unban a user account")
    public ResponseEntity<UserInfoResponseDTO> unbanUser(@PathVariable Long id) {
        return ResponseEntity.ok(userService.unbanUser(id));
    }

    // ================= BIKE POST MANAGEMENT =================

    @GetMapping("/posts")
    @Operation(summary = "Get all posts for admin (all statuses)")
    public Page<BikePostResponse> getAllPosts(
            @Parameter(description = "Page number (0-based)", example = "0") @RequestParam(defaultValue = "0") int page,

            @Parameter(description = "Page size", example = "20") @RequestParam(defaultValue = "20") int size,

            @Parameter(description = "Sort field: id, title, price, createdAt, updatedAt, postStatus, approvedAt, brand, city, year", example = "createdAt") @RequestParam(defaultValue = "createdAt") String sortBy,

            @Parameter(description = "Sort direction: asc or desc", example = "desc") @RequestParam(defaultValue = "desc") String sortDir) {
        // Validate sort field to prevent errors
        String validSortBy = validateSortField(sortBy);

        // Create sort direction
        Sort.Direction direction = sortDir.equalsIgnoreCase("asc") ? Sort.Direction.ASC : Sort.Direction.DESC;

        // Create pageable with validated parameters
        Pageable pageable = PageRequest.of(page, size, Sort.by(direction, validSortBy));

        return bikePostService.getAllForAdmin(pageable);
    }

    @PutMapping("/posts/{id}/approve")
    @Operation(summary = "Approve a bike post")
    public void approvePost(@PathVariable Long id) {
        bikePostService.approve(id);
    }

    @PutMapping("/posts/{id}/reject")
    @Operation(summary = "Reject a bike post")
    public void rejectPost(@PathVariable Long id, @RequestParam String reason) {
        bikePostService.reject(id, reason);
    }

    // ================= PAYMENT MANAGEMENT =================

    @GetMapping("/payments")
    @Operation(summary = "Get all payments for admin")
    public Page<PaymentResponse> getAllPayments(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sort,
            @RequestParam(defaultValue = "desc") String direction,
            @RequestParam(required = false) String status) {
        Sort.Direction sortDirection = direction.equalsIgnoreCase("asc") ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(page, size, Sort.by(sortDirection, sort));

        return paymentService.getAllPayments(status, pageable);
    }

    @GetMapping("/payments/statistics")
    @Operation(summary = "Get payment statistics")
    public Map<String, Object> getPaymentStatistics() {
        return paymentService.getPaymentStatistics();
    }

    // 🔥 NEW: Admin refund endpoint
    @PostMapping("/payments/{id}/refund")
    @Operation(summary = "Admin refund a payment")
    public ResponseEntity<?> adminRefundPayment(
            @PathVariable Long id,
            @RequestParam String reason) {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            Users admin = (Users) auth.getPrincipal();
            PaymentResponse response = paymentService.refundPayment(id, reason, (long) admin.getId());
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", e.getMessage()));
        }
    }

    @PostMapping("/payments/{id}/reconcile-refund")
    @Operation(summary = "Admin retries VNPay refund reconciliation")
    public ResponseEntity<?> reconcileRefund(
            @PathVariable Long id,
            @RequestParam(defaultValue = "Đối soát lại hoàn tiền VNPay") String reason) {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            Users admin = (Users) auth.getPrincipal();
            PaymentResponse response = paymentService.reconcileVNPayRefund(id, reason, (long) admin.getId());
            return ResponseEntity.ok(response);
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of(
                    "success", false,
                    "message", e.getMessage()));
        }
    }

    @PostMapping("/payments/{id}/release-escrow")
    @Operation(summary = "Admin releases escrow points to seller")
    public ResponseEntity<?> releaseEscrow(@PathVariable Long id, @RequestParam String note) {
        try {
            if (note == null || note.trim().isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "Vui lòng nhập ghi chú"));
            }
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            Users admin = (Users) auth.getPrincipal();
            return ResponseEntity.ok(paymentService.releaseEscrow(id, (long) admin.getId(), note));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/payments/{id}/refund-escrow")
    @Operation(summary = "Admin refunds escrow points to buyer")
    public ResponseEntity<?> refundEscrow(@PathVariable Long id, @RequestParam String note) {
        try {
            if (note == null || note.trim().isEmpty()) {
                return ResponseEntity.badRequest().body(Map.of("success", false, "message", "Vui lòng nhập ghi chú"));
            }
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            Users admin = (Users) auth.getPrincipal();
            return ResponseEntity.ok(paymentService.refundEscrow(id, (long) admin.getId(), note));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("success", false, "message", e.getMessage()));
        }
    }

    /**
     * Validate sort field to prevent "No property found" errors
     */
    private String validateSortField(String sortBy) {
        return switch (sortBy.toLowerCase()) {
            case "id" -> "id";
            case "title" -> "title";
            case "price" -> "price";
            case "createdat", "created_at" -> "createdAt";
            case "updatedat", "updated_at" -> "updatedAt";
            case "poststatus", "post_status" -> "postStatus";
            case "approvedat", "approved_at" -> "approvedAt";
            case "brand" -> "brand";
            case "city" -> "city";
            case "year" -> "year";
            default -> "createdAt"; // Default fallback
        };
    }

    @GetMapping("/users/{id}/tracking")
    @Operation(summary = "Get user activity logs")
    public ResponseEntity<Page<Map<String, Object>>> getUserLogs(
            @PathVariable Long id,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"));

        // Bóc tách dữ liệu an toàn ra Map để tránh lỗi vòng lặp JSON của Hibernate
        Page<Map<String, Object>> safeLogs = userTrackingRepository.findByUserId(id, pageable).map(log -> {
            Map<String, Object> map = new java.util.HashMap<>();
            map.put("id", log.getId());
            map.put("eventType", log.getEventType());
            map.put("location", log.getLocation());
            map.put("productId", log.getProductId());
            map.put("sellerId", log.getSeller() != null ? log.getSeller().getId() : null);
            map.put("createdAt", log.getCreatedAt());
            return map;
        });

        return ResponseEntity.ok(safeLogs);
    }

}
