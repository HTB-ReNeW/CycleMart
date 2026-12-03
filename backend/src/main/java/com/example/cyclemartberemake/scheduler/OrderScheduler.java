package com.example.cyclemartberemake.scheduler;

import com.example.cyclemartberemake.service.PaymentService;
import com.example.cyclemartberemake.service.PostPrioritySubscriptionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class OrderScheduler {

    private final PaymentService paymentService;
    private final PostPrioritySubscriptionService subscriptionService;

    /**
     * Chạy mỗi 1 phút:
     * - Tự động hủy đơn COD quá hạn seller chưa xác nhận
     * - Tự động giải phóng escrow cho đơn đã nhận hàng quá 7 ngày không có tranh chấp
     * - Dọn dẹp giao dịch PENDING quá hạn thanh toán (15 phút)
     */
    @Scheduled(fixedRate = 60000)
    public void processOrderDeadlines() {
        try {
            paymentService.autoCancelExpiredSellerConfirmations();
        } catch (Exception e) {
            log.error("Error during autoCancelExpiredSellerConfirmations", e);
        }

        try {
            paymentService.autoReleaseExpiredEscrows();
        } catch (Exception e) {
            log.error("Error during autoReleaseExpiredEscrows", e);
        }

        try {
            paymentService.cleanupExpiredPayments();
        } catch (Exception e) {
            log.error("Error during cleanupExpiredPayments", e);
        }
    }

    /**
     * Chạy mỗi 5 phút:
     * - Vô hiệu hóa gói ưu tiên đã hết hạn
     */
    @Scheduled(fixedRate = 300000)
    public void cleanupExpiredItems() {
        try {
            subscriptionService.expireExpiredSubscriptions();
        } catch (Exception e) {
            log.error("Error during expireExpiredSubscriptions", e);
        }
    }
}
