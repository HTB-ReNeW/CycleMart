package com.example.cyclemartberemake.repository;

import com.example.cyclemartberemake.entity.Payment;
import com.example.cyclemartberemake.entity.PaymentStatus;
import com.example.cyclemartberemake.entity.PaymentType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByOrderId(String orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.id = :id")
    Optional<Payment> findByIdWithLock(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.orderId = :orderId")
    Optional<Payment> findByOrderIdWithLock(@Param("orderId") String orderId);

    @Query("SELECT p FROM Payment p WHERE p.user.id = :userId ORDER BY p.createdAt DESC")
    Page<Payment> findByUserIdOrderByCreatedAtDesc(@Param("userId") Long userId, Pageable pageable);

    @Query("SELECT p FROM Payment p WHERE p.user.id = :userId AND p.type IN :types ORDER BY p.createdAt DESC")
    Page<Payment> findByUserIdAndTypeInOrderByCreatedAtDesc(@Param("userId") Long userId,
            @Param("types") List<PaymentType> types, Pageable pageable);

    @Query("SELECT p FROM Payment p WHERE p.user.id = :userId AND p.status = :status ORDER BY p.createdAt DESC")
    Page<Payment> findByUserIdAndStatusOrderByCreatedAtDesc(@Param("userId") Long userId,
            @Param("status") PaymentStatus status, Pageable pageable);

    @Query("SELECT p FROM Payment p WHERE p.user.id = :userId AND p.status = :status AND p.type IN :types ORDER BY p.createdAt DESC")
    Page<Payment> findByUserIdAndStatusAndTypeInOrderByCreatedAtDesc(@Param("userId") Long userId,
            @Param("status") PaymentStatus status, @Param("types") List<PaymentType> types, Pageable pageable);

    @Query("SELECT COUNT(p) FROM Payment p WHERE p.status = :status")
    long countByStatus(@Param("status") PaymentStatus status);

    Page<Payment> findByStatus(PaymentStatus status, Pageable pageable);

    @Query("SELECT p FROM Payment p WHERE p.refundMethod IN :methods")
    Page<Payment> findByRefundMethodIn(@Param("methods") List<String> methods, Pageable pageable);

    long countByRefundMethodIn(List<String> methods);

    @Query("SELECT SUM(p.amount) FROM Payment p WHERE p.status = 'SUCCESS' AND p.createdAt >= :startDate")
    Long getTotalSuccessAmountSince(@Param("startDate") LocalDateTime startDate);

    @Query("SELECT p FROM Payment p WHERE p.status = 'PENDING' AND p.createdAt < :expiredTime")
    List<Payment> findExpiredPendingPayments(@Param("expiredTime") LocalDateTime expiredTime);

    @Query(value = "SELECT * FROM payments WHERE (reference_id = :bikeId OR bike_post_id = :bikeId) AND status = 'SUCCESS' ORDER BY created_at DESC LIMIT 1", nativeQuery = true)
    Optional<Payment> findSuccessfulPaymentForBike(@Param("bikeId") Long bikeId);

    @Query("SELECT p FROM Payment p WHERE p.bikePost.user.id = :sellerId AND p.type IN (com.example.cyclemartberemake.entity.PaymentType.ORDER_PAYMENT, com.example.cyclemartberemake.entity.PaymentType.DIRECT_PAYMENT, com.example.cyclemartberemake.entity.PaymentType.ORDER_DEPOSIT) ORDER BY p.createdAt DESC")
    Page<Payment> findBySellerIdOrderByCreatedAtDesc(@Param("sellerId") Long sellerId, Pageable pageable);

    @Modifying
    @Query("UPDATE Payment p SET p.bikePost = null WHERE p.bikePost.id = :postId")
    void detachBikePost(@Param("postId") Long postId);

    boolean existsByBikePostIdAndTypeInAndStatus(Long bikePostId, List<PaymentType> types, PaymentStatus status);

    Optional<Payment> findFirstByReferenceIdAndTypeAndStatus(Long referenceId, PaymentType type, PaymentStatus status);

    // Kiểm tra xe đang có đơn mua/cọc thành công hoặc đang được giữ chỗ thanh toán/chờ seller xác nhận
    @Query("SELECT COUNT(p) > 0 FROM Payment p WHERE p.bikePost.id = :bikePostId " +
           "AND p.type IN :types " +
           "AND (p.status = com.example.cyclemartberemake.entity.PaymentStatus.SUCCESS " +
           "  OR (p.status = com.example.cyclemartberemake.entity.PaymentStatus.PENDING " +
           "      AND ((p.orderStatus = com.example.cyclemartberemake.entity.OrderStatus.PENDING_SELLER_CONFIRMATION AND (p.sellerConfirmationDeadline IS NULL OR p.sellerConfirmationDeadline >= :now)) " +
           "        OR (p.orderStatus = com.example.cyclemartberemake.entity.OrderStatus.PENDING_PAYMENT AND p.createdAt >= :activePendingCutoff))))")
    boolean existsActivePurchaseOrderForBike(@Param("bikePostId") Long bikePostId,
            @Param("types") List<PaymentType> types,
            @Param("activePendingCutoff") LocalDateTime activePendingCutoff,
            @Param("now") LocalDateTime now);

    // Tìm các đơn COD đã quá deadline mà seller chưa phản hồi
    @Query("SELECT p FROM Payment p WHERE p.orderStatus = com.example.cyclemartberemake.entity.OrderStatus.PENDING_SELLER_CONFIRMATION AND p.sellerConfirmationDeadline < :now")
    List<Payment> findExpiredSellerConfirmations(@Param("now") LocalDateTime now);

    // Tìm các đơn đã nhận hàng quá 7 ngày (autoReleaseAt <= now) và chưa giải phóng escrow
    @Query("SELECT p FROM Payment p WHERE p.orderStatus = com.example.cyclemartberemake.entity.OrderStatus.DELIVERED " +
           "AND p.type IN (com.example.cyclemartberemake.entity.PaymentType.ORDER_PAYMENT, com.example.cyclemartberemake.entity.PaymentType.ORDER_DEPOSIT) " +
           "AND p.releasedAt IS NULL AND p.escrowPoints IS NOT NULL AND p.escrowPoints > 0 " +
           "AND p.autoReleaseAt IS NOT NULL AND p.autoReleaseAt <= :now")
    List<Payment> findOrdersReadyForAutoRelease(@Param("now") LocalDateTime now);

    // Đếm số lần seller từ chối trong tháng hiện tại
    @Query("SELECT COUNT(p) FROM Payment p WHERE p.seller.id = :sellerId AND p.sellerRejectionReason IS NOT NULL AND p.updatedAt >= :startOfMonth")
    long countSellerRejectionsThisMonth(@Param("sellerId") Long sellerId, @Param("startOfMonth") LocalDateTime startOfMonth);
}
