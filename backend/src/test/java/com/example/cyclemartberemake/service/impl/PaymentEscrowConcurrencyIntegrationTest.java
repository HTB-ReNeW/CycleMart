package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.entity.*;
import com.example.cyclemartberemake.repository.BikePostRepository;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.repository.PointTransactionRepository;
import com.example.cyclemartberemake.repository.UserRepository;
import com.example.cyclemartberemake.service.PaymentService;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:cyclemart_concurrency_test;MODE=MySQL;NON_KEYWORDS=YEAR;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false",
        "vnpay.tmnCode=TESTTMN",
        "vnpay.hashSecret=TEST_SECRET_KEY_FOR_INTEGRATION_TEST",
        "spring.mail.username=test@cyclemart.local",
        "spring.mail.password=test",
        "cloudinary.cloud-name=demo",
        "cloudinary.api-key=demo",
        "cloudinary.api-secret=demo"
})
class PaymentEscrowConcurrencyIntegrationTest {

    @MockBean
    private JavaMailSender javaMailSender;

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private BikePostRepository bikePostRepository;

    @Autowired
    private PointTransactionRepository pointTransactionRepository;

    private Users buyer;
    private Users seller;
    private Users admin;

    @BeforeEach
    void setupUsers() {
        pointTransactionRepository.deleteAll();
        paymentRepository.deleteAll();
        bikePostRepository.deleteAll();
        userRepository.deleteAll();

        buyer = userRepository.save(Users.builder()
                .email("buyer_conc@test.com").fullName("Buyer").passwordHash("hash")
                .role(Role.USER).status(UserStatus.ACTIVE).point(0).build());
        seller = userRepository.save(Users.builder()
                .email("seller_conc@test.com").fullName("Seller").passwordHash("hash")
                .role(Role.USER).status(UserStatus.ACTIVE).point(0).build());
        admin = userRepository.save(Users.builder()
                .email("admin_conc@test.com").fullName("Admin").passwordHash("hash")
                .role(Role.ADMIN).status(UserStatus.ACTIVE).point(0).build());
    }

    private Payment createEscrowedOrder(String orderId, long amount) {
        BikePost post = BikePost.builder()
                .title("Test Concurrency Bike")
                .description("Desc")
                .price((double) amount)
                .userId(seller.getId())
                .postStatus(PostStatus.SOLD)
                .isVerified(true)
                .isPriority(false)
                .isRequestedInspection(false)
                .viewCount(0)
                .build();
        post = bikePostRepository.save(post);
        post.setPostStatus(PostStatus.SOLD);
        post = bikePostRepository.save(post);

        return paymentRepository.save(Payment.builder()
                .user(buyer)
                .seller(seller)
                .bikePost(post)
                .orderId(orderId)
                .amount(amount)
                .description("Escrow test")
                .status(PaymentStatus.SUCCESS)
                .type(PaymentType.ORDER_PAYMENT)
                .orderStatus(OrderStatus.RETURN_REQUESTED)
                .escrowPoints(amount)
                .verifiedAtPurchase(true)
                .build());
    }

    @Test
    void concurrentRefundAndRelease_onRealDatabase_onlyOneShouldSucceed() throws Exception {
        Payment order = createEscrowedOrder("CONC_ORDER_1", 5_000_000L);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        List<String> successes = Collections.synchronizedList(new ArrayList<>());

        Future<?> f1 = pool.submit(() -> {
            ready.countDown();
            start.await();
            try {
                paymentService.refundPayment(order.getId(), "Concurrent refund", admin.getId());
                successes.add("REFUND");
            } catch (Throwable t) {
                errors.add(t);
            }
            return null;
        });

        Future<?> f2 = pool.submit(() -> {
            ready.countDown();
            start.await();
            try {
                paymentService.releaseEscrow(order.getId(), admin.getId(), "Concurrent release");
                successes.add("RELEASE");
            } catch (Throwable t) {
                errors.add(t);
            }
            return null;
        });

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        f1.get(15, TimeUnit.SECONDS);
        f2.get(15, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, successes.size(), "Exactly one operation must succeed; successes=" + successes);
        assertEquals(1, errors.size(), "The competing operation must fail; errors=" + errors);

        Users reloadedBuyer = userRepository.findById(buyer.getId()).orElseThrow();
        Users reloadedSeller = userRepository.findById(seller.getId()).orElseThrow();
        Payment reloadedOrder = paymentRepository.findById(order.getId()).orElseThrow();

        assertEquals(0L, reloadedOrder.getEscrowPoints());
        assertEquals(5_000_000, reloadedBuyer.getPoint() + reloadedSeller.getPoint(),
                "Total points across buyer and seller must never exceed original escrow");
    }

    @Test
    void concurrentDoubleRefund_onRealDatabase_onlyOneShouldSucceed() throws Exception {
        Payment order = createEscrowedOrder("CONC_ORDER_2", 3_000_000L);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Throwable> errors = Collections.synchronizedList(new ArrayList<>());
        List<String> successes = Collections.synchronizedList(new ArrayList<>());

        Runnable refundTask = () -> {
            ready.countDown();
            try {
                start.await();
                paymentService.refundPayment(order.getId(), "Double refund race", admin.getId());
                successes.add("REFUND");
            } catch (Throwable t) {
                errors.add(t);
            }
        };

        Future<?> f1 = pool.submit(refundTask);
        Future<?> f2 = pool.submit(refundTask);

        assertTrue(ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        f1.get(15, TimeUnit.SECONDS);
        f2.get(15, TimeUnit.SECONDS);
        pool.shutdown();

        assertEquals(1, successes.size());
        assertEquals(1, errors.size());

        Users reloadedBuyer = userRepository.findById(buyer.getId()).orElseThrow();
        assertEquals(3_000_000, reloadedBuyer.getPoint());
    }

    @Test
    void stuckInProgressRefund_shouldBeDiscoverableAndRecoverableOnRealDatabase() throws Exception {
        Payment stuckPkg = Payment.builder()
                .orderId("CONC_STUCK_1")
                .type(PaymentType.PRIORITY_PACKAGE)
                .status(PaymentStatus.SUCCESS)
                .amount(150_000L)
                .description("Stuck VNPay package refund")
                .user(buyer)
                .momoTransId("14007777")
                .vnpCreateDate("20261201100000")
                .refundMethod(PaymentRefundStateHelper.METHOD_VNPAY_REFUND_IN_PROGRESS)
                .refundRequestId("REF_DB_STUCK_1")
                .build();
        stuckPkg = paymentRepository.saveAndFlush(stuckPkg);

        // Older pending-reconciliation row remains discoverable via DB filter even with newer SUCCESS rows
        for (int i = 0; i < 3; i++) {
            paymentRepository.saveAndFlush(Payment.builder()
                    .orderId("CONC_OTHER_" + i)
                    .type(PaymentType.PRIORITY_PACKAGE)
                    .status(PaymentStatus.SUCCESS)
                    .amount(50_000L)
                    .description("Other package " + i)
                    .user(buyer)
                    .build());
        }

        Page<PaymentResponse> recPage = paymentService.getAllPayments("PENDING_RECONCILIATION", PageRequest.of(0, 1));
        assertEquals(1, recPage.getTotalElements());
        assertEquals("CONC_STUCK_1", recPage.getContent().get(0).getOrderId());

        Map<String, Object> stats = paymentService.getPaymentStatistics();
        assertEquals(1L, ((Number) stats.get("pendingReconciliationPayments")).longValue());

        // Normal refund blocks fresh IN_PROGRESS
        final Long stuckId = stuckPkg.getId();
        assertThrows(RuntimeException.class, () -> paymentService.refundPayment(stuckId, "Normal retry", admin.getId()));

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Object oldApiUrl = ReflectionTestUtils.getField(paymentService, "vnpayApiQueryUrl");
        try {
            server.createContext("/query", exchange -> {
                JsonObject res = new JsonObject();
                res.addProperty("vnp_ResponseId", "RESP_DB_1");
                res.addProperty("vnp_Command", "querydr");
                res.addProperty("vnp_ResponseCode", "00");
                res.addProperty("vnp_Message", "Success");
                res.addProperty("vnp_TmnCode", "TESTTMN");
                res.addProperty("vnp_TxnRef", "CONC_STUCK_1");
                res.addProperty("vnp_Amount", "15000000");
                res.addProperty("vnp_BankCode", "NCB");
                res.addProperty("vnp_PayDate", "20261201100500");
                res.addProperty("vnp_TransactionNo", "14007777");
                res.addProperty("vnp_TransactionType", "02");
                res.addProperty("vnp_TransactionStatus", "00");
                res.addProperty("vnp_OrderInfo", "Recovered");
                try {
                    String data = String.join("|",
                            "RESP_DB_1", "querydr", "00", "Success", "TESTTMN", "CONC_STUCK_1",
                            "15000000", "NCB", "20261201100500", "14007777", "02", "00", "Recovered", "", "");
                    Mac mac = Mac.getInstance("HmacSHA512");
                    mac.init(new SecretKeySpec("TEST_SECRET_KEY_FOR_INTEGRATION_TEST".getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
                    byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
                    StringBuilder hex = new StringBuilder();
                    for (byte b : raw) hex.append(String.format("%02x", b));
                    res.addProperty("vnp_SecureHash", hex.toString());
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
                byte[] out = res.toString().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, out.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(out);
                }
            });
            server.start();
            ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/query");

            PaymentResponse recovered = paymentService.reconcileVNPayRefund(stuckId, "Reconcile after restart", admin.getId());
            assertEquals(PaymentStatus.REFUNDED, recovered.getStatus());
            assertEquals("REF_DB_STUCK_1", recovered.getRefundRequestId());
            assertEquals(PaymentRefundStateHelper.METHOD_VNPAY_GATEWAY, recovered.getRefundMethod());
        } finally {
            server.stop(0);
            ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl", oldApiUrl);
        }
    }
}
