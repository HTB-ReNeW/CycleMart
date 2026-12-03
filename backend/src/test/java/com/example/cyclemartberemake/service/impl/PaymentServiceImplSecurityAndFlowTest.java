package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.request.CreatePaymentRequest;
import com.example.cyclemartberemake.dto.response.CreatePaymentResponse;
import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.entity.*;
import com.example.cyclemartberemake.mapper.PaymentMapper;
import com.example.cyclemartberemake.repository.*;
import com.example.cyclemartberemake.service.PaymentNotificationService;
import com.example.cyclemartberemake.service.RealtimeNotificationService;
import com.example.cyclemartberemake.service.UserNotificationService;
import com.example.cyclemartberemake.service.UserService;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceImplSecurityAndFlowTest {

    @Mock private PaymentRepository paymentRepo;
    @Mock private UserRepository userRepository;
    @Mock private BikePostRepository bikePostRepository;
    @Mock private UserService userService;
    @Mock private PaymentMapper paymentMapper;
    @Mock private PaymentNotificationService notificationService;
    @Mock private PostPrioritySubscriptionRepository subscriptionRepository;
    @Mock private InspectionRepository inspectionRepository;
    @Mock private PointTransactionRepository pointTransactionRepository;
    @Mock private RealtimeNotificationService realtimeNotificationService;
    @Mock private SellerRatingRepository sellerRatingRepository;
    @Mock private UserNotificationService userNotificationService;
    @Mock private DisputeRepository disputeRepository;

    private PaymentRefundStateHelper refundStateHelper;
    private PaymentServiceImpl paymentService;
    private HttpServer mockVnpayServer;

    private static final String TEST_SECRET = "TEST_VNPAY_SECRET_KEY_123456";
    private static final String TEST_TMN = "TESTTMN";

    private Users buyer;
    private Users seller;
    private Users admin;
    private Users stranger;
    private BikePost verifiedBike;

    @BeforeEach
    void setUp() {
        refundStateHelper = new PaymentRefundStateHelper(
                paymentRepo, userRepository, bikePostRepository,
                pointTransactionRepository, paymentMapper,
                notificationService, realtimeNotificationService
        );
        paymentService = new PaymentServiceImpl(
                paymentRepo, userRepository, bikePostRepository, userService,
                paymentMapper, notificationService, subscriptionRepository,
                inspectionRepository, pointTransactionRepository,
                realtimeNotificationService, sellerRatingRepository,
                userNotificationService, disputeRepository, refundStateHelper
        );
        ReflectionTestUtils.setField(paymentService, "vnpayTmnCode", TEST_TMN);
        ReflectionTestUtils.setField(paymentService, "vnpayHashSecret", TEST_SECRET);
        ReflectionTestUtils.setField(paymentService, "vnpayApiUrl", "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html");
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl", "https://sandbox.vnpayment.vn/merchant_webapi/api/transaction");
        ReflectionTestUtils.setField(paymentService, "vnpayReturnUrl", "http://localhost:5173/payment-callback");
        ReflectionTestUtils.setField(paymentService, "vnpayIpnUrl", "http://localhost:8080/api/v1/payments/vnpay/ipn");
        ReflectionTestUtils.setField(paymentService, "appPaymentMock", false);
        ReflectionTestUtils.setField(paymentService, "pendingPaymentTimeoutMinutes", 15L);
        ReflectionTestUtils.setField(paymentService, "codConfirmationTimeoutMinutes", 1440L);

        buyer = Users.builder().id(1L).email("buyer@test.com").fullName("Buyer").role(Role.USER).point(0).build();
        seller = Users.builder().id(2L).email("seller@test.com").fullName("Seller").role(Role.USER).point(0).build();
        admin = Users.builder().id(3L).email("admin@test.com").fullName("Admin").role(Role.ADMIN).point(0).build();
        stranger = Users.builder().id(4L).email("stranger@test.com").fullName("Stranger").role(Role.USER).point(0).build();

        verifiedBike = BikePost.builder()
                .id(100L)
                .title("Giant TCR")
                .price(15_000_000.0)
                .userId(2L)
                .user(seller)
                .postStatus(PostStatus.APPROVED)
                .isVerified(true)
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (mockVnpayServer != null) {
            mockVnpayServer.stop(0);
            mockVnpayServer = null;
        }
    }

    private void authenticateAs(Users user) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(user, null, List.of())
        );
    }

    private String hmac(String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA512");
        mac.init(new SecretKeySpec(TEST_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA512"));
        byte[] raw = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : raw) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private String signParams(Map<String, String> params) throws Exception {
        List<String> keys = new ArrayList<>(params.keySet());
        Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (String k : keys) {
            if ("vnp_SecureHash".equals(k) || "vnp_SecureHashType".equals(k)) continue;
            String v = params.get(k);
            if (v != null && !v.isEmpty()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(k, StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(v, StandardCharsets.UTF_8));
            }
        }
        return hmac(sb.toString());
    }

    private String signApiResponse(JsonObject json) throws Exception {
        List<String> fields = new ArrayList<>(List.of(
                "vnp_ResponseId", "vnp_Command", "vnp_ResponseCode", "vnp_Message",
                "vnp_TmnCode", "vnp_TxnRef", "vnp_Amount", "vnp_BankCode",
                "vnp_PayDate", "vnp_TransactionNo", "vnp_TransactionType",
                "vnp_TransactionStatus", "vnp_OrderInfo"
        ));
        if (json.has("vnp_Command") && "querydr".equalsIgnoreCase(json.get("vnp_Command").getAsString())) {
            fields.add("vnp_PromotionCode");
            fields.add("vnp_PromotionAmount");
        }
        List<String> parts = new ArrayList<>();
        for (String f : fields) {
            parts.add(json.has(f) && !json.get(f).isJsonNull() ? json.get(f).getAsString() : "");
        }
        return hmac(String.join("|", parts));
    }

    private void setupMockPaymentRepoForRefund(Payment p) {
        when(userRepository.findById(3L)).thenReturn(Optional.of(admin));
        when(paymentRepo.findByIdWithLock(p.getId())).thenReturn(Optional.of(p));
        when(paymentRepo.saveAndFlush(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(paymentMapper.toResponse(any(Payment.class))).thenAnswer(inv -> {
            Payment src = inv.getArgument(0);
            return PaymentResponse.builder()
                    .id(src.getId())
                    .orderId(src.getOrderId())
                    .status(src.getStatus())
                    .refundMethod(src.getRefundMethod())
                    .refundRequestId(src.getRefundRequestId())
                    .message(src.getMessage())
                    .build();
        });
    }

    @Test
    void vnpayCallback_shouldRejectMockOrInvalidSignature() {
        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", "ORDER_1");
        params.put("vnp_Amount", "1500000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_SecureHash", "mock_hash_test");

        assertThrows(SecurityException.class, () -> paymentService.handleVNPayReturn(params));
        assertThrows(SecurityException.class, () -> paymentService.handleVNPayIPN(params));
        verify(paymentRepo, never()).save(any());
    }

    @Test
    void vnpayCallback_shouldRequireMandatoryFields() throws Exception {
        Map<String, String> missingTmn = new HashMap<>();
        missingTmn.put("vnp_TxnRef", "ORDER_10");
        missingTmn.put("vnp_Amount", "1500000000");
        missingTmn.put("vnp_ResponseCode", "00");
        missingTmn.put("vnp_TransactionStatus", "00");
        missingTmn.put("vnp_CurrCode", "VND");
        missingTmn.put("vnp_SecureHash", signParams(missingTmn));
        assertThrows(RuntimeException.class, () -> paymentService.handleVNPayReturn(missingTmn));

        Map<String, String> missingTxnStatus = new HashMap<>();
        missingTxnStatus.put("vnp_TxnRef", "ORDER_10");
        missingTxnStatus.put("vnp_Amount", "1500000000");
        missingTxnStatus.put("vnp_ResponseCode", "00");
        missingTxnStatus.put("vnp_CurrCode", "VND");
        missingTxnStatus.put("vnp_TmnCode", TEST_TMN);
        missingTxnStatus.put("vnp_SecureHash", signParams(missingTxnStatus));
        assertThrows(RuntimeException.class, () -> paymentService.handleVNPayReturn(missingTxnStatus));
    }

    @Test
    void vnpayCallback_shouldRejectAmountMismatchEvenWithValidSignature() throws Exception {
        Payment pending = Payment.builder()
                .id(10L).orderId("ORDER_10").amount(15_000_000L).user(buyer).seller(seller)
                .bikePost(verifiedBike).status(PaymentStatus.PENDING).type(PaymentType.ORDER_PAYMENT)
                .referenceId(100L).orderStatus(OrderStatus.PENDING_PAYMENT).build();

        when(paymentRepo.findByOrderIdWithLock("ORDER_10")).thenReturn(Optional.of(pending));

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", "ORDER_10");
        params.put("vnp_Amount", "1000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionStatus", "00");
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TmnCode", TEST_TMN);
        params.put("vnp_SecureHash", signParams(params));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.handleVNPayIPN(params));
        assertTrue(ex.getMessage().contains("không khớp"));
        assertEquals(PaymentStatus.PENDING, pending.getStatus());
    }

    @Test
    void vnpayCallback_validSignatureShouldMarkOrderSuccessAndSoldAndHoldEscrow() throws Exception {
        Payment pending = Payment.builder()
                .id(11L).orderId("ORDER_11").amount(15_000_000L).user(buyer).seller(seller)
                .bikePost(verifiedBike).status(PaymentStatus.PENDING).type(PaymentType.ORDER_PAYMENT)
                .referenceId(100L).orderStatus(OrderStatus.PENDING_PAYMENT).build();

        when(paymentRepo.findByOrderIdWithLock("ORDER_11")).thenReturn(Optional.of(pending));
        when(bikePostRepository.findByIdWithLock(100L)).thenReturn(Optional.of(verifiedBike));

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", "ORDER_11");
        params.put("vnp_Amount", "1500000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionStatus", "00");
        params.put("vnp_TransactionNo", "14001234");
        params.put("vnp_PayDate", "20261202230000");
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TmnCode", TEST_TMN);
        params.put("vnp_SecureHash", signParams(params));

        paymentService.handleVNPayReturn(params);

        assertEquals(PaymentStatus.SUCCESS, pending.getStatus());
        assertEquals(OrderStatus.PAID_WAITING_DELIVERY, pending.getOrderStatus());
        assertEquals(15_000_000L, pending.getEscrowPoints());
        assertEquals("20261202230000", pending.getVnpPayDate());
        assertEquals(PostStatus.SOLD, verifiedBike.getPostStatus());
        verify(pointTransactionRepository, times(2)).save(any(PointTransaction.class));
    }

    @Test
    void vnpayCallback_concurrentSecondPaymentWhenAlreadySoldShouldRefundPointsAndCancel() throws Exception {
        verifiedBike.setPostStatus(PostStatus.SOLD);
        Payment secondOrder = Payment.builder()
                .id(12L).orderId("ORDER_12").amount(15_000_000L).user(buyer).seller(seller)
                .bikePost(verifiedBike).status(PaymentStatus.PENDING).type(PaymentType.ORDER_PAYMENT)
                .referenceId(100L).orderStatus(OrderStatus.PENDING_PAYMENT).build();

        when(paymentRepo.findByOrderIdWithLock("ORDER_12")).thenReturn(Optional.of(secondOrder));
        when(bikePostRepository.findByIdWithLock(100L)).thenReturn(Optional.of(verifiedBike));

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", "ORDER_12");
        params.put("vnp_Amount", "1500000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionStatus", "00");
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TmnCode", TEST_TMN);
        params.put("vnp_SecureHash", signParams(params));

        paymentService.handleVNPayIPN(params);

        assertEquals(PaymentStatus.REFUNDED, secondOrder.getStatus());
        assertEquals(OrderStatus.CANCELLED, secondOrder.getOrderStatus());
        assertEquals(0L, secondOrder.getEscrowPoints());
        assertEquals(15_000_000, buyer.getPoint());
    }

    @Test
    void vnpayCallback_shouldPropagateActivationFailureSoTransactionRollsBack() throws Exception {
        Payment pkgPayment = Payment.builder()
                .id(14L).orderId("ORDER_PKG_FAIL").amount(100_000L).user(seller)
                .status(PaymentStatus.PENDING).type(PaymentType.PRIORITY_PACKAGE)
                .referenceId(999L).build();

        when(paymentRepo.findByOrderIdWithLock("ORDER_PKG_FAIL")).thenReturn(Optional.of(pkgPayment));
        when(subscriptionRepository.findById(999L)).thenReturn(Optional.empty());

        Map<String, String> params = new HashMap<>();
        params.put("vnp_TxnRef", "ORDER_PKG_FAIL");
        params.put("vnp_Amount", "10000000");
        params.put("vnp_ResponseCode", "00");
        params.put("vnp_TransactionStatus", "00");
        params.put("vnp_CurrCode", "VND");
        params.put("vnp_TmnCode", TEST_TMN);
        params.put("vnp_SecureHash", signParams(params));

        assertThrows(RuntimeException.class, () -> paymentService.handleVNPayIPN(params));
    }

    @Test
    void createPayment_shouldRejectOrderDepositUntilBalanceFlowExists() {
        authenticateAs(buyer);
        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));

        CreatePaymentRequest req = new CreatePaymentRequest();
        req.setBikePostId(100L);
        req.setType("ORDER_DEPOSIT");
        req.setName("Buyer");
        req.setPhone("0909000111");
        req.setAddress("Ha Noi");
        req.setDescription("Dat coc");

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.createPayment(req));
        assertTrue(ex.getMessage().contains("ORDER_DEPOSIT"));
    }

    @Test
    void createPayment_shouldPersistOriginalVnpCreateDateAndIgnoreTamperedAmount() throws Exception {
        authenticateAs(buyer);
        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        when(userRepository.findById(2L)).thenReturn(Optional.of(seller));
        when(bikePostRepository.findByIdWithLock(100L)).thenReturn(Optional.of(verifiedBike));
        when(paymentRepo.existsActivePurchaseOrderForBike(eq(100L), anyList(), any(), any())).thenReturn(false);

        CreatePaymentRequest req = new CreatePaymentRequest();
        req.setBikePostId(100L);
        req.setAmount(10_000L);
        req.setType("ORDER_PAYMENT");
        req.setName("Buyer");
        req.setPhone("0909000111");
        req.setAddress("123 Le Loi, Q1, HCM");
        req.setDescription("Mua xe");

        CreatePaymentResponse resp = paymentService.createPayment(req);

        assertTrue(resp.isSuccess());
        assertEquals(15_000_000L, resp.getAmount());
        assertFalse(Boolean.TRUE.equals(resp.getMockEnabled()));
        assertTrue(resp.getPaymentUrl().contains("vnp_ExpireDate="));

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepo).save(captor.capture());
        assertEquals(15_000_000L, captor.getValue().getAmount());
        assertNotNull(captor.getValue().getVnpCreateDate());
        assertEquals(14, captor.getValue().getVnpCreateDate().length());
    }

    @Test
    void createPayment_shouldRejectWhenBikeHasActivePendingOrder() {
        authenticateAs(buyer);
        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        when(bikePostRepository.findByIdWithLock(100L)).thenReturn(Optional.of(verifiedBike));
        when(paymentRepo.existsActivePurchaseOrderForBike(eq(100L), anyList(), any(), any())).thenReturn(true);

        CreatePaymentRequest req = new CreatePaymentRequest();
        req.setBikePostId(100L);
        req.setType("ORDER_PAYMENT");
        req.setName("Buyer");
        req.setPhone("0909000111");
        req.setAddress("Ha Noi");
        req.setDescription("Mua xe");

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.createPayment(req));
        assertTrue(ex.getMessage().contains("đang có đơn"));
    }

    @Test
    void refundPayment_shouldPersistRequestIdBeforeVNPayCallAndKeepPendingOnHttp500Timeout() throws Exception {
        mockVnpayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> capturedTxnDate = new AtomicReference<>();
        AtomicInteger callCount = new AtomicInteger();

        mockVnpayServer.createContext("/transaction", exchange -> {
            callCount.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = new Gson().fromJson(body, JsonObject.class);
            if ("refund".equals(req.get("vnp_Command").getAsString())) {
                capturedTxnDate.set(req.get("vnp_TransactionDate").getAsString());
            }
            exchange.sendResponseHeaders(500, 0);
            exchange.close();
        });
        mockVnpayServer.start();
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                "http://127.0.0.1:" + mockVnpayServer.getAddress().getPort() + "/transaction");

        Payment pkgPayment = Payment.builder()
                .id(70L).orderId("ORDER_70").amount(200_000L).user(buyer)
                .status(PaymentStatus.SUCCESS).type(PaymentType.PRIORITY_PACKAGE)
                .momoTransId("14009999")
                .vnpCreateDate("20261201101500") // original PAY createDate
                .vnpPayDate("20261201101730")    // later payDate — must NOT be used!
                .build();
        setupMockPaymentRepoForRefund(pkgPayment);

        PaymentResponse resp = paymentService.refundPayment(70L, "Hoan goi uu tien", 3L);

        assertEquals(2, callCount.get()); // refund + querydr
        assertEquals("20261201101500", capturedTxnDate.get());
        assertEquals(PaymentStatus.SUCCESS, resp.getStatus()); // MUST NOT mark REFUNDED
        assertEquals("VNPAY_PENDING_RECONCILIATION", resp.getRefundMethod());
        assertNotNull(resp.getRefundRequestId());
        assertEquals(0, buyer.getPoint()); // MUST NOT credit wallet on ambiguous timeout
        verify(paymentRepo, times(2)).saveAndFlush(any(Payment.class));
    }

    @Test
    void refundPayment_shouldKeepPendingReconciliationWhenVNPayReturnsStatus05Or06() throws Exception {
        mockVnpayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Gson gson = new Gson();
        mockVnpayServer.createContext("/transaction", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = gson.fromJson(body, JsonObject.class);

            JsonObject res = new JsonObject();
            res.addProperty("vnp_ResponseId", "RESP_1");
            res.addProperty("vnp_Command", req.get("vnp_Command").getAsString());
            res.addProperty("vnp_ResponseCode", "00");
            res.addProperty("vnp_Message", "Success");
            res.addProperty("vnp_TmnCode", TEST_TMN);
            res.addProperty("vnp_TxnRef", "ORDER_71");
            res.addProperty("vnp_Amount", "20000000");
            res.addProperty("vnp_BankCode", "NCB");
            res.addProperty("vnp_PayDate", "20261201101730");
            res.addProperty("vnp_TransactionNo", "14009998");
            res.addProperty("vnp_TransactionType", "02");
            res.addProperty("vnp_TransactionStatus", "06"); // 06 = da gui sang ngan hang (chua hoan tat)
            res.addProperty("vnp_OrderInfo", "Refund");
            try {
                res.addProperty("vnp_SecureHash", signApiResponse(res));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            byte[] out = res.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mockVnpayServer.start();
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                "http://127.0.0.1:" + mockVnpayServer.getAddress().getPort() + "/transaction");

        Payment pkgPayment = Payment.builder()
                .id(71L).orderId("ORDER_71").amount(200_000L).user(buyer)
                .status(PaymentStatus.SUCCESS).type(PaymentType.PRIORITY_PACKAGE)
                .momoTransId("14009998")
                .vnpCreateDate("20261201101500")
                .build();
        setupMockPaymentRepoForRefund(pkgPayment);

        PaymentResponse resp = paymentService.refundPayment(71L, "Hoan goi", 3L);

        assertEquals(PaymentStatus.SUCCESS, resp.getStatus());
        assertEquals("VNPAY_PENDING_RECONCILIATION", resp.getRefundMethod());
        assertEquals(0, buyer.getPoint());
    }

    @Test
    void refundPayment_shouldRejectInvalidQuerydrSignatureAndFallbackOnlyOnSignedPay00() throws Exception {
        mockVnpayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Gson gson = new Gson();
        AtomicReference<Boolean> sendValidSignature = new AtomicReference<>(false);

        mockVnpayServer.createContext("/transaction", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = gson.fromJson(body, JsonObject.class);
            String cmd = req.get("vnp_Command").getAsString();

            JsonObject res = new JsonObject();
            res.addProperty("vnp_ResponseId", "RESP_2");
            res.addProperty("vnp_Command", cmd);
            res.addProperty("vnp_ResponseCode", "querydr".equals(cmd) ? "00" : "99");
            res.addProperty("vnp_Message", "OK");
            res.addProperty("vnp_TmnCode", TEST_TMN);
            res.addProperty("vnp_TxnRef", "ORDER_72");
            res.addProperty("vnp_Amount", "20000000");
            res.addProperty("vnp_BankCode", "NCB");
            res.addProperty("vnp_PayDate", "20261201101730");
            res.addProperty("vnp_TransactionNo", "14009997");
            res.addProperty("vnp_TransactionType", "01"); // original PAY tx
            res.addProperty("vnp_TransactionStatus", "00"); // PAY still 00 -> not refunded
            res.addProperty("vnp_OrderInfo", "Query");
            if (Boolean.TRUE.equals(sendValidSignature.get())) {
                try {
                    res.addProperty("vnp_SecureHash", signApiResponse(res));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            } else {
                res.addProperty("vnp_SecureHash", "forged_hash_123");
            }

            byte[] out = res.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mockVnpayServer.start();
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                "http://127.0.0.1:" + mockVnpayServer.getAddress().getPort() + "/transaction");

        Payment pkgPayment = Payment.builder()
                .id(72L).orderId("ORDER_72").amount(200_000L).user(buyer)
                .status(PaymentStatus.SUCCESS).type(PaymentType.PRIORITY_PACKAGE)
                .momoTransId("14009997")
                .vnpCreateDate("20261201101500")
                .build();
        setupMockPaymentRepoForRefund(pkgPayment);

        // 1. Forged querydr signature -> stay pending reconciliation, do NOT credit wallet
        PaymentResponse firstTry = paymentService.refundPayment(72L, "Retry", 3L);
        assertEquals(PaymentStatus.SUCCESS, firstTry.getStatus());
        assertEquals("VNPAY_PENDING_RECONCILIATION", firstTry.getRefundMethod());
        assertEquals(0, buyer.getPoint());

        // 2. Retry with valid signed querydr confirming original PAY is still 00 (not refunded) -> safe wallet fallback
        sendValidSignature.set(true);
        PaymentResponse secondTry = paymentService.refundPayment(72L, "Retry", 3L);
        assertEquals(PaymentStatus.REFUNDED, secondTry.getStatus());
        assertEquals("CYCLEMART_POINTS", secondTry.getRefundMethod());
        assertEquals(200_000, buyer.getPoint());
    }

    @Test
    void refundPayment_shouldCheckAlreadyRefundedFirstAndRequireAdmin() {
        Payment refunded = Payment.builder()
                .id(20L).orderId("ORDER_20").amount(500_000L).user(buyer)
                .status(PaymentStatus.REFUNDED).type(PaymentType.PRIORITY_PACKAGE).build();

        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        assertThrows(AccessDeniedException.class, () -> paymentService.refundPayment(20L, "test", 1L));

        when(userRepository.findById(3L)).thenReturn(Optional.of(admin));
        when(paymentRepo.findByIdWithLock(20L)).thenReturn(Optional.of(refunded));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.refundPayment(20L, "test", 3L));
        assertEquals("Giao dịch này đã được hoàn tiền", ex.getMessage());
    }

    @Test
    void refundPayment_shouldBlockOrderRefundAfterEscrowAlreadyReleasedToSeller() {
        Payment completedOrder = Payment.builder()
                .id(21L).orderId("ORDER_21").amount(5_000_000L).escrowPoints(0L)
                .user(buyer).seller(seller).bikePost(verifiedBike)
                .status(PaymentStatus.SUCCESS).type(PaymentType.ORDER_PAYMENT)
                .orderStatus(OrderStatus.COMPLETED)
                .releasedAt(LocalDateTime.now().minusDays(1))
                .build();

        when(userRepository.findById(3L)).thenReturn(Optional.of(admin));
        when(paymentRepo.findByIdWithLock(21L)).thenReturn(Optional.of(completedOrder));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.refundPayment(21L, "late refund", 3L));
        assertTrue(ex.getMessage().contains("giải phóng"));
        assertEquals(0, buyer.getPoint());
    }

    @Test
    void releaseEscrow_shouldBlockWhenPaymentAlreadyRefunded() {
        Payment refunded = Payment.builder()
                .id(22L).orderId("ORDER_22").amount(5_000_000L).escrowPoints(5_000_000L)
                .user(buyer).seller(seller).bikePost(verifiedBike)
                .status(PaymentStatus.REFUNDED).type(PaymentType.ORDER_PAYMENT)
                .build();

        when(userRepository.findById(3L)).thenReturn(Optional.of(admin));
        when(paymentRepo.findByIdWithLock(22L)).thenReturn(Optional.of(refunded));

        RuntimeException ex = assertThrows(RuntimeException.class, () -> paymentService.releaseEscrow(22L, 3L, "note"));
        assertEquals("Giao dịch này đã được hoàn tiền", ex.getMessage());
        assertEquals(0, seller.getPoint());
    }

    @Test
    void getPaymentByOrderId_shouldEnforceOwnershipOrAdmin() {
        Payment payment = Payment.builder()
                .id(30L).orderId("ORDER_30").amount(1_000_000L).user(buyer).seller(seller)
                .bikePost(verifiedBike).status(PaymentStatus.SUCCESS).build();
        when(paymentRepo.findByOrderId("ORDER_30")).thenReturn(Optional.of(payment));
        when(paymentMapper.toResponse(payment)).thenReturn(PaymentResponse.builder().orderId("ORDER_30").build());

        authenticateAs(stranger);
        assertThrows(AccessDeniedException.class, () -> paymentService.getPaymentByOrderId("ORDER_30"));

        authenticateAs(buyer);
        assertEquals("ORDER_30", paymentService.getPaymentByOrderId("ORDER_30").getOrderId());

        authenticateAs(seller);
        assertEquals("ORDER_30", paymentService.getPaymentByOrderId("ORDER_30").getOrderId());

        authenticateAs(admin);
        assertEquals("ORDER_30", paymentService.getPaymentByOrderId("ORDER_30").getOrderId());
    }

    @Test
    void updateOrderStatus_shouldRejectNonAdmin() {
        authenticateAs(buyer);
        assertThrows(AccessDeniedException.class, () -> paymentService.updateOrderStatus("ORDER_30", "COMPLETED"));
    }

    @Test
    void createDirectPayment_shouldSet24HourDeadlineConsistentWithConfig() {
        BikePost unverified = BikePost.builder()
                .id(101L).title("Asama").price(3_000_000.0).userId(2L).user(seller)
                .postStatus(PostStatus.APPROVED).isVerified(false).build();
        when(userRepository.findById(1L)).thenReturn(Optional.of(buyer));
        when(userRepository.findById(2L)).thenReturn(Optional.of(seller));
        when(bikePostRepository.findByIdWithLock(101L)).thenReturn(Optional.of(unverified));
        when(paymentRepo.existsActivePurchaseOrderForBike(eq(101L), anyList(), any(), any())).thenReturn(false);

        PaymentResponse mockResp = PaymentResponse.builder().orderId("COD_1").build();
        when(paymentMapper.toResponse(any())).thenReturn(mockResp);

        LocalDateTime before = LocalDateTime.now();
        paymentService.createDirectPayment(1L, 101L, "Ha Noi", "COD");

        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepo).save(captor.capture());
        LocalDateTime deadline = captor.getValue().getSellerConfirmationDeadline();
        assertNotNull(deadline);
        assertTrue(deadline.isAfter(before.plusHours(23)));
        assertTrue(deadline.isBefore(before.plusHours(25)));
    }

    @Test
    void autoReleaseExpiredEscrows_shouldReleaseSellerPointsAndRecordTransaction() {
        Payment deliveredOrder = Payment.builder()
                .id(40L).orderId("ORDER_40").amount(5_000_000L).escrowPoints(5_000_000L)
                .user(buyer).seller(seller).bikePost(verifiedBike)
                .type(PaymentType.ORDER_PAYMENT).status(PaymentStatus.SUCCESS)
                .orderStatus(OrderStatus.DELIVERED)
                .autoReleaseAt(LocalDateTime.now().minusMinutes(5))
                .build();

        when(paymentRepo.findOrdersReadyForAutoRelease(any())).thenReturn(List.of(deliveredOrder));
        when(paymentRepo.findByIdWithLock(40L)).thenReturn(Optional.of(deliveredOrder));
        when(disputeRepository.existsByPaymentId(40L)).thenReturn(false);

        paymentService.autoReleaseExpiredEscrows();

        assertEquals(5_000_000, seller.getPoint());
        assertEquals(0L, deliveredOrder.getEscrowPoints());
        assertEquals(OrderStatus.COMPLETED, deliveredOrder.getOrderStatus());
        assertNotNull(deliveredOrder.getReleasedAt());
        verify(pointTransactionRepository).save(argThat(tx ->
                tx.getType() == PointTransactionType.ESCROW_RELEASE && tx.getPointsDelta() == 5_000_000L));
    }

    @Test
    void getPaymentHistory_shouldFilterInDatabaseQueryForAccuratePagination() {
        authenticateAs(buyer);
        PageRequest pageable = PageRequest.of(0, 10);
        Payment orderPayment = Payment.builder().id(50L).orderId("ORDER_50").type(PaymentType.ORDER_PAYMENT).build();
        Page<Payment> dbPage = new PageImpl<>(List.of(orderPayment), pageable, 1);

        when(paymentRepo.findByUserIdAndTypeInOrderByCreatedAtDesc(eq(1L), anyList(), eq(pageable))).thenReturn(dbPage);
        when(paymentMapper.toResponse(orderPayment)).thenReturn(PaymentResponse.builder().id(50L).orderId("ORDER_50").build());
        when(sellerRatingRepository.findRatedPaymentIds(anySet())).thenReturn(Collections.emptySet());

        Page<PaymentResponse> result = paymentService.getPaymentHistory(pageable);

        assertEquals(1, result.getTotalElements());
        assertEquals(1, result.getContent().size());
        verify(paymentRepo).findByUserIdAndTypeInOrderByCreatedAtDesc(eq(1L), anyList(), eq(pageable));
        verify(paymentRepo, never()).findByUserIdOrderByCreatedAtDesc(anyLong(), any());
    }

    @Test
    void reconcileVNPayRefund_shouldRecoverStuckInProgressUsingSameRequestIdAnd15FieldQuerydrChecksum() throws Exception {
        mockVnpayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Gson gson = new Gson();
        AtomicReference<String> receivedCmd = new AtomicReference<>();
        AtomicReference<String> receivedReqId = new AtomicReference<>();

        mockVnpayServer.createContext("/transaction", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            JsonObject req = gson.fromJson(body, JsonObject.class);
            String cmd = req.get("vnp_Command").getAsString();
            receivedCmd.set(cmd);
            receivedReqId.set(req.get("vnp_RequestId").getAsString());

            // Response intentionally omits vnp_PromotionCode and vnp_PromotionAmount JSON keys;
            // HMAC-SHA512 still covers the 15 pipe-delimited querydr fields (trailing ||).
            JsonObject res = new JsonObject();
            res.addProperty("vnp_ResponseId", "RESP_RECON_80");
            res.addProperty("vnp_Command", "querydr");
            res.addProperty("vnp_ResponseCode", "00");
            res.addProperty("vnp_Message", "Success");
            res.addProperty("vnp_TmnCode", TEST_TMN);
            res.addProperty("vnp_TxnRef", "ORDER_80");
            res.addProperty("vnp_Amount", "20000000");
            res.addProperty("vnp_BankCode", "NCB");
            res.addProperty("vnp_PayDate", "20261201101730");
            res.addProperty("vnp_TransactionNo", "14008880");
            res.addProperty("vnp_TransactionType", "02");
            res.addProperty("vnp_TransactionStatus", "00");
            res.addProperty("vnp_OrderInfo", "Querydr recovered");
            try {
                res.addProperty("vnp_SecureHash", signApiResponse(res));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            byte[] out = res.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mockVnpayServer.start();
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                "http://127.0.0.1:" + mockVnpayServer.getAddress().getPort() + "/transaction");

        Payment stuckPayment = Payment.builder()
                .id(80L).orderId("ORDER_80").amount(200_000L).user(buyer)
                .status(PaymentStatus.SUCCESS).type(PaymentType.PRIORITY_PACKAGE)
                .momoTransId("14008880")
                .vnpCreateDate("20261201101500")
                .refundMethod(PaymentRefundStateHelper.METHOD_VNPAY_REFUND_IN_PROGRESS)
                .refundRequestId("REF_STUCK_80")
                .updatedAt(LocalDateTime.now().minusSeconds(10))
                .build();
        setupMockPaymentRepoForRefund(stuckPayment);

        // Normal refundPayment still rejects a fresh IN_PROGRESS record
        assertThrows(RuntimeException.class, () -> paymentService.refundPayment(80L, "Normal retry", 3L));

        // Dedicated admin reconcile endpoint recovers IN_PROGRESS with querydr (without sending a duplicate refund) and preserves original refundRequestId
        PaymentResponse recovered = paymentService.reconcileVNPayRefund(80L, "Admin reconcile", 3L);
        assertEquals("querydr", receivedCmd.get());
        assertTrue(receivedReqId.get().startsWith("QRY_80_"));
        assertEquals("REF_STUCK_80", recovered.getRefundRequestId());
        assertEquals(PaymentStatus.REFUNDED, recovered.getStatus());
        assertEquals(PaymentRefundStateHelper.METHOD_VNPAY_GATEWAY, recovered.getRefundMethod());
    }

    @Test
    void reconcileVNPayRefund_shouldRejectQuerydrResponseMissingIdentityFields() throws Exception {
        mockVnpayServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockVnpayServer.createContext("/transaction", exchange -> {
            // Even if signed cleanly over empty vnp_TxnRef slot, missing vnp_TxnRef must be rejected
            JsonObject res = new JsonObject();
            res.addProperty("vnp_ResponseId", "RESP_MISSING_ID");
            res.addProperty("vnp_Command", "querydr");
            res.addProperty("vnp_ResponseCode", "00");
            res.addProperty("vnp_Message", "OK");
            res.addProperty("vnp_TmnCode", TEST_TMN);
            res.addProperty("vnp_Amount", "20000000");
            res.addProperty("vnp_BankCode", "NCB");
            res.addProperty("vnp_PayDate", "20261201101730");
            res.addProperty("vnp_TransactionNo", "14008881");
            res.addProperty("vnp_TransactionType", "01");
            res.addProperty("vnp_TransactionStatus", "00");
            res.addProperty("vnp_OrderInfo", "Missing txnRef");
            try {
                res.addProperty("vnp_SecureHash", signApiResponse(res));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }

            byte[] out = res.toString().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, out.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(out);
            }
        });
        mockVnpayServer.start();
        ReflectionTestUtils.setField(paymentService, "vnpayApiQueryUrl",
                "http://127.0.0.1:" + mockVnpayServer.getAddress().getPort() + "/transaction");

        Payment pendingReconcile = Payment.builder()
                .id(81L).orderId("ORDER_81").amount(200_000L).user(buyer)
                .status(PaymentStatus.SUCCESS).type(PaymentType.PRIORITY_PACKAGE)
                .momoTransId("14008881")
                .vnpCreateDate("20261201101500")
                .refundMethod(PaymentRefundStateHelper.METHOD_VNPAY_PENDING_RECONCILIATION)
                .refundRequestId("REF_81")
                .build();
        setupMockPaymentRepoForRefund(pendingReconcile);

        PaymentResponse resp = paymentService.reconcileVNPayRefund(81L, "Reconcile", 3L);
        assertEquals(PaymentStatus.SUCCESS, resp.getStatus());
        assertEquals(PaymentRefundStateHelper.METHOD_VNPAY_PENDING_RECONCILIATION, resp.getRefundMethod());
        assertEquals(0, buyer.getPoint());
    }

    @Test
    void getAllPayments_shouldFilterPendingReconciliationAndStatusesInDatabase() {
        PageRequest pageable = PageRequest.of(0, 20);
        Payment pendingRec = Payment.builder()
                .id(82L).orderId("ORDER_82")
                .refundMethod(PaymentRefundStateHelper.METHOD_VNPAY_PENDING_RECONCILIATION)
                .status(PaymentStatus.SUCCESS).build();
        when(paymentRepo.findByRefundMethodIn(anyList(), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(pendingRec), pageable, 1));
        when(paymentMapper.toResponse(pendingRec))
                .thenReturn(PaymentResponse.builder().id(82L).orderId("ORDER_82").build());

        Page<PaymentResponse> recPage = paymentService.getAllPayments("PENDING_RECONCILIATION", pageable);
        assertEquals(1, recPage.getTotalElements());
        verify(paymentRepo).findByRefundMethodIn(anyList(), eq(pageable));

        Payment refunded = Payment.builder().id(83L).orderId("ORDER_83").status(PaymentStatus.REFUNDED).build();
        when(paymentRepo.findByStatus(PaymentStatus.REFUNDED, pageable))
                .thenReturn(new PageImpl<>(List.of(refunded), pageable, 1));
        when(paymentMapper.toResponse(refunded))
                .thenReturn(PaymentResponse.builder().id(83L).orderId("ORDER_83").build());

        Page<PaymentResponse> refPage = paymentService.getAllPayments("refunded", pageable);
        assertEquals(1, refPage.getTotalElements());
        verify(paymentRepo).findByStatus(PaymentStatus.REFUNDED, pageable);
    }
}
