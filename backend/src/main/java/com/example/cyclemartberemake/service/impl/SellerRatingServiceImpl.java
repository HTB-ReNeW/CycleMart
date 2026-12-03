package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.request.SellerRatingRequest;
import com.example.cyclemartberemake.dto.response.SellerInfoResponse;
import com.example.cyclemartberemake.dto.response.SellerRatingResponse;
import com.example.cyclemartberemake.entity.OrderStatus;
import com.example.cyclemartberemake.entity.Payment;
import com.example.cyclemartberemake.entity.PaymentStatus;
import com.example.cyclemartberemake.entity.PaymentType;
import com.example.cyclemartberemake.entity.PointTransaction;
import com.example.cyclemartberemake.entity.PointTransactionType;
import com.example.cyclemartberemake.entity.SellerRating;
import com.example.cyclemartberemake.entity.Users;
import com.example.cyclemartberemake.mapper.SellerRatingMapper;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.repository.PointTransactionRepository;
import com.example.cyclemartberemake.repository.SellerRatingRepository;
import com.example.cyclemartberemake.repository.UserRepository;
import com.example.cyclemartberemake.service.RealtimeNotificationService;
import com.example.cyclemartberemake.service.SellerRatingService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class SellerRatingServiceImpl implements SellerRatingService {

    private final SellerRatingRepository sellerRatingRepository;
    private final PaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final SellerRatingMapper sellerRatingMapper;
    private final PointTransactionRepository pointTransactionRepository;
    private final RealtimeNotificationService realtimeNotificationService;

    @Override
    @Transactional
    public SellerRatingResponse createSellerRating(Long buyerId, SellerRatingRequest request) {
        Payment payment = paymentRepository.findByIdWithLock(request.getPaymentId())
                .orElseThrow(() -> new RuntimeException("Đơn hàng không tồn tại"));

        if (!payment.getUser().getId().equals(buyerId)) {
            throw new RuntimeException("Bạn không phải người mua của đơn hàng này");
        }

        // Chỉ cho phép đánh giá từ giao dịch mua/cọc xe (online hoặc COD)
        if (payment.getType() != PaymentType.ORDER_PAYMENT
                && payment.getType() != PaymentType.DIRECT_PAYMENT
                && payment.getType() != PaymentType.ORDER_DEPOSIT) {
            throw new RuntimeException("Chỉ có thể đánh giá từ đơn mua xe");
        }

        // Chỉ cho phép đánh giá sau khi đã nhận hàng
        if (payment.getOrderStatus() != OrderStatus.DELIVERED && payment.getOrderStatus() != OrderStatus.COMPLETED) {
            throw new RuntimeException("Chỉ được đánh giá sau khi xác nhận đã nhận hàng");
        }

        if (payment.getSeller() == null || !payment.getSeller().getId().equals(request.getSellerId())) {
            throw new RuntimeException("Người bán không khớp với đơn hàng");
        }

        Users seller = userRepository.findById(request.getSellerId())
                .orElseThrow(() -> new RuntimeException("Người bán không tồn tại"));

        Users buyer = userRepository.findById(buyerId)
                .orElseThrow(() -> new RuntimeException("Người mua không tồn tại"));

        if (buyerId.equals(request.getSellerId())) {
            throw new RuntimeException("Bạn không thể đánh giá chính mình");
        }

        if (sellerRatingRepository.existsByPaymentId(request.getPaymentId())) {
            throw new RuntimeException("Đơn hàng này đã được đánh giá, không thể chỉnh sửa");
        }

        Optional<SellerRating> existingRating = sellerRatingRepository
                .findTopBySeller_IdAndBuyer_IdOrderByCreatedAtDesc(request.getSellerId(), buyerId);

        if (existingRating.isPresent()) {
            sellerRatingRepository.delete(existingRating.get());
            sellerRatingRepository.flush();
        }

        SellerRating rating = SellerRating.builder()
                .seller(seller)
                .buyer(buyer)
                .bikePost(payment.getBikePost())
                .payment(payment)
                .score(request.getScore())
                .comment(request.getComment())
                .build();

        SellerRating saved = sellerRatingRepository.save(rating);

        updateSellerRatingInfo(seller);

        // Xử lý hoàn tất đơn hàng và giải phóng escrow (kèm lịch sử điểm)
        if (payment.getType() == PaymentType.DIRECT_PAYMENT) {
            if (payment.getOrderStatus() != OrderStatus.COMPLETED) {
                payment.setOrderStatus(OrderStatus.COMPLETED);
                payment.setCompletedAt(LocalDateTime.now());
                paymentRepository.save(payment);
            }
        } else if (payment.getType() == PaymentType.ORDER_PAYMENT
                || payment.getType() == PaymentType.ORDER_DEPOSIT) {
            Long escrowAmt = payment.getEscrowPoints();
            if (escrowAmt != null && escrowAmt > 0 && payment.getReleasedAt() == null && payment.getStatus() != PaymentStatus.REFUNDED) {
                long sellerBalanceAfter = (seller.getPoint() != null ? seller.getPoint().longValue() : 0L) + escrowAmt;
                seller.setPoint((int) sellerBalanceAfter);
                userRepository.save(seller);

                String note = "Giải phóng escrow khi người mua đánh giá - đơn " + payment.getOrderId();
                pointTransactionRepository.save(PointTransaction.builder()
                        .user(seller)
                        .payment(payment)
                        .type(PointTransactionType.ESCROW_RELEASE)
                        .pointsDelta(escrowAmt)
                        .balanceAfter(sellerBalanceAfter)
                        .note(note)
                        .build());

                realtimeNotificationService.notifyPointsChange(seller.getId(), escrowAmt, sellerBalanceAfter, note);

                LocalDateTime now = LocalDateTime.now();
                payment.setEscrowPoints(0L);
                payment.setReleasedAt(now);
                payment.setOrderStatus(OrderStatus.COMPLETED);
                payment.setCompletedAt(now);
                paymentRepository.save(payment);
            } else if (payment.getOrderStatus() == OrderStatus.DELIVERED) {
                payment.setOrderStatus(OrderStatus.COMPLETED);
                payment.setCompletedAt(LocalDateTime.now());
                paymentRepository.save(payment);
            }
        }

        return sellerRatingMapper.toResponse(saved);
    }

    @Override
    public Page<SellerRatingResponse> getSellerRatings(Long sellerId, Pageable pageable) {
        if (!userRepository.existsById(sellerId)) {
            throw new RuntimeException("Người bán không tồn tại");
        }

        Page<SellerRating> ratings = sellerRatingRepository.findBySeller_Id(sellerId, pageable);
        List<SellerRatingResponse> responses = sellerRatingMapper.toResponseList(ratings.getContent());
        return new PageImpl<>(responses, pageable, ratings.getTotalElements());
    }

    @Override
    public SellerRatingResponse getSellerRatingByBuyer(Long sellerId, Long buyerId) {
        SellerRating rating = sellerRatingRepository.findTopBySeller_IdAndBuyer_IdOrderByCreatedAtDesc(sellerId, buyerId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đánh giá"));
        return sellerRatingMapper.toResponse(rating);
    }

    @Override
    @Transactional
    public void deleteSellerRating(Long ratingId, Long buyerId) {
        SellerRating rating = sellerRatingRepository.findById(ratingId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đánh giá"));

        if (!rating.getBuyer().getId().equals(buyerId)) {
            throw new RuntimeException("Bạn không có quyền xóa đánh giá này");
        }

        sellerRatingRepository.delete(rating);

        Users seller = rating.getSeller();
        updateSellerRatingInfo(seller);
    }

    @Override
    public Page<SellerRatingResponse> getMySellerRatings(Long buyerId, Pageable pageable) {
        Page<SellerRating> ratings = sellerRatingRepository.findByBuyer_Id(buyerId, pageable);
        List<SellerRatingResponse> responses = sellerRatingMapper.toResponseList(ratings.getContent());
        return new PageImpl<>(responses, pageable, ratings.getTotalElements());
    }

    @Override
    public SellerInfoResponse getSellerInfo(Long sellerId) {
        Users seller = userRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Người bán không tồn tại"));

        Double averageScore = sellerRatingRepository.getAverageScoreBySellerId(sellerId);
        long totalRatings = sellerRatingRepository.countBySeller_Id(sellerId);

        return SellerInfoResponse.builder()
                .sellerId(sellerId)
                .sellerName(seller.getFullName())
                .sellerEmail(seller.getEmail())
                .averageScore(averageScore != null ? Math.round(averageScore * 100.0) / 100.0 : 0.0)
                .totalRatings(totalRatings)
                .build();
    }

    private void updateSellerRatingInfo(Users seller) {
        Double averageScore = sellerRatingRepository.getAverageScoreBySellerId(seller.getId());
        long totalRatings = sellerRatingRepository.countBySeller_Id(seller.getId());

        seller.setSellerRating(averageScore != null ? Math.round(averageScore * 100.0) / 100.0 : 0.0);
        seller.setSellerReviewCount(totalRatings);

        userRepository.save(seller);
    }
}
