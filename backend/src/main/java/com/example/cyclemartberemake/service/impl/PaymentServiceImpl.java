package com.example.cyclemartberemake.service.impl;

import com.example.cyclemartberemake.dto.request.CreatePaymentRequest;
import com.example.cyclemartberemake.dto.request.DeliveryUpdateRequest;
import com.example.cyclemartberemake.dto.response.CreatePaymentResponse;
import com.example.cyclemartberemake.dto.response.PaymentResponse;
import com.example.cyclemartberemake.entity.*;
import com.example.cyclemartberemake.mapper.PaymentMapper;
import com.example.cyclemartberemake.repository.BikePostRepository;
import com.example.cyclemartberemake.repository.DisputeRepository;
import com.example.cyclemartberemake.repository.InspectionRepository;
import com.example.cyclemartberemake.repository.PaymentRepository;
import com.example.cyclemartberemake.repository.PointTransactionRepository;
import com.example.cyclemartberemake.repository.PostPrioritySubscriptionRepository;
import com.example.cyclemartberemake.repository.SellerRatingRepository;
import com.example.cyclemartberemake.repository.UserRepository;
import com.example.cyclemartberemake.service.PaymentNotificationService;
import com.example.cyclemartberemake.service.PaymentService;
import com.example.cyclemartberemake.service.RealtimeNotificationService;
import com.example.cyclemartberemake.service.UserNotificationService;
import com.example.cyclemartberemake.service.UserService;
import com.example.cyclemartberemake.service.impl.PaymentRefundStateHelper.ExternalRefundOutcome;
import com.example.cyclemartberemake.service.impl.PaymentRefundStateHelper.RefundPreparation;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentServiceImpl implements PaymentService {

    private static final List<PaymentType> PURCHASE_ORDER_TYPES = List.of(
            PaymentType.ORDER_PAYMENT,
            PaymentType.DIRECT_PAYMENT,
            PaymentType.ORDER_DEPOSIT
    );
    private static final long MIN_PAYMENT_AMOUNT = 10_000L;
    private static final long MAX_PAYMENT_AMOUNT = 50_000_000L;
    private static final DateTimeFormatter VNPAY_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private static final List<String> PENDING_RECONCILIATION_METHODS = List.of(
            PaymentRefundStateHelper.METHOD_VNPAY_PENDING_RECONCILIATION,
            PaymentRefundStateHelper.METHOD_VNPAY_REFUND_IN_PROGRESS
    );

    private static final List<String> VNPAY_API_COMMON_RESPONSE_FIELDS = List.of(
            "vnp_ResponseId",
            "vnp_Command",
            "vnp_ResponseCode",
            "vnp_Message",
            "vnp_TmnCode",
            "vnp_TxnRef",
            "vnp_Amount",
            "vnp_BankCode",
            "vnp_PayDate",
            "vnp_TransactionNo",
            "vnp_TransactionType",
            "vnp_TransactionStatus",
            "vnp_OrderInfo"
    );

    private final PaymentRepository paymentRepo;
    private final UserRepository userRepository;
    private final BikePostRepository bikePostRepository;
    private final UserService userService;
    private final PaymentMapper paymentMapper;
    private final PaymentNotificationService notificationService;
    private final PostPrioritySubscriptionRepository subscriptionRepository;
    private final InspectionRepository inspectionRepository;
    private final PointTransactionRepository pointTransactionRepository;
    private final RealtimeNotificationService realtimeNotificationService;
    private final SellerRatingRepository sellerRatingRepository;
    private final UserNotificationService userNotificationService;
    private final DisputeRepository disputeRepository;
    private final PaymentRefundStateHelper refundStateHelper;

    private final Gson gson = new Gson();
    private final Set<Long> inFlightExternalRefunds = ConcurrentHashMap.newKeySet();
    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build();

    @Value("${vnpay.tmnCode}")
    private String vnpayTmnCode;

    @Value("${vnpay.hashSecret}")
    private String vnpayHashSecret;

    @Value("${vnpay.apiUrl}")
    private String vnpayApiUrl;

    @Value("${vnpay.apiQueryUrl:https://sandbox.vnpayment.vn/merchant_webapi/api/transaction}")
    private String vnpayApiQueryUrl;

    @Value("${vnpay.returnUrl}")
    private String vnpayReturnUrl;

    @Value("${vnpay.ipnUrl}")
    private String vnpayIpnUrl;

    @Value("${app.payment.mock:false}")
    private boolean appPaymentMock;

    @Value("${app.payment.pending-timeout-minutes:15}")
    private long pendingPaymentTimeoutMinutes;

    @Value("${app.cod.confirmation-timeout-minutes:1440}")
    private long codConfirmationTimeoutMinutes;

    @Override
    @Transactional
    public CreatePaymentResponse createPayment(CreatePaymentRequest request) throws Exception {
        Long userId = getCurrentUserId();
        Users buyer = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (request.getType() == null || request.getType().isBlank()) {
            throw new RuntimeException("Loại thanh toán không được để trống");
        }

        PaymentType paymentType;
        try {
            paymentType = PaymentType.valueOf(request.getType().trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new RuntimeException("Loại thanh toán không hợp lệ: " + request.getType());
        }

        if (paymentType == PaymentType.DIRECT_PAYMENT) {
            throw new RuntimeException("Đơn hàng COD vui lòng dùng endpoint /api/v1/payments/direct");
        }

        if (paymentType == PaymentType.ORDER_DEPOSIT) {
            throw new RuntimeException("Tính năng đặt cọc (ORDER_DEPOSIT) hiện chưa hỗ trợ luồng thanh toán phần còn lại; vui lòng sử dụng thanh toán toàn bộ (ORDER_PAYMENT) hoặc đặt hàng COD.");
        }

        BikePost bikePost = null;
        Long amount;
        Long referenceId = request.getReferenceId();

        switch (paymentType) {
            case ORDER_PAYMENT -> {
                if (request.getBikePostId() == null) {
                    throw new RuntimeException("Thiếu mã bài đăng xe (bikePostId)");
                }
                bikePost = lockAndValidatePurchasablePost(request.getBikePostId(), userId, true);
                amount = Math.round(bikePost.getPrice());
                referenceId = bikePost.getId();
            }
            case PRIORITY_PACKAGE -> {
                if (referenceId == null) {
                    throw new RuntimeException("Thiếu mã đăng ký gói ưu tiên (referenceId)");
                }
                PostPrioritySubscription sub = subscriptionRepository.findById(referenceId)
                        .orElseThrow(() -> new RuntimeException("Đăng ký gói ưu tiên không tồn tại"));
                Long postOwnerId = sub.getPost().getUserId() != null
                        ? sub.getPost().getUserId()
                        : sub.getPost().getUser().getId();
                if (!postOwnerId.equals(userId)) {
                    throw new AccessDeniedException("Bạn không có quyền thanh toán gói ưu tiên cho bài đăng này");
                }
                Double pkgPrice = sub.getPriorityPackage().getPrice();
                if (pkgPrice == null || pkgPrice <= 0) {
                    throw new RuntimeException("Gói ưu tiên miễn phí không cần thanh toán VNPay");
                }
                amount = Math.round(pkgPrice);
            }
            case INSPECTION_FEE -> {
                if (referenceId == null) {
                    throw new RuntimeException("Thiếu mã yêu cầu kiểm định (referenceId)");
                }
                Inspection inspection = inspectionRepository.findById(referenceId)
                        .orElseThrow(() -> new RuntimeException("Yêu cầu kiểm định không tồn tại"));
                if (!inspection.getSeller().getId().equals(userId)) {
                    throw new AccessDeniedException("Bạn không có quyền thanh toán phí kiểm định này");
                }
                Double fee = inspection.getInspectionFee();
                amount = fee != null ? Math.max(MIN_PAYMENT_AMOUNT, Math.round(fee)) : MIN_PAYMENT_AMOUNT;
            }
            default -> amount = request.getAmount();
        }

        if (amount == null || amount < MIN_PAYMENT_AMOUNT || amount > MAX_PAYMENT_AMOUNT) {
            throw new RuntimeException("Số tiền không hợp lệ. Phải từ 10,000 - 50,000,000 VND");
        }

        String orderId = "ORDER_" + System.currentTimeMillis() + "_" + userId;
        String description = request.getDescription() != null
                ? request.getDescription().replaceAll("[^a-zA-Z0-9\\s_ÀÁÂÃÈÉÊÌÍÒÓÔÕÙÚĂĐĨŨƠàáâãèéêìíòóôõùúăđĩũơƯĂẠẢẤẦẨẪẬẮẰẲẴẶẸẺẼỀỀỂẾưăạảấầẩẫậắằẳẵặẹẻẽềềểếỄỆỈỊỌỎỐỒỔỖỘỚỜỞỠỢỤỦỨỪễệỉịọỏốồổỗộớờởỡợụủứừỬỮỰỲỴÝỶỸửữựỳỵỷỹ]", " ")
                : "Thanh toan CycleMart";

        Users seller = null;
        if (bikePost != null && bikePost.getUserId() != null) {
            seller = userRepository.findById(bikePost.getUserId()).orElse(null);
        }

        OrderStatus initialOrderStatus = (paymentType == PaymentType.ORDER_PAYMENT)
                ? OrderStatus.PENDING_PAYMENT
                : null;

        String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);

        Payment payment = Payment.builder()
                .user(buyer)
                .seller(seller)
                .bikePost(bikePost)
                .orderId(orderId)
                .amount(amount)
                .description(description)
                .status(PaymentStatus.PENDING)
                .type(paymentType)
                .orderStatus(initialOrderStatus)
                .referenceId(referenceId)
                .address(request.getAddress())
                .vnpCreateDate(createDate)
                .build();

        paymentRepo.save(payment);

        try {
            String vnpayUrl = generateVNPayUrl(orderId, amount, createDate);

            return CreatePaymentResponse.builder()
                    .orderId(orderId)
                    .amount(amount)
                    .description(description)
                    .paymentUrl(vnpayUrl)
                    .message("Tạo link thanh toán thành công")
                    .success(true)
                    .mockEnabled(appPaymentMock)
                    .build();

        } catch (Exception e) {
            payment.setStatus(PaymentStatus.FAILED);
            payment.setMessage("Lỗi hệ thống: " + e.getMessage());
            paymentRepo.save(payment);
            throw new RuntimeException("Lỗi tạo thanh toán: " + e.getMessage());
        }
    }

    private BikePost lockAndValidatePurchasablePost(Long bikePostId, Long buyerId, boolean requireVerified) {
        BikePost bikePost = bikePostRepository.findByIdWithLock(bikePostId)
                .orElseThrow(() -> new RuntimeException("Bài đăng không tồn tại"));

        if (bikePost.getPostStatus() != PostStatus.APPROVED) {
            throw new RuntimeException("Bài đăng không còn khả dụng để thanh toán");
        }
        if (bikePost.getUserId() != null && bikePost.getUserId().equals(buyerId)) {
            throw new RuntimeException("Bạn không thể mua bài đăng của chính mình");
        }
        if (requireVerified && !Boolean.TRUE.equals(bikePost.getIsVerified())) {
            throw new RuntimeException("Xe chưa được kiểm định chỉ hỗ trợ thanh toán tiền mặt (COD). Vui lòng dùng tính năng đặt hàng COD.");
        }

        LocalDateTime now = LocalDateTime.now();
        boolean hasActiveOrder = paymentRepo.existsActivePurchaseOrderForBike(
                bikePostId,
                PURCHASE_ORDER_TYPES,
                now.minusMinutes(pendingPaymentTimeoutMinutes),
                now
        );
        if (hasActiveOrder) {
            throw new RuntimeException("Xe này đang có đơn đặt mua/thanh toán khác đang chờ xử lý. Vui lòng thử lại sau ít phút.");
        }

        return bikePost;
    }

    @Override
    public Page<PaymentResponse> getPaymentHistory(Pageable pageable) {
        Long userId = getCurrentUserId();
        Page<Payment> payments = paymentRepo.findByUserIdAndTypeInOrderByCreatedAtDesc(
                userId, PURCHASE_ORDER_TYPES, pageable);
        Page<PaymentResponse> mapped = payments.map(paymentMapper::toResponse);
        enrichWithHasRated(mapped.getContent());
        return mapped;
    }

    @Override
    public Page<PaymentResponse> getPaymentHistoryAsSeller(Pageable pageable) {
        Long sellerId = getCurrentUserId();
        Page<Payment> payments = paymentRepo.findBySellerIdOrderByCreatedAtDesc(sellerId, pageable);
        Page<PaymentResponse> mapped = payments.map(paymentMapper::toResponse);
        enrichWithHasRated(mapped.getContent());
        return mapped;
    }

    @Override
    public Page<PaymentResponse> getPaymentHistoryByStatus(String status, Pageable pageable) {
        Long userId = getCurrentUserId();
        PaymentStatus paymentStatus = PaymentStatus.valueOf(status.toUpperCase());
        Page<Payment> payments = paymentRepo.findByUserIdAndStatusAndTypeInOrderByCreatedAtDesc(
                userId, paymentStatus, PURCHASE_ORDER_TYPES, pageable);
        Page<PaymentResponse> mapped = payments.map(paymentMapper::toResponse);
        enrichWithHasRated(mapped.getContent());
        return mapped;
    }

    @Override
    public PaymentResponse getPaymentById(Long id) {
        Users currentUser = getCurrentAuthenticatedUser();
        Payment payment = paymentRepo.findById(id)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        verifyCanAccessPayment(payment, currentUser);
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PaymentResponse> getAllPayments(Pageable pageable) {
        return getAllPayments(null, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PaymentResponse> getAllPayments(String status, Pageable pageable) {
        Page<Payment> payments;
        if (status == null || status.isBlank() || "all".equalsIgnoreCase(status.trim())) {
            payments = paymentRepo.findAll(pageable);
        } else if ("pending_reconciliation".equalsIgnoreCase(status.trim())) {
            payments = paymentRepo.findByRefundMethodIn(PENDING_RECONCILIATION_METHODS, pageable);
        } else {
            try {
                PaymentStatus parsedStatus = PaymentStatus.valueOf(status.trim().toUpperCase(Locale.ROOT));
                payments = paymentRepo.findByStatus(parsedStatus, pageable);
            } catch (IllegalArgumentException e) {
                throw new RuntimeException("Trạng thái thanh toán không hợp lệ: " + status);
            }
        }
        return payments.map(paymentMapper::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, Object> getPaymentStatistics() {
        LocalDateTime startOfMonth = LocalDateTime.now().withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0);

        Map<String, Object> stats = new HashMap<>();
        stats.put("totalPayments", paymentRepo.count());
        stats.put("successfulPayments", paymentRepo.countByStatus(PaymentStatus.SUCCESS));
        stats.put("pendingPayments", paymentRepo.countByStatus(PaymentStatus.PENDING));
        stats.put("failedPayments", paymentRepo.countByStatus(PaymentStatus.FAILED));
        stats.put("pendingReconciliationPayments", paymentRepo.countByRefundMethodIn(PENDING_RECONCILIATION_METHODS));
        stats.put("monthlyRevenue", paymentRepo.getTotalSuccessAmountSince(startOfMonth));

        return stats;
    }

    @Override
    @Transactional
    public void cleanupExpiredPayments() {
        LocalDateTime expiredTime = LocalDateTime.now().minusMinutes(pendingPaymentTimeoutMinutes);
        List<Payment> expiredPayments = paymentRepo.findExpiredPendingPayments(expiredTime);

        for (Payment payment : expiredPayments) {
            if (payment.getType() == PaymentType.DIRECT_PAYMENT
                    && payment.getOrderStatus() == OrderStatus.PENDING_SELLER_CONFIRMATION) {
                continue;
            }
            payment.setStatus(PaymentStatus.FAILED);
            if (payment.getOrderStatus() == OrderStatus.PENDING_PAYMENT) {
                payment.setOrderStatus(OrderStatus.CANCELLED);
            }
            payment.setMessage("Hết hạn thanh toán sau " + pendingPaymentTimeoutMinutes + " phút");
            paymentRepo.save(payment);
        }
    }

    @Override
    @Transactional
    public PaymentResponse updateOrderStatus(String orderId, String newStatus) {
        Users currentUser = getCurrentAuthenticatedUser();
        if (currentUser.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Chỉ Admin mới có quyền cập nhật trạng thái đơn hàng");
        }

        Payment payment = paymentRepo.findByOrderIdWithLock(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng: " + orderId));

        try {
            OrderStatus status = OrderStatus.valueOf(newStatus.toUpperCase());
            payment.setOrderStatus(status);
            paymentRepo.save(payment);

            Long buyerId = payment.getUser() != null ? payment.getUser().getId() : null;
            Long sellerId = payment.getBikePost() != null && payment.getBikePost().getUser() != null
                    ? payment.getBikePost().getUser().getId()
                    : (payment.getSeller() != null ? payment.getSeller().getId() : null);
            realtimeNotificationService.notifyOrderStatusChange(buyerId, sellerId, payment.getId(), status.name());

            return paymentMapper.toResponse(payment);
        } catch (IllegalArgumentException e) {
            throw new RuntimeException("Trạng thái đơn hàng không hợp lệ");
        }
    }

    @Override
    public PaymentResponse refundPayment(Long paymentId, String reason, Long adminId) {
        return executeExternalRefundOrReconcile(paymentId, reason, adminId, false);
    }

    @Override
    public PaymentResponse reconcileVNPayRefund(Long paymentId, String reason, Long adminId) {
        return executeExternalRefundOrReconcile(paymentId, reason, adminId, true);
    }

    private PaymentResponse executeExternalRefundOrReconcile(Long paymentId, String reason, Long adminId, boolean allowReconcileInProgress) {
        if (!inFlightExternalRefunds.add(paymentId)) {
            throw new RuntimeException("Giao dịch đang có yêu cầu hoàn tiền khác đang xử lý, vui lòng thử đối soát lại sau.");
        }
        try {
            // Bước 1 (REQUIRES_NEW): khóa bản ghi, kiểm tra điều kiện, lưu bền vững refundRequestId & VNPAY_REFUND_IN_PROGRESS trước khi gọi HTTP
            RefundPreparation prep = refundStateHelper.prepareRefundAttempt(paymentId, reason, adminId, allowReconcileInProgress);
            if (prep.isCompleted()) {
                return prep.getCompletedResponse();
            }

            // Bước 2 (ngoài DB transaction): gọi VNPay API refund/querydr và xác thực chữ ký phản hồi
            ExternalRefundOutcome outcome;
            try {
                Payment snapshot = prep.getPaymentSnapshot();
                if (prep.isRetryReconciliation()) {
                    outcome = verifyExistingVNPayRefundStatus(snapshot);
                } else {
                    outcome = tryVNPayGatewayRefund(snapshot, reason, prep.getAdminEmail());
                }
            } catch (Exception e) {
                log.warn("Unexpected error during VNPay refund external call for payment {}: {}", paymentId, e.getMessage());
                outcome = ExternalRefundOutcome.AMBIGUOUS_PENDING;
            }

            // Bước 3 (REQUIRES_NEW): khóa bản ghi lại và chốt trạng thái cuối hoặc giữ chờ đối soát
            return refundStateHelper.finalizeExternalRefund(paymentId, outcome, reason, adminId);
        } finally {
            inFlightExternalRefunds.remove(paymentId);
        }
    }

    private ExternalRefundOutcome tryVNPayGatewayRefund(Payment payment, String reason, String adminEmail) {
        if (appPaymentMock) return ExternalRefundOutcome.NOT_APPLICABLE;
        String transactionDate = resolveOriginalTransactionDate(payment);
        if (transactionDate == null) return ExternalRefundOutcome.NOT_APPLICABLE;
        if (payment.getMomoTransId() == null || payment.getMomoTransId().isBlank() || payment.getMomoTransId().startsWith("MOCK_")) {
            return ExternalRefundOutcome.NOT_APPLICABLE;
        }
        if (vnpayTmnCode == null || vnpayTmnCode.isBlank() || vnpayHashSecret == null || vnpayHashSecret.isBlank()) {
            return ExternalRefundOutcome.NOT_APPLICABLE;
        }

        try {
            String requestId = payment.getRefundRequestId();
            String version = "2.1.0";
            String command = "refund";
            String transactionType = "02";
            String txnRef = payment.getOrderId();
            String amount = String.valueOf(payment.getAmount() * 100);
            String transactionNo = payment.getMomoTransId();
            String createBy = adminEmail != null ? adminEmail : "admin";
            String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);
            String ipAddr = "127.0.0.1";
            String orderInfo = "Hoan tien don hang " + txnRef + (reason != null ? " - " + reason : "");

            String hashData = String.join("|",
                    requestId, version, command, vnpayTmnCode, transactionType,
                    txnRef, amount, transactionNo, transactionDate, createBy, createDate, ipAddr, orderInfo);
            String secureHash = hmacSHA512(vnpayHashSecret, hashData);

            JsonObject payload = new JsonObject();
            payload.addProperty("vnp_RequestId", requestId);
            payload.addProperty("vnp_Version", version);
            payload.addProperty("vnp_Command", command);
            payload.addProperty("vnp_TmnCode", vnpayTmnCode);
            payload.addProperty("vnp_TransactionType", transactionType);
            payload.addProperty("vnp_TxnRef", txnRef);
            payload.addProperty("vnp_Amount", Long.parseLong(amount));
            payload.addProperty("vnp_OrderInfo", orderInfo);
            payload.addProperty("vnp_TransactionNo", transactionNo);
            payload.addProperty("vnp_TransactionDate", transactionDate);
            payload.addProperty("vnp_CreateBy", createBy);
            payload.addProperty("vnp_CreateDate", createDate);
            payload.addProperty("vnp_IpAddr", ipAddr);
            payload.addProperty("vnp_SecureHash", secureHash);

            RequestBody body = RequestBody.create(payload.toString(), MediaType.parse("application/json; charset=utf-8"));
            Request httpReq = new Request.Builder()
                    .url(vnpayApiQueryUrl)
                    .post(body)
                    .build();

            try (Response response = httpClient.newCall(httpReq).execute()) {
                if (response.code() >= 500 || response.body() == null) {
                    log.warn("VNPay refund API ambiguous HTTP {} for {}: querying status before deciding", response.code(), txnRef);
                    return verifyExistingVNPayRefundStatus(payment);
                }
                String resBody = response.body().string();
                JsonObject resJson = gson.fromJson(resBody, JsonObject.class);
                if (!verifyVNPayApiResponseSignature(resJson, "refund", txnRef)) {
                    log.warn("Invalid/missing VNPay signature on refund response for {}", txnRef);
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }

                String vnpRespCode = getJsonString(resJson, "vnp_ResponseCode");
                String txnStatus = getJsonString(resJson, "vnp_TransactionStatus");
                log.info("VNPay refund response for {}: code={}, txnStatus={}", txnRef, vnpRespCode, txnStatus);

                if ("00".equals(vnpRespCode)) {
                    if ("00".equals(txnStatus)) {
                        return ExternalRefundOutcome.SUCCESS;
                    }
                    // 05 = đang xử lý, 06 = đã gửi yêu cầu sang ngân hàng -> chưa phải trạng thái cuối
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }
                if (vnpRespCode == null || "99".equals(vnpRespCode) || "02".equals(vnpRespCode) || "94".equals(vnpRespCode)) {
                    return verifyExistingVNPayRefundStatus(payment);
                }
                // Truy vấn lại querydr để chắc chắn giao dịch gốc chưa bị hoàn phía VNPay trước khi fallback
                return verifyExistingVNPayRefundStatus(payment);
            }
        } catch (Exception e) {
            log.warn("VNPay refund API exception for {}: {} - querying status before fallback", payment.getOrderId(), e.getMessage());
            return verifyExistingVNPayRefundStatus(payment);
        }
    }

    private ExternalRefundOutcome verifyExistingVNPayRefundStatus(Payment payment) {
        String transactionDate = resolveOriginalTransactionDate(payment);
        if (transactionDate == null || vnpayTmnCode == null || vnpayHashSecret == null) {
            return ExternalRefundOutcome.AMBIGUOUS_PENDING;
        }
        try {
            String requestId = "QRY_" + payment.getId() + "_" + System.currentTimeMillis();
            String version = "2.1.0";
            String command = "querydr";
            String txnRef = payment.getOrderId();
            String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);
            String ipAddr = "127.0.0.1";
            String orderInfo = "Truy van trang thai hoan tien " + txnRef;

            String hashData = String.join("|",
                    requestId, version, command, vnpayTmnCode,
                    txnRef, transactionDate, createDate, ipAddr, orderInfo);
            String secureHash = hmacSHA512(vnpayHashSecret, hashData);

            JsonObject payload = new JsonObject();
            payload.addProperty("vnp_RequestId", requestId);
            payload.addProperty("vnp_Version", version);
            payload.addProperty("vnp_Command", command);
            payload.addProperty("vnp_TmnCode", vnpayTmnCode);
            payload.addProperty("vnp_TxnRef", txnRef);
            payload.addProperty("vnp_OrderInfo", orderInfo);
            if (payment.getMomoTransId() != null) {
                payload.addProperty("vnp_TransactionNo", payment.getMomoTransId());
            }
            payload.addProperty("vnp_TransactionDate", transactionDate);
            payload.addProperty("vnp_CreateDate", createDate);
            payload.addProperty("vnp_IpAddr", ipAddr);
            payload.addProperty("vnp_SecureHash", secureHash);

            RequestBody body = RequestBody.create(payload.toString(), MediaType.parse("application/json; charset=utf-8"));
            Request httpReq = new Request.Builder()
                    .url(vnpayApiQueryUrl)
                    .post(body)
                    .build();

            try (Response response = httpClient.newCall(httpReq).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }
                String resBody = response.body().string();
                JsonObject resJson = gson.fromJson(resBody, JsonObject.class);
                if (!verifyVNPayApiResponseSignature(resJson, "querydr", txnRef)) {
                    log.warn("Invalid/missing VNPay signature on querydr response for {}", txnRef);
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }

                String vnpRespCode = getJsonString(resJson, "vnp_ResponseCode");
                String txnStatus = getJsonString(resJson, "vnp_TransactionStatus");
                String txnType = getJsonString(resJson, "vnp_TransactionType");

                if (!"00".equals(vnpRespCode)) {
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }

                // 05 = VNPAY đang xử lý hoàn tiền, 06 = đã gửi yêu cầu sang ngân hàng -> phải chờ đối soát, KHÔNG đánh dấu REFUNDED
                if ("05".equals(txnStatus) || "06".equals(txnStatus) || "07".equals(txnStatus)) {
                    return ExternalRefundOutcome.AMBIGUOUS_PENDING;
                }

                // Nếu querydr trả về giao dịch hoàn ("02"/"03") đã hoàn tất "00" -> SUCCESS
                if (("02".equals(txnType) || "03".equals(txnType)) && "00".equals(txnStatus)) {
                    return ExternalRefundOutcome.SUCCESS;
                }

                // Giao dịch PAY gốc ("01" hoặc không phải hoàn) vẫn ở trạng thái 00 (chưa hoàn tiền phía VNPay) -> an toàn fallback ví điểm
                if ("00".equals(txnStatus) || "09".equals(txnStatus)) {
                    return ExternalRefundOutcome.DEFINITE_REJECT;
                }

                return ExternalRefundOutcome.AMBIGUOUS_PENDING;
            }
        } catch (Exception e) {
            log.warn("VNPay querydr failed for {}: {}", payment.getOrderId(), e.getMessage());
            return ExternalRefundOutcome.AMBIGUOUS_PENDING;
        }
    }

    /**
     * Trả về vnp_CreateDate của yêu cầu PAY ban đầu theo quy định VNPay;
     * fallback sang vnpPayDate chỉ khi dữ liệu cũ chưa lưu vnpCreateDate.
     */
    private String resolveOriginalTransactionDate(Payment payment) {
        if (payment.getVnpCreateDate() != null && !payment.getVnpCreateDate().isBlank()) {
            return payment.getVnpCreateDate();
        }
        if (payment.getVnpPayDate() != null && !payment.getVnpPayDate().isBlank()) {
            return payment.getVnpPayDate();
        }
        return null;
    }

    private boolean verifyVNPayApiResponseSignature(JsonObject resJson, String expectedCommand, String expectedTxnRef) {
        if (resJson == null || vnpayHashSecret == null || vnpayHashSecret.isBlank()) {
            return false;
        }
        String receivedHash = getJsonString(resJson, "vnp_SecureHash");
        if (receivedHash == null || receivedHash.isBlank()) {
            return false;
        }
        String command = getJsonString(resJson, "vnp_Command");
        if (command == null || command.isBlank() || !expectedCommand.equalsIgnoreCase(command)) {
            return false;
        }
        String tmnCode = getJsonString(resJson, "vnp_TmnCode");
        if (tmnCode == null || tmnCode.isBlank()) {
            return false;
        }
        if (vnpayTmnCode != null && !vnpayTmnCode.isBlank() && !vnpayTmnCode.equals(tmnCode)) {
            return false;
        }
        String txnRef = getJsonString(resJson, "vnp_TxnRef");
        if (txnRef == null || txnRef.isBlank()) {
            return false;
        }
        if (expectedTxnRef != null && !expectedTxnRef.equals(txnRef)) {
            return false;
        }

        List<String> parts = new ArrayList<>();
        for (String field : VNPAY_API_COMMON_RESPONSE_FIELDS) {
            String val = getJsonString(resJson, field);
            parts.add(val != null ? val : "");
        }
        // Theo đặc tả querydr 2.1.0 của VNPay, chuỗi checksum luôn gồm cả vnp_PromotionCode và vnp_PromotionAmount (rỗng "" nếu không có)
        if ("querydr".equalsIgnoreCase(expectedCommand)) {
            String promoCode = getJsonString(resJson, "vnp_PromotionCode");
            String promoAmt = getJsonString(resJson, "vnp_PromotionAmount");
            parts.add(promoCode != null ? promoCode : "");
            parts.add(promoAmt != null ? promoAmt : "");
        }

        try {
            String expectedHash = hmacSHA512(vnpayHashSecret, String.join("|", parts));
            return MessageDigest.isEqual(
                    expectedHash.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                    receivedHash.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            return false;
        }
    }

    private String getJsonString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) return null;
        return el.getAsString();
    }

    @Override
    @Transactional
    public PaymentResponse cancelPayment(Long paymentId, String reason) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw new RuntimeException("Chỉ có thể hủy giao dịch đang chờ xử lý");
        }

        Long currentUserId = getCurrentUserId();
        if (!payment.getUser().getId().equals(currentUserId)) {
            throw new AccessDeniedException("Bạn không có quyền hủy giao dịch này");
        }

        payment.setStatus(PaymentStatus.CANCELLED);
        if (payment.getOrderStatus() != null) {
            payment.setOrderStatus(OrderStatus.CANCELLED);
        }
        payment.setMessage(reason);
        payment.setCompletedAt(LocalDateTime.now());

        paymentRepo.save(payment);

        notificationService.sendRealTimeNotification(payment.getUser().getId(),
                "Giao dịch " + payment.getOrderId() + " đã được hủy.", "PAYMENT_CANCELLED");

        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public CreatePaymentResponse createOrderPaymentForNegotiation(Long buyerId, Long bikePostId, Long amount, String description) throws Exception {
        Users buyer = userRepository.findById(buyerId)
                .orElseThrow(() -> new RuntimeException("Buyer không tồn tại"));
        BikePost bikePost = lockAndValidatePurchasablePost(bikePostId, buyerId, true);

        long fullPrice = Math.round(bikePost.getPrice());
        if (amount == null || amount < MIN_PAYMENT_AMOUNT || amount > fullPrice) {
            throw new RuntimeException("Số tiền thương lượng không hợp lệ (từ 10,000 VND đến giá niêm yết)");
        }

        Users seller = bikePost.getUserId() != null
                ? userRepository.findById(bikePost.getUserId()).orElse(null)
                : null;

        String orderId = "ORDER_" + System.currentTimeMillis() + "_" + buyerId;
        String desc = description != null ? description : "Thanh toan don hang " + orderId;
        String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);

        Payment payment = Payment.builder()
                .user(buyer)
                .seller(seller)
                .bikePost(bikePost)
                .orderId(orderId)
                .amount(amount)
                .description(desc)
                .status(PaymentStatus.PENDING)
                .type(PaymentType.ORDER_PAYMENT)
                .orderStatus(OrderStatus.PENDING_PAYMENT)
                .referenceId(bikePostId)
                .vnpCreateDate(createDate)
                .build();
        paymentRepo.save(payment);

        String vnpayUrl = generateVNPayUrl(orderId, amount, createDate);
        return CreatePaymentResponse.builder()
                .orderId(orderId)
                .amount(amount)
                .description(desc)
                .paymentUrl(vnpayUrl)
                .message("Tạo link thanh toán thành công")
                .success(true)
                .mockEnabled(appPaymentMock)
                .build();
    }

    @Override
    @Transactional
    public CreatePaymentResponse createInspectionPayment(Long sellerId, Long inspectionId, Double fee) throws Exception {
        Users seller = userRepository.findById(sellerId)
                .orElseThrow(() -> new RuntimeException("Seller không tồn tại"));

        long amount = fee != null ? Math.max(MIN_PAYMENT_AMOUNT, Math.round(fee)) : MIN_PAYMENT_AMOUNT;

        String orderId = "INSP_" + System.currentTimeMillis() + "_" + sellerId;
        String desc = "Phi kiem dinh xe - ID " + inspectionId;
        String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);

        Payment payment = Payment.builder()
                .user(seller)
                .orderId(orderId)
                .amount(amount)
                .description(desc)
                .status(PaymentStatus.PENDING)
                .type(PaymentType.INSPECTION_FEE)
                .referenceId(inspectionId)
                .vnpCreateDate(createDate)
                .build();
        paymentRepo.save(payment);

        String vnpayUrl = generateVNPayUrl(orderId, amount, createDate);
        return CreatePaymentResponse.builder()
                .orderId(orderId)
                .amount(amount)
                .description(desc)
                .paymentUrl(vnpayUrl)
                .message("Tạo link thanh toán phí kiểm định thành công")
                .success(true)
                .mockEnabled(appPaymentMock)
                .build();
    }

    @Override
    @Transactional
    public PaymentResponse submitDelivery(Long paymentId, Long sellerId, DeliveryUpdateRequest request) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getBikePost() == null || !payment.getBikePost().getUser().getId().equals(sellerId)) {
            throw new AccessDeniedException("Bạn không phải người bán của đơn hàng này");
        }

        if (payment.getOrderStatus() != OrderStatus.PAID_WAITING_DELIVERY) {
            throw new RuntimeException("Đơn hàng không ở trạng thái chờ giao hàng");
        }

        payment.setDeliveryMethod(request.getDeliveryMethod());
        payment.setDeliveryEvidenceUrls(request.getDeliveryEvidenceUrls());
        payment.setOrderStatus(OrderStatus.IN_DELIVERY);
        paymentRepo.save(payment);

        Long buyerId = payment.getUser() != null ? payment.getUser().getId() : null;
        realtimeNotificationService.notifyOrderStatusChange(buyerId, sellerId, paymentId, OrderStatus.IN_DELIVERY.name());

        return paymentMapper.toResponse(payment);
    }

    @Override
    public PaymentResponse getPaymentByOrderId(String orderId) {
        Users currentUser = getCurrentAuthenticatedUser();
        Payment payment = paymentRepo.findByOrderId(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch với mã: " + orderId));
        verifyCanAccessPayment(payment, currentUser);
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse confirmReceived(Long paymentId, Long buyerId) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (!payment.getUser().getId().equals(buyerId)) {
            throw new AccessDeniedException("Bạn không phải người mua của đơn hàng này");
        }

        if (payment.getOrderStatus() != OrderStatus.IN_DELIVERY) {
            throw new RuntimeException("Đơn hàng không ở trạng thái đang giao");
        }

        LocalDateTime now = LocalDateTime.now();
        payment.setOrderStatus(OrderStatus.DELIVERED);
        payment.setDeliveredAt(now);
        if (payment.getType() != PaymentType.DIRECT_PAYMENT) {
            payment.setAutoReleaseAt(now.plusDays(7));
        }
        paymentRepo.save(payment);

        Long sellerId = payment.getBikePost() != null && payment.getBikePost().getUser() != null
                ? payment.getBikePost().getUser().getId()
                : (payment.getSeller() != null ? payment.getSeller().getId() : null);
        realtimeNotificationService.notifyOrderStatusChange(buyerId, sellerId, paymentId, OrderStatus.DELIVERED.name());

        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse cancelRequest(Long paymentId, Long buyerId, String reason) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (!payment.getUser().getId().equals(buyerId)) {
            throw new AccessDeniedException("Bạn không phải người mua của đơn hàng này");
        }

        if (payment.getOrderStatus() != OrderStatus.PAID_WAITING_DELIVERY) {
            throw new RuntimeException("Chỉ có thể yêu cầu hủy khi đơn hàng chưa được giao");
        }

        payment.setOrderStatus(OrderStatus.RETURN_REQUESTED);
        payment.setRefundReason(reason);
        paymentRepo.save(payment);

        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse releaseEscrow(Long paymentId, Long adminId, String adminNote) {
        Users admin = userRepository.findById(adminId)
                .orElseThrow(() -> new RuntimeException("Admin không tồn tại"));
        if (admin.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Chỉ Admin mới có quyền giải phóng escrow");
        }

        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            throw new RuntimeException("Giao dịch này đã được hoàn tiền");
        }

        if (payment.getReleasedAt() != null) {
            throw new RuntimeException("Escrow đã được xử lý cho đơn hàng này");
        }

        Long escrowAmt = payment.getEscrowPoints();
        if (escrowAmt == null || escrowAmt <= 0) {
            throw new RuntimeException("Không có điểm escrow để giải phóng");
        }

        Users seller = resolveSeller(payment);
        long sellerBalanceAfter = (seller.getPoint() != null ? seller.getPoint().longValue() : 0L) + escrowAmt;
        seller.setPoint((int) sellerBalanceAfter);
        userRepository.save(seller);

        recordPointTransaction(seller, payment, PointTransactionType.ESCROW_RELEASE,
                escrowAmt, sellerBalanceAfter, "Giải phóng escrow cho người bán - đơn " + payment.getOrderId());

        LocalDateTime now = LocalDateTime.now();
        payment.setEscrowPoints(0L);
        payment.setReleasedAt(now);
        payment.setOrderStatus(OrderStatus.COMPLETED);
        payment.setCompletedAt(now);
        payment.setAdminNote(adminNote);
        paymentRepo.save(payment);

        if (adminNote != null && !adminNote.isEmpty()) {
            notificationService.sendRealTimeNotification(seller.getId(),
                    "Admin đã giải phóng " + escrowAmt + " điểm escrow vào ví của bạn: " + adminNote, "ESCROW_RELEASED");
        }

        log.info("Released {} escrow points to seller {} for payment {}", escrowAmt, seller.getId(), payment.getOrderId());
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse refundEscrow(Long paymentId, Long adminId, String adminNote) {
        Users admin = userRepository.findById(adminId)
                .orElseThrow(() -> new RuntimeException("Admin không tồn tại"));
        if (admin.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Chỉ Admin mới có quyền hoàn điểm escrow");
        }

        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch"));

        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            throw new RuntimeException("Giao dịch này đã được hoàn tiền");
        }

        if (payment.getReleasedAt() != null) {
            throw new RuntimeException("Escrow đã được xử lý cho đơn hàng này");
        }

        Long escrowAmt = payment.getEscrowPoints();
        if (escrowAmt == null || escrowAmt <= 0) {
            throw new RuntimeException("Không có điểm escrow để hoàn lại");
        }

        Users buyer = payment.getUser();
        long buyerBalanceAfter = (buyer.getPoint() != null ? buyer.getPoint().longValue() : 0L) + escrowAmt;
        buyer.setPoint((int) buyerBalanceAfter);
        userRepository.save(buyer);

        recordPointTransaction(buyer, payment, PointTransactionType.ESCROW_REFUND,
                escrowAmt, buyerBalanceAfter,
                "Hoàn điểm escrow vào ví CycleMart - đơn " + payment.getOrderId());

        LocalDateTime now = LocalDateTime.now();
        payment.setEscrowPoints(0L);
        payment.setReleasedAt(now);
        payment.setOrderStatus(OrderStatus.CANCELLED);
        payment.setStatus(PaymentStatus.REFUNDED);
        payment.setRefundMethod(PaymentRefundStateHelper.METHOD_CYCLEMART_POINTS);
        payment.setRefundReason(adminNote);
        payment.setRefundedAt(now);
        payment.setRefundedBy(admin);
        payment.setAdminNote(adminNote);
        payment.setMessage("Đã hoàn " + escrowAmt + " điểm escrow vào ví CycleMart (có thể rút về ngân hàng)");
        paymentRepo.save(payment);

        if (payment.getBikePost() != null && payment.getBikePost().getPostStatus() == PostStatus.SOLD) {
            BikePost post = bikePostRepository.findByIdWithLock(payment.getBikePost().getId()).orElse(payment.getBikePost());
            if (post.getPostStatus() == PostStatus.SOLD) {
                post.setPostStatus(PostStatus.APPROVED);
                bikePostRepository.save(post);
            }
        }

        String notifyNote = (adminNote != null && !adminNote.isEmpty()) ? " (" + adminNote + ")" : "";
        notificationService.sendRealTimeNotification(buyer.getId(),
                "Đã hoàn " + escrowAmt + " điểm escrow vào ví CycleMart của bạn (có thể rút về ngân hàng tại mục Điểm của tôi)" + notifyNote,
                "ESCROW_REFUNDED");

        log.info("Refunded {} escrow points to buyer {} for payment {}", escrowAmt, buyer.getId(), payment.getOrderId());
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public void autoReleaseExpiredEscrows() {
        LocalDateTime now = LocalDateTime.now();
        List<Payment> readyOrders = paymentRepo.findOrdersReadyForAutoRelease(now);

        for (Payment candidate : readyOrders) {
            try {
                Payment payment = paymentRepo.findByIdWithLock(candidate.getId()).orElse(null);
                if (payment == null
                        || payment.getStatus() == PaymentStatus.REFUNDED
                        || payment.getOrderStatus() != OrderStatus.DELIVERED
                        || payment.getReleasedAt() != null
                        || disputeRepository.existsByPaymentId(payment.getId())) {
                    continue;
                }

                Long escrowAmt = payment.getEscrowPoints();
                if (escrowAmt == null || escrowAmt <= 0) {
                    continue;
                }

                Users seller = resolveSeller(payment);
                long sellerBalanceAfter = (seller.getPoint() != null ? seller.getPoint().longValue() : 0L) + escrowAmt;
                seller.setPoint((int) sellerBalanceAfter);
                userRepository.save(seller);

                String note = "Hệ thống tự động giải phóng escrow sau 7 ngày không có tranh chấp - đơn " + payment.getOrderId();
                recordPointTransaction(seller, payment, PointTransactionType.ESCROW_RELEASE,
                        escrowAmt, sellerBalanceAfter, note);

                payment.setEscrowPoints(0L);
                payment.setReleasedAt(now);
                payment.setOrderStatus(OrderStatus.COMPLETED);
                payment.setCompletedAt(now);
                payment.setAdminNote("Hệ thống tự động giải phóng escrow sau 7 ngày");
                paymentRepo.save(payment);

                notificationService.sendRealTimeNotification(seller.getId(),
                        "Đơn hàng " + payment.getOrderId() + " đã hoàn tất sau 7 ngày. +" + escrowAmt + " điểm đã được chuyển vào ví của bạn.",
                        "ESCROW_RELEASED");

                if (payment.getUser() != null) {
                    realtimeNotificationService.notifyOrderStatusChange(
                            payment.getUser().getId(), seller.getId(), payment.getId(), OrderStatus.COMPLETED.name());
                }

                log.info("Auto-released {} escrow points to seller {} for payment {}", escrowAmt, seller.getId(), payment.getOrderId());
            } catch (Exception e) {
                log.error("Failed to auto-release escrow for payment {}", candidate.getOrderId(), e);
            }
        }
    }

    @Override
    public boolean isMockEnabled() {
        return appPaymentMock;
    }

    @Override
    @Transactional
    public String generateFreshPaymentUrl(String orderId, Long amount) throws Exception {
        String createDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);
        paymentRepo.findByOrderId(orderId).ifPresent(p -> {
            p.setVnpCreateDate(createDate);
            paymentRepo.save(p);
        });
        return generateVNPayUrl(orderId, amount, createDate);
    }

    @Override
    @Transactional
    public PaymentResponse createDirectPayment(Long buyerId, Long bikePostId, String address, String description) {
        Users buyer = userRepository.findById(buyerId)
                .orElseThrow(() -> new RuntimeException("Người mua không tồn tại"));
        BikePost bikePost = lockAndValidatePurchasablePost(bikePostId, buyerId, false);

        if (Boolean.TRUE.equals(bikePost.getIsVerified())) {
            throw new RuntimeException("Xe đã kiểm định phải thanh toán online (escrow)");
        }

        Users seller = bikePost.getUserId() != null
                ? userRepository.findById(bikePost.getUserId()).orElse(null)
                : null;

        String orderId = "COD_" + System.currentTimeMillis() + "_" + buyerId;
        String desc = description != null ? description : "Mua xe COD - " + orderId;
        String deadlineLabel = formatCodDeadlineLabel();

        Payment payment = Payment.builder()
                .user(buyer)
                .seller(seller)
                .bikePost(bikePost)
                .orderId(orderId)
                .amount(Math.round(bikePost.getPrice()))
                .description(desc)
                .status(PaymentStatus.PENDING)
                .type(PaymentType.DIRECT_PAYMENT)
                .orderStatus(OrderStatus.PENDING_SELLER_CONFIRMATION)
                .address(address)
                .sellerConfirmationDeadline(LocalDateTime.now().plusMinutes(codConfirmationTimeoutMinutes))
                .build();

        paymentRepo.save(payment);

        if (seller != null) {
            realtimeNotificationService.notifyOrderStatusChange(
                    buyerId, seller.getId(), payment.getId(), OrderStatus.PENDING_SELLER_CONFIRMATION.name());
            notificationService.sendRealTimeNotification(seller.getId(),
                    "Bạn có đơn hàng COD mới cần xác nhận trong " + deadlineLabel + "! Mã đơn: " + orderId, "NEW_COD_ORDER");
        }

        log.info("Created DIRECT_PAYMENT order {} for bikePost {}", orderId, bikePostId);
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse sellerConfirmOrder(Long paymentId, Long sellerId) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));

        if (payment.getBikePost() == null || !payment.getBikePost().getUserId().equals(sellerId)) {
            throw new AccessDeniedException("Bạn không phải người bán của đơn hàng này");
        }

        if (payment.getType() != PaymentType.DIRECT_PAYMENT) {
            throw new RuntimeException("Chỉ áp dụng cho đơn COD");
        }

        if (payment.getOrderStatus() != OrderStatus.PENDING_SELLER_CONFIRMATION) {
            throw new RuntimeException("Đơn hàng không ở trạng thái chờ xác nhận");
        }

        if (payment.getSellerConfirmationDeadline() != null
                && payment.getSellerConfirmationDeadline().isBefore(LocalDateTime.now())) {
            payment.setOrderStatus(OrderStatus.CANCELLED);
            payment.setStatus(PaymentStatus.CANCELLED);
            payment.setMessage("Tự động hủy: Đã quá hạn xác nhận " + formatCodDeadlineLabel());
            paymentRepo.save(payment);
            throw new RuntimeException("Đơn hàng COD đã quá thời hạn xác nhận " + formatCodDeadlineLabel());
        }

        BikePost post = bikePostRepository.findByIdWithLock(payment.getBikePost().getId())
                .orElseThrow(() -> new RuntimeException("Bài đăng không tồn tại"));
        if (post.getPostStatus() != PostStatus.APPROVED) {
            throw new RuntimeException("Bài đăng đã được bán hoặc không còn khả dụng");
        }

        payment.setOrderStatus(OrderStatus.IN_DELIVERY);
        post.setPostStatus(PostStatus.SOLD);
        bikePostRepository.save(post);
        paymentRepo.save(payment);

        Long buyerId = payment.getUser() != null ? payment.getUser().getId() : null;
        realtimeNotificationService.notifyOrderStatusChange(buyerId, sellerId, paymentId, OrderStatus.IN_DELIVERY.name());
        if (buyerId != null) {
            notificationService.sendRealTimeNotification(buyerId,
                    "Seller đã xác nhận đơn hàng " + payment.getOrderId() + "! Seller sẽ liên hệ và giao hàng trực tiếp, vui lòng chuẩn bị tiền mặt.", "COD_ORDER_CONFIRMED");
        }

        log.info("Seller {} confirmed COD order {}", sellerId, payment.getOrderId());
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public PaymentResponse sellerRejectOrder(Long paymentId, Long sellerId, String reason) {
        Payment payment = paymentRepo.findByIdWithLock(paymentId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đơn hàng"));

        if (payment.getBikePost() == null || !payment.getBikePost().getUserId().equals(sellerId)) {
            throw new AccessDeniedException("Bạn không phải người bán của đơn hàng này");
        }

        if (payment.getType() != PaymentType.DIRECT_PAYMENT) {
            throw new RuntimeException("Chỉ áp dụng cho đơn COD");
        }

        if (payment.getOrderStatus() != OrderStatus.PENDING_SELLER_CONFIRMATION) {
            throw new RuntimeException("Đơn hàng không ở trạng thái chờ xác nhận");
        }

        payment.setOrderStatus(OrderStatus.CANCELLED);
        payment.setStatus(PaymentStatus.CANCELLED);
        payment.setSellerRejectionReason(reason);

        LocalDateTime startOfMonth = LocalDateTime.now().withDayOfMonth(1).withHour(0).withMinute(0).withSecond(0);
        long rejectionCount = paymentRepo.countSellerRejectionsThisMonth(sellerId, startOfMonth);
        payment.setSellerRejectionCount((int) rejectionCount + 1);

        paymentRepo.save(payment);

        Long buyerId = payment.getUser() != null ? payment.getUser().getId() : null;
        if (buyerId != null) {
            notificationService.sendRealTimeNotification(buyerId,
                    "Đơn hàng COD " + payment.getOrderId() + " đã bị từ chối. Lý do: " + reason, "COD_ORDER_REJECTED");
        }

        if (rejectionCount + 1 >= 3) {
            notificationService.sendRealTimeNotification(sellerId,
                    "Cảnh báo: Bạn đã từ chối " + (rejectionCount + 1) + " đơn hàng trong tháng này. Tài khoản có thể bị hạn chế.", "SELLER_REJECTION_WARNING");
            log.warn("Seller {} has rejected {} orders this month - threshold exceeded", sellerId, rejectionCount + 1);
        }

        log.info("Seller {} rejected COD order {} - reason: {}", sellerId, payment.getOrderId(), reason);
        return paymentMapper.toResponse(payment);
    }

    @Override
    @Transactional
    public void autoCancelExpiredSellerConfirmations() {
        List<Payment> expiredOrders = paymentRepo.findExpiredSellerConfirmations(LocalDateTime.now());
        String deadlineLabel = formatCodDeadlineLabel();

        for (Payment candidate : expiredOrders) {
            Payment payment = paymentRepo.findByIdWithLock(candidate.getId()).orElse(null);
            if (payment == null || payment.getOrderStatus() != OrderStatus.PENDING_SELLER_CONFIRMATION) {
                continue;
            }
            payment.setOrderStatus(OrderStatus.CANCELLED);
            payment.setStatus(PaymentStatus.CANCELLED);
            payment.setMessage("Tự động hủy: Seller không phản hồi trong " + deadlineLabel);
            paymentRepo.save(payment);

            Long buyerId = payment.getUser() != null ? payment.getUser().getId() : null;
            Long sellerId = payment.getSeller() != null ? payment.getSeller().getId() : null;

            if (buyerId != null) {
                notificationService.sendRealTimeNotification(buyerId,
                        "Đơn hàng COD " + payment.getOrderId() + " đã bị tự động hủy vì seller không phản hồi trong " + deadlineLabel + ".", "COD_AUTO_CANCELLED");
            }
            if (sellerId != null) {
                notificationService.sendRealTimeNotification(sellerId,
                        "Đơn hàng COD " + payment.getOrderId() + " đã bị tự động hủy do không phản hồi đúng hạn.", "COD_AUTO_CANCELLED");
            }

            log.info("Auto-cancelled expired COD order: {}", payment.getOrderId());
        }

        if (!expiredOrders.isEmpty()) {
            log.info("Auto-cancelled {} expired COD seller confirmation(s)", expiredOrders.size());
        }
    }

    private String formatCodDeadlineLabel() {
        if (codConfirmationTimeoutMinutes >= 60 && codConfirmationTimeoutMinutes % 60 == 0) {
            return (codConfirmationTimeoutMinutes / 60) + " giờ";
        }
        return codConfirmationTimeoutMinutes + " phút";
    }

    private Users resolveSeller(Payment payment) {
        if (payment.getBikePost() != null && payment.getBikePost().getUser() != null) {
            return payment.getBikePost().getUser();
        }
        if (payment.getSeller() != null) {
            return payment.getSeller();
        }
        throw new RuntimeException("Không xác định được người bán");
    }

    private void verifyCanAccessPayment(Payment payment, Users currentUser) {
        if (currentUser.getRole() == Role.ADMIN) {
            return;
        }
        Long currentUserId = currentUser.getId();
        boolean isBuyer = payment.getUser() != null && payment.getUser().getId().equals(currentUserId);
        boolean isSeller = (payment.getSeller() != null && payment.getSeller().getId().equals(currentUserId))
                || (payment.getBikePost() != null && payment.getBikePost().getUserId() != null
                    && payment.getBikePost().getUserId().equals(currentUserId));
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException("Bạn không có quyền xem giao dịch này");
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

    private List<PaymentResponse> enrichWithHasRated(List<PaymentResponse> responses) {
        if (responses.isEmpty()) return responses;
        Set<Long> ids = responses.stream().map(PaymentResponse::getId).collect(Collectors.toSet());
        Set<Long> ratedIds = sellerRatingRepository.findRatedPaymentIds(ids);
        responses.forEach(r -> r.setHasRated(ratedIds.contains(r.getId())));
        return responses;
    }

    private Users getCurrentAuthenticatedUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Users user) {
            return user;
        }
        throw new RuntimeException("Người dùng chưa đăng nhập");
    }

    private Long getCurrentUserId() {
        return getCurrentAuthenticatedUser().getId();
    }

    private String generateVNPayUrl(String orderId, Long amount, String createDate) throws Exception {
        LocalDateTime now = LocalDateTime.parse(createDate, VNPAY_DATE_FORMAT);
        LocalDateTime expire = now.plusMinutes(pendingPaymentTimeoutMinutes);

        Map<String, String> vnpParams = new HashMap<>();
        vnpParams.put("vnp_Version", "2.1.0");
        vnpParams.put("vnp_Command", "pay");
        vnpParams.put("vnp_TmnCode", vnpayTmnCode);
        vnpParams.put("vnp_Amount", String.valueOf(amount * 100)); // VNPay uses cents
        vnpParams.put("vnp_CurrCode", "VND");
        vnpParams.put("vnp_TxnRef", orderId);
        vnpParams.put("vnp_OrderInfo", "Thanh toan don hang " + orderId);
        vnpParams.put("vnp_OrderType", "other");
        vnpParams.put("vnp_Locale", "vn");
        vnpParams.put("vnp_ReturnUrl", vnpayReturnUrl);
        vnpParams.put("vnp_IpAddr", "127.0.0.1");
        vnpParams.put("vnp_CreateDate", createDate);
        vnpParams.put("vnp_ExpireDate", expire.format(VNPAY_DATE_FORMAT));

        List<String> fieldNames = new ArrayList<>(vnpParams.keySet());
        Collections.sort(fieldNames);

        StringBuilder hashData = new StringBuilder();
        StringBuilder query = new StringBuilder();

        for (String fieldName : fieldNames) {
            String fieldValue = vnpParams.get(fieldName);
            if (fieldValue != null && !fieldValue.isEmpty()) {
                String encodedName = URLEncoder.encode(fieldName, StandardCharsets.UTF_8);
                String encodedValue = URLEncoder.encode(fieldValue, StandardCharsets.UTF_8);
                if (hashData.length() > 0) {
                    hashData.append('&');
                    query.append('&');
                }
                hashData.append(encodedName).append('=').append(encodedValue);
                query.append(encodedName).append('=').append(encodedValue);
            }
        }

        String vnpSecureHash = hmacSHA512(vnpayHashSecret, hashData.toString());
        query.append("&vnp_SecureHash=").append(vnpSecureHash);

        return vnpayApiUrl + "?" + query;
    }

    private String hmacSHA512(String key, String data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA512");
        SecretKeySpec secretKeySpec = new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA512");
        mac.init(secretKeySpec);
        byte[] rawHmac = mac.doFinal(data.getBytes(StandardCharsets.UTF_8));

        StringBuilder hex = new StringBuilder();
        for (byte b : rawHmac) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }

    @Override
    @Transactional
    public void handleVNPayReturn(Map<String, String> params) throws Exception {
        processVNPayLogic(params);
    }

    @Override
    @Transactional
    public void handleVNPayIPN(Map<String, String> params) throws Exception {
        processVNPayLogic(params);
    }

    @Override
    @Transactional
    public PaymentResponse processMockPayment(String orderId, String responseCode) {
        if (!appPaymentMock) {
            throw new RuntimeException("Chức năng thanh toán giả lập đã tắt trên hệ thống");
        }
        Users currentUser = getCurrentAuthenticatedUser();
        Payment payment = paymentRepo.findByOrderIdWithLock(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch: " + orderId));
        if (!payment.getUser().getId().equals(currentUser.getId()) && currentUser.getRole() != Role.ADMIN) {
            throw new AccessDeniedException("Bạn không có quyền thao tác giao dịch này");
        }
        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw new RuntimeException("Giao dịch không còn ở trạng thái chờ thanh toán");
        }

        String txnStatus = "00".equals(responseCode) ? "00" : responseCode;
        String mockTxnNo = "MOCK_" + System.currentTimeMillis();
        String mockPayDate = LocalDateTime.now(VN_ZONE).format(VNPAY_DATE_FORMAT);
        applyVNPayOutcome(payment, responseCode, txnStatus, mockTxnNo, mockPayDate);
        return paymentMapper.toResponse(payment);
    }

    private void processVNPayLogic(Map<String, String> params) throws Exception {
        if (params == null || params.isEmpty()) {
            throw new RuntimeException("Thiếu tham số callback VNPay");
        }

        String receivedHash = params.get("vnp_SecureHash");
        if (receivedHash == null || receivedHash.isBlank()) {
            throw new SecurityException("Thiếu chữ ký xác thực vnp_SecureHash");
        }

        if (vnpayHashSecret == null || vnpayHashSecret.isBlank()) {
            throw new IllegalStateException("Chưa cấu hình vnpay.hashSecret");
        }

        // Xác thực chữ ký HMAC-SHA512 trên tất cả tham số vnp_* (trừ vnp_SecureHash và vnp_SecureHashType)
        List<String> fieldNames = new ArrayList<>();
        for (String key : params.keySet()) {
            if ("vnp_SecureHash".equals(key) || "vnp_SecureHashType".equals(key)) {
                continue;
            }
            if (key != null && key.startsWith("vnp_")) {
                fieldNames.add(key);
            }
        }
        Collections.sort(fieldNames);

        StringBuilder hashData = new StringBuilder();
        for (String fieldName : fieldNames) {
            String fieldValue = params.get(fieldName);
            if (fieldValue != null && !fieldValue.isEmpty()) {
                if (hashData.length() > 0) {
                    hashData.append('&');
                }
                hashData.append(URLEncoder.encode(fieldName, StandardCharsets.UTF_8))
                        .append('=')
                        .append(URLEncoder.encode(fieldValue, StandardCharsets.UTF_8));
            }
        }

        String expectedHash = hmacSHA512(vnpayHashSecret, hashData.toString());
        boolean hashMatches = MessageDigest.isEqual(
                expectedHash.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8),
                receivedHash.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)
        );
        if (!hashMatches) {
            log.warn("Invalid VNPay signature for txnRef={}", params.get("vnp_TxnRef"));
            throw new SecurityException("Chữ ký VNPay không hợp lệ");
        }

        String tmnCode = params.get("vnp_TmnCode");
        if (tmnCode == null || tmnCode.isBlank()) {
            throw new RuntimeException("Thiếu mã TMN vnp_TmnCode");
        }
        if (vnpayTmnCode != null && !vnpayTmnCode.isBlank() && !vnpayTmnCode.equals(tmnCode)) {
            throw new RuntimeException("Mã TMN VNPay không khớp");
        }

        String currCode = params.get("vnp_CurrCode");
        if (currCode == null || currCode.isBlank() || !"VND".equalsIgnoreCase(currCode)) {
            throw new RuntimeException("Mã tiền tệ không hợp lệ hoặc bị thiếu: " + currCode);
        }

        String orderId = params.get("vnp_TxnRef");
        if (orderId == null || orderId.isBlank()) {
            throw new RuntimeException("Thiếu mã giao dịch vnp_TxnRef");
        }

        String responseCode = params.get("vnp_ResponseCode");
        if (responseCode == null || responseCode.isBlank()) {
            throw new RuntimeException("Thiếu mã phản hồi vnp_ResponseCode");
        }

        String transactionStatus = params.get("vnp_TransactionStatus");
        if (transactionStatus == null || transactionStatus.isBlank()) {
            throw new RuntimeException("Thiếu trạng thái giao dịch vnp_TransactionStatus");
        }

        String amountParam = params.get("vnp_Amount");
        if (amountParam == null || amountParam.isBlank()) {
            throw new RuntimeException("Thiếu số tiền vnp_Amount");
        }
        long vnpAmountInCents;
        try {
            vnpAmountInCents = Long.parseLong(amountParam);
        } catch (NumberFormatException e) {
            throw new RuntimeException("Số tiền vnp_Amount không hợp lệ");
        }

        Payment payment = paymentRepo.findByOrderIdWithLock(orderId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy giao dịch: " + orderId));

        if (payment.getAmount() == null || payment.getAmount() * 100 != vnpAmountInCents) {
            throw new RuntimeException("Số tiền thanh toán VNPay không khớp với đơn hàng");
        }

        if (payment.getStatus() != PaymentStatus.PENDING) {
            log.info("VNPay callback ignored (idempotent): orderId={} already in status {}", orderId, payment.getStatus());
            return;
        }

        String transactionNo = params.get("vnp_TransactionNo");
        String payDate = params.get("vnp_PayDate");

        applyVNPayOutcome(payment, responseCode, transactionStatus, transactionNo, payDate);
    }

    private void applyVNPayOutcome(Payment payment, String responseCode, String transactionStatus,
                                   String transactionNo, String payDate) {
        payment.setResponseCode(responseCode);
        if (transactionNo != null && !transactionNo.isEmpty()) {
            payment.setMomoTransId(transactionNo);
        }
        if (payDate != null && !payDate.isEmpty()) {
            payment.setVnpPayDate(payDate);
        }

        boolean isSuccess = "00".equals(responseCode) && "00".equals(transactionStatus);

        if (isSuccess) {
            payment.setStatus(PaymentStatus.SUCCESS);
            payment.setCompletedAt(LocalDateTime.now());

            int points = 0;
            if (payment.getType() != null &&
                    payment.getType() != PaymentType.PRIORITY_PACKAGE &&
                    payment.getType() != PaymentType.INSPECTION_FEE &&
                    payment.getType() != PaymentType.ORDER_PAYMENT &&
                    payment.getType() != PaymentType.ORDER_DEPOSIT) {
                points = (int) (payment.getAmount() / 1000);
            }

            payment.setPointsEarned(points);
            paymentRepo.save(payment);

            if (points > 0) {
                userService.addPoint(payment.getUser().getId(), points);
            }

            Long refId = payment.getReferenceId() != null
                    ? payment.getReferenceId()
                    : (payment.getBikePost() != null ? payment.getBikePost().getId() : null);

            if (payment.getType() != null && refId != null) {
                switch (payment.getType()) {
                    case PRIORITY_PACKAGE -> activatePriorityPackage(payment, refId);
                    case INSPECTION_FEE -> activateInspectionRequest(payment, refId);
                    case ORDER_PAYMENT -> processBikePurchase(payment, refId);
                    case ORDER_DEPOSIT -> throw new RuntimeException("ORDER_DEPOSIT chưa hỗ trợ hoàn tất mua xe");
                    default -> { }
                }
            }

            try {
                if (payment.getStatus() == PaymentStatus.SUCCESS) {
                    notificationService.sendPaymentSuccessEmail(payment);
                    String notifyMsg = "Thanh toán thành công!";
                    if (points > 0) {
                        notifyMsg += " Bạn đã được cộng " + points + " điểm.";
                    }
                    notificationService.sendRealTimeNotification(payment.getUser().getId(), notifyMsg, "PAYMENT_SUCCESS");
                }
            } catch (Exception ignored) { }

        } else {
            payment.setStatus(PaymentStatus.FAILED);
            if (payment.getOrderStatus() == OrderStatus.PENDING_PAYMENT) {
                payment.setOrderStatus(OrderStatus.CANCELLED);
            }
            payment.setCompletedAt(LocalDateTime.now());
            paymentRepo.save(payment);

            if (payment.getType() == PaymentType.INSPECTION_FEE) {
                createInspectionNotification(payment,
                        "Thanh toán kiểm định thất bại",
                        "Thanh toán phí kiểm định chưa thành công. Bạn có thể vào Dịch vụ Kiểm định để thanh toán lại.");
            }

            try {
                notificationService.sendPaymentFailedEmail(payment);
                notificationService.sendRealTimeNotification(payment.getUser().getId(),
                        "Thanh toán thất bại. Vui lòng thử lại.", "PAYMENT_FAILED");
            } catch (Exception ignored) { }
        }
    }

    private void activatePriorityPackage(Payment payment, Long subscriptionId) {
        PostPrioritySubscription sub = subscriptionRepository.findById(subscriptionId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy đăng ký gói ưu tiên ID=" + subscriptionId + " cho đơn " + payment.getOrderId()));
        sub.setIsActive(true);
        sub.setStartDate(LocalDateTime.now());
        sub.setEndDate(LocalDateTime.now().plusDays(sub.getPriorityPackage().getDurationDays()));
        subscriptionRepository.save(sub);

        BikePost post = sub.getPost();
        post.setIsPriority(true);
        bikePostRepository.save(post);
    }

    private void activateInspectionRequest(Payment payment, Long inspectionId) {
        Inspection inspection = inspectionRepository.findById(inspectionId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy yêu cầu kiểm định ID=" + inspectionId + " cho đơn " + payment.getOrderId()));
        inspection.setStatus(InspectionStatus.PENDING);
        inspectionRepository.save(inspection);

        BikePost post = inspection.getBikePost();
        post.setIsRequestedInspection(true);
        bikePostRepository.save(post);

        log.info("Thanh toán phí kiểm định thành công, inspection ID: {} -> PENDING", inspectionId);
        createInspectionNotification(payment,
                "Thanh toán kiểm định thành công",
                "Yêu cầu kiểm định của bạn đã được thanh toán và đang chờ admin phân công inspector.");
    }

    private void processBikePurchase(Payment payment, Long bikePostId) {
        BikePost post = bikePostRepository.findByIdWithLock(bikePostId)
                .orElseThrow(() -> new RuntimeException("Không tìm thấy bài đăng xe: " + bikePostId));

        Users buyer = payment.getUser();
        long escrowAmt = payment.getAmount();

        // Chống race condition: nếu xe đã bán trước khi callback này tới -> hoàn điểm vào ví CycleMart cho người mua
        if (post.getPostStatus() != PostStatus.APPROVED) {
            long balanceBefore = buyer.getPoint() != null ? buyer.getPoint().longValue() : 0L;
            long balanceAfterRefund = balanceBefore + escrowAmt;
            buyer.setPoint((int) balanceAfterRefund);
            userRepository.save(buyer);

            recordPointTransaction(buyer, payment, PointTransactionType.TOP_UP_VNPAY,
                    escrowAmt, balanceAfterRefund,
                    "Nạp điểm từ VNPay (xe đã được mua trước đó) - đơn " + payment.getOrderId());

            LocalDateTime now = LocalDateTime.now();
            payment.setStatus(PaymentStatus.REFUNDED);
            payment.setOrderStatus(OrderStatus.CANCELLED);
            payment.setEscrowPoints(0L);
            payment.setRefundMethod(PaymentRefundStateHelper.METHOD_CYCLEMART_POINTS);
            payment.setRefundReason("Xe đã được người mua khác thanh toán trước đó");
            payment.setRefundedAt(now);
            payment.setMessage("Xe đã bán trước đó - Đã hoàn " + escrowAmt + " điểm vào ví CycleMart của bạn");
            paymentRepo.save(payment);

            notificationService.sendRealTimeNotification(buyer.getId(),
                    "Xe bạn vừa thanh toán đã được người khác mua trước đó. Hệ thống đã hoàn " + escrowAmt + " điểm vào ví CycleMart của bạn.",
                    "PAYMENT_REFUNDED");
            return;
        }

        post.setPostStatus(PostStatus.SOLD);
        bikePostRepository.save(post);

        long balanceBeforeTopup = buyer.getPoint() != null ? buyer.getPoint().longValue() : 0L;
        long balanceAfterTopup = balanceBeforeTopup + escrowAmt;
        long balanceAfterHold = balanceAfterTopup - escrowAmt;

        recordPointTransaction(buyer, payment, PointTransactionType.TOP_UP_VNPAY,
                escrowAmt, balanceAfterTopup, "Nạp điểm từ VNPay (thanh toán) - đơn " + payment.getOrderId());
        recordPointTransaction(buyer, payment, PointTransactionType.ESCROW_HOLD,
                -escrowAmt, balanceAfterHold, "Giữ điểm escrow (thanh toán) - đơn " + payment.getOrderId());

        payment.setConvertedPoints(escrowAmt);
        payment.setEscrowPoints(escrowAmt);
        payment.setVerifiedAtPurchase(post.getIsVerified());
        payment.setOrderStatus(OrderStatus.PAID_WAITING_DELIVERY);
        paymentRepo.save(payment);

        Long sellerId = post.getUserId();
        if (sellerId != null) {
            realtimeNotificationService.notifyOrderStatusChange(
                    buyer.getId(), sellerId, payment.getId(), OrderStatus.PAID_WAITING_DELIVERY.name());
            notificationService.sendRealTimeNotification(sellerId,
                    "Xe \"" + post.getTitle() + "\" đã có đơn thanh toán thành công (" + payment.getOrderId() + "). Vui lòng chuẩn bị giao hàng!",
                    "NEW_PAID_ORDER");
        }

        log.info("ORDER_PAYMENT success: escrowed {} points for payment {}", escrowAmt, payment.getOrderId());
    }

    private void createInspectionNotification(Payment payment, String title, String message) {
        try {
            if (payment.getUser() == null) return;
            userNotificationService.createNotification(
                    payment.getUser().getId(),
                    payment.getStatus() == PaymentStatus.SUCCESS ? "INSPECTION_PAYMENT_SUCCESS" : "INSPECTION_PAYMENT_FAILED",
                    title,
                    message,
                    "/my-listings?tab=INSPECTIONS"
            );
        } catch (Exception e) {
            log.error("Không thể tạo thông báo kiểm định cho payment {}", payment.getOrderId(), e);
        }
    }
}
