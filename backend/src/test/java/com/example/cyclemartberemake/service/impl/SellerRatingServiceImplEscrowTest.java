package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.request.SellerRatingRequest;
import com.example.cyclemartberemake.dto.response.SellerRatingResponse;
import com.example.cyclemartberemake.entity.*;
import com.example.cyclemartberemake.mapper.SellerRatingMapper;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.repository.PointTransactionRepository;
import com.example.cyclemartberemake.repository.SellerRatingRepository;
import com.example.cyclemartberemake.repository.UserRepository;
import com.example.cyclemartberemake.service.RealtimeNotificationService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SellerRatingServiceImplEscrowTest {

    @Mock private SellerRatingRepository sellerRatingRepository;
    @Mock private PaymentRepository paymentRepository;
    @Mock private UserRepository userRepository;
    @Mock private SellerRatingMapper sellerRatingMapper;
    @Mock private PointTransactionRepository pointTransactionRepository;
    @Mock private RealtimeNotificationService realtimeNotificationService;

    @InjectMocks
    private SellerRatingServiceImpl sellerRatingService;

    @Test
    void createSellerRating_shouldReleaseEscrowAndRecordPointTransaction() {
        Users buyer = Users.builder().id(1L).fullName("Buyer").point(0).build();
        Users seller = Users.builder().id(2L).fullName("Seller").point(100_000).build();
        BikePost post = BikePost.builder().id(10L).title("Bike").user(seller).userId(2L).build();
        Payment payment = Payment.builder()
                .id(55L)
                .orderId("ORDER_55")
                .user(buyer)
                .seller(seller)
                .bikePost(post)
                .type(PaymentType.ORDER_PAYMENT)
                .orderStatus(OrderStatus.DELIVERED)
                .escrowPoints(2_000_000L)
                .build();

        SellerRatingRequest request = new SellerRatingRequest();
        request.setPaymentId(55L);
        request.setSellerId(2L);
        request.setScore(5);
        request.setComment("Xe dep");

        when(paymentRepository.findByIdWithLock(55L)).thenReturn(Optional.of(payment));
        when(userRepository.findById(2L)).thenReturn(Optional.of(seller));
        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        when(sellerRatingRepository.existsByPaymentId(55L)).thenReturn(false);
        when(sellerRatingRepository.findTopBySeller_IdAndBuyer_IdOrderByCreatedAtDesc(2L, 1L)).thenReturn(Optional.empty());
        when(sellerRatingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(sellerRatingRepository.getAverageScoreBySellerId(2L)).thenReturn(5.0);
        when(sellerRatingRepository.countBySeller_Id(2L)).thenReturn(1L);
        when(sellerRatingMapper.toResponse(any())).thenReturn(SellerRatingResponse.builder().score(5).build());

        SellerRatingResponse response = sellerRatingService.createSellerRating(1L, request);

        assertEquals(5, response.getScore());
        assertEquals(2_100_000, seller.getPoint());
        assertEquals(0L, payment.getEscrowPoints());
        assertEquals(OrderStatus.COMPLETED, payment.getOrderStatus());
        assertNotNull(payment.getReleasedAt());

        verify(pointTransactionRepository).save(argThat(tx ->
                tx.getType() == PointTransactionType.ESCROW_RELEASE
                        && tx.getPointsDelta() == 2_000_000L
                        && tx.getBalanceAfter() == 2_100_000L
                        && tx.getUser().getId().equals(2L)));
        verify(realtimeNotificationService).notifyPointsChange(eq(2L), eq(2_000_000L), eq(2_100_000L), anyString());
    }
}
