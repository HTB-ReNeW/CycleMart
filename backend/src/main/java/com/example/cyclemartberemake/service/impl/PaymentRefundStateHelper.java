package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.entity.*;
import com.example.cyclemartberemake.mapper.PaymentMapper;
import com.example.cyclemartberemake.repository.BikePostRepository;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.repository.PointTransactionRepository;
import com.example.cyclemartberemake.repository.UserRepository;
import com.example.cyclemartberemake.service.PaymentNotificationService;
import com.example.cyclemartberemake.service.RealtimeNotificationService;
import lombok.Builder;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * Tách các bước cập nhật DB của luồng hoàn tiền thành các transaction độc lập (REQUIRES_NEW)
 * để đảm bảo refundRequestId và trạng thái chờ đối soát được commit bền vững TRƯỚC KHI gọi HTTP tới VNPay.
 */
@Component
@RequiredArgsConstructor
public class PaymentRefundStateHelper {

    public static final String METHOD_VNPAY_GATEWAY = "VNPAY_GATEWAY";
    public static final String METHOD_CYCLEMART_POINTS = "CYCLEMART_POINTS";
    public static final String METHOD_VNPAY_PENDING_RECONCILIATION = "VNPAY_PENDING_RECONCILIATION";
    public static final String METHOD_VNPAY_REFUND_IN_PROGRESS = "VNPAY_REFUND_IN_PROGRESS";

    public enum ExternalRefundOutcome {
        SUCCESS,
        DEFINITE_REJECT,
        AMBIGUOUS_PENDING,
        NOT_APPLICABLE
    }

    @Getter
    @Builder
    public static class RefundPreparation {
        private final boolean completed;
        private final boolean retryReconciliation;
        private final PaymentResponse completedResponse;
        private final Payment paymentSnapshot;
        private final String adminEmail;
    }

    private final PaymentRepository paymentRepo;
    private final UserRepository userRepository;
    private final BikePostRepository bikePostRepository;
    private final PointTransactionRepository pointTransactionRepository;
    private final PaymentMapper paymentMapper;
    private final PaymentNotificationService notificationService;
    private final RealtimeNotificationService realtimeNotificationService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RefundPreparation prepareRefundAttempt(Long paymentId, String reason, Long adminId) {
        return prepareRefundAttempt(paymentId, reason, adminId, false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public RefundPreparation prepareRefundAttempt(Long paymentId, String reason, Long adminId, boolean allowReconcileInProgress) {
        Users admin = userRepository.findById(adminId)
                .orElseThrow(() -> new RuntimeException("Admin không tồn tại"));
        if (admin.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Chỉ Admin mới có quyền hoàn tiền");
        }

        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            throw new RuntimeException("Giao dịch này đã được hoàn tiền");
        }
        if (payment.getStatus() != PaymentStatus.SUCCESS) {
            throw new RuntimeException("Chỉ có thể hoàn tiền cho giao dịch thành công");
        }

        boolean isInProgress = METHOD_VNPAY_REFUND_IN_PROGRESS.equals(payment.getRefundMethod());
        boolean isPendingReconciliation = METHOD_VNPAY_PENDING_RECONCILIATION.equals(payment.getRefundMethod());
        boolean hasExistingRequestId = payment.getRefundRequestId() != null && !payment.getRefundRequestId().isBlank();

        // Endpoint đối soát chỉ được phép tra cứu một yêu cầu VNPay đã tồn tại; không được tạo refund mới.
        if (allowReconcileInProgress && (!hasExistingRequestId || (!isInProgress && !isPendingReconciliation)
                || payment.getType() == PaymentType.ORDER_PAYMENT || payment.getType() == PaymentType.ORDER_DEPOSIT)) {
            throw new RuntimeException("Chỉ có thể đối soát giao dịch VNPay đã có refundRequestId và đang chờ xử lý.");
        }

        if ((isInProgress || isPendingReconciliation) && !hasExistingRequestId) {
            throw new RuntimeException("Giao dịch đang chờ hoàn tiền nhưng thiếu refundRequestId; cần kiểm tra thủ công để tránh hoàn trùng.");
        }

        Users buyer = payment.getUser();
        LocalDateTime now = LocalDateTime.now();

        // Đơn mua xe / đặt cọc: bắt buộc hoàn từ escrow; chặn nếu escrow đã giải phóng cho seller
        if (payment.getType() == PaymentType.ORDER_PAYMENT || payment.getType() == PaymentType.ORDER_DEPOSIT) {
            if (payment.getReleasedAt() != null
                    || payment.getOrderStatus() == OrderStatus.COMPLETED
                    || payment.getEscrowPoints() == null
                    || payment.getEscrowPoints() <= 0) {
                throw new RuntimeException("Escrow của đơn hàng này đã được giải phóng cho người bán hoặc không còn số dư escrow; không thể hoàn tiền trực tiếp qua API này.");
            }

            long escrowAmt = payment.getEscrowPoints();
            long balanceAfter = (buyer.getPoint() != null ? buyer.getPoint().longValue() : 0L) + escrowAmt;
            buyer.setPoint((int) balanceAfter);
            userRepository.save(buyer);

            recordPointTransaction(buyer, payment, PointTransactionType.ESCROW_REFUND,
                    escrowAmt, balanceAfter,
                    "Hoàn điểm escrow vào ví CycleMart - đơn " + payment.getOrderId() + (reason != null ? ": " + reason : ""));

            payment.setEscrowPoints(0L);
            payment.setReleasedAt(now);
            payment.setOrderStatus(OrderStatus.CANCELLED);
            payment.setRefundMethod(METHOD_CYCLEMART_POINTS);
            payment.setMessage("Đã hoàn " + escrowAmt + " điểm vào ví CycleMart (có thể rút về ngân hàng)");

            if (payment.getBikePost() != null && payment.getBikePost().getPostStatus() == PostStatus.SOLD) {
                BikePost post = bikePostRepository.findByIdWithLock(payment.getBikePost().getId()).orElse(payment.getBikePost());
                if (post.getPostStatus() == PostStatus.SOLD) {
                    post.setPostStatus(PostStatus.APPROVED);
                    bikePostRepository.save(post);
                }
            }

            deductPointsEarnedSafely(payment, buyer);

            payment.setStatus(PaymentStatus.REFUNDED);
            payment.setRefundReason(reason);
            payment.setRefundedAt(now);
            payment.setRefundedBy(admin);
            paymentRepo.saveAndFlush(payment);

            notificationService.sendRefundNotificationEmail(payment);
            notificationService.sendRealTimeNotification(buyer.getId(),
                    "Giao dịch " + payment.getOrderId() + ": " + payment.getMessage(), "PAYMENT_REFUNDED");

            return RefundPreparation.builder()
                    .completed(true)
                    .completedResponse(paymentMapper.toResponse(payment))
                    .build();
        }

        boolean isStaleInProgress = isInProgress
                && (payment.getRefundAttemptLeaseUntil() == null || !payment.getRefundAttemptLeaseUntil().isAfter(now));
        if (isInProgress && !isStaleInProgress) {
            throw new RuntimeException("Giao dịch đang có yêu cầu hoàn tiền khác đang xử lý, vui lòng thử đối soát lại sau.");
        }

        boolean isRetryReconciliation = hasExistingRequestId
                && (isPendingReconciliation || isInProgress);
        if (!hasExistingRequestId) {
            payment.setRefundRequestId("REF_" + payment.getId() + "_" + System.currentTimeMillis());
        }

        payment.setRefundMethod(METHOD_VNPAY_REFUND_IN_PROGRESS);
        // Lease trong DB phối hợp các backend instance; inFlightExternalRefunds chỉ là tối ưu trong cùng JVM.
        payment.setRefundAttemptLeaseUntil(now.plusMinutes(2));
        payment.setRefundReason(reason);
        payment.setRefundedBy(admin);
        payment.setMessage("Đang xử lý/đối soát hoàn tiền VNPay...");
        Payment saved = paymentRepo.saveAndFlush(payment);

        // Tạo snapshot tách khỏi JPA persistence context trước khi ra khỏi transaction
        Payment snapshot = Payment.builder()
                .id(saved.getId())
                .orderId(saved.getOrderId())
                .amount(saved.getAmount())
                .momoTransId(saved.getMomoTransId())
                .vnpCreateDate(saved.getVnpCreateDate())
                .vnpPayDate(saved.getVnpPayDate())
                .refundRequestId(saved.getRefundRequestId())
                .refundMethod(saved.getRefundMethod())
                .build();

        return RefundPreparation.builder()
                .completed(false)
                .retryReconciliation(isRetryReconciliation)
                .paymentSnapshot(snapshot)
                .adminEmail(admin.getEmail())
                .build();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public PaymentResponse finalizeExternalRefund(Long paymentId, ExternalRefundOutcome outcome, String reason, Long adminId) {
        Users admin = userRepository.findById(adminId)
                .orElseThrow(() -> new RuntimeException("Admin không tồn tại"));
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            return paymentMapper.toResponse(payment);
        }

        if (outcome == ExternalRefundOutcome.AMBIGUOUS_PENDING) {
            payment.setRefundMethod(METHOD_VNPAY_PENDING_RECONCILIATION);
            payment.setRefundAttemptLeaseUntil(null);
            payment.setRefundReason(reason);
            payment.setRefundedBy(admin);
            payment.setMessage("Yêu cầu hoàn tiền VNPay đang chờ đối soát (mã 05/06 hoặc chưa rõ kết quả). Không tự động hoàn ví để tránh hoàn trùng.");
            paymentRepo.saveAndFlush(payment);
            return paymentMapper.toResponse(payment);
        }

        Users buyer = payment.getUser();
        LocalDateTime now = LocalDateTime.now();

        if (outcome == ExternalRefundOutcome.SUCCESS) {
            payment.setRefundMethod(METHOD_VNPAY_GATEWAY);
            payment.setMessage("Đã hoàn tiền qua cổng VNPay về tài khoản thanh toán");
        } else {
            long refundAmt = payment.getAmount() != null ? payment.getAmount() : 0L;
            if (refundAmt > 0) {
                long balanceAfter = (buyer.getPoint() != null ? buyer.getPoint().longValue() : 0L) + refundAmt;
                buyer.setPoint((int) balanceAfter);
                userRepository.save(buyer);

                recordPointTransaction(buyer, payment, PointTransactionType.ESCROW_REFUND,
                        refundAmt, balanceAfter,
                        "Hoàn tiền vào ví điểm CycleMart - đơn " + payment.getOrderId() + (reason != null ? ": " + reason : ""));
            }
            payment.setRefundMethod(METHOD_CYCLEMART_POINTS);
            payment.setMessage("Đã hoàn " + refundAmt + " điểm vào ví CycleMart (có thể rút về ngân hàng tại mục Điểm của tôi)");
        }

        if (payment.getOrderStatus() != null) {
            payment.setOrderStatus(OrderStatus.CANCELLED);
        }

        deductPointsEarnedSafely(payment, buyer);

        payment.setStatus(PaymentStatus.REFUNDED);
        payment.setRefundAttemptLeaseUntil(null);
        payment.setRefundReason(reason);
        payment.setRefundedAt(now);
        payment.setRefundedBy(admin);
        paymentRepo.saveAndFlush(payment);

        notificationService.sendRefundNotificationEmail(payment);
        notificationService.sendRealTimeNotification(buyer.getId(),
                "Giao dịch " + payment.getOrderId() + ": " + payment.getMessage(), "PAYMENT_REFUNDED");

        return paymentMapper.toResponse(payment);
    }

    private void deductPointsEarnedSafely(Payment payment, Users buyer) {
        if (payment.getPointsEarned() != null && payment.getPointsEarned() > 0) {
            int currentPts = buyer.getPoint() != null ? buyer.getPoint() : 0;
            int deduct = Math.min(currentPts, payment.getPointsEarned());
            if (deduct > 0) {
                buyer.setPoint(currentPts - deduct);
                userRepository.save(buyer);
            }
        }
    }

    private void recordPointTransaction(Users user, Payment payment, PointTransactionType type,
                                        long delta, long balanceAfter, String note) {
        PointTransaction tx = PointTransaction.builder()
                .user(user)
                .payment(payment)
                .type(type)
                .pointsDelta(delta)
                .balanceAfter(balanceAfter)
                .note(note)
                .build();
        pointTransactionRepository.save(tx);

        realtimeNotificationService.notifyPointsChange(user.getId(), delta, balanceAfter, note);
    }
}
