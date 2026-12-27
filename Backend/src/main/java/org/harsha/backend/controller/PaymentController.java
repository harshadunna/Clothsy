package org.harsha.backend.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.Stripe;
import com.stripe.model.Event;
import com.stripe.model.checkout.Session;
import com.stripe.net.Webhook;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import org.harsha.backend.exception.OrderException;
import org.harsha.backend.model.Order;
import org.harsha.backend.service.EmailApiService;
import org.harsha.backend.service.OrderService;
import org.harsha.backend.service.UserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final OrderService orderService;
    private final EmailApiService emailApiService;
    private final UserService userService;
    private final ObjectMapper mapper;

    @Value("${stripe.api.key}")
    private String stripeSecretKey;

    @Value("${stripe.webhook.secret}")
    private String endpointSecret;

    @Value("${app.frontend.url}")
    private String frontendUrl;

    @PostMapping("/{orderId}")
    public ResponseEntity<Map<String, String>> createPaymentLink(@PathVariable Long orderId,
                                                                 @RequestHeader("Authorization") String jwt) throws Exception {
        Order order = orderService.findOrderById(orderId, userService.findUserProfileByJwt(jwt));
        if (!order.awaitingPayment() || order.getPayableTotal() <= 0) {
            throw new OrderException("Order is not awaiting payment");
        }
        Stripe.apiKey = stripeSecretKey;

        SessionCreateParams params = SessionCreateParams.builder()
                .addPaymentMethodType(SessionCreateParams.PaymentMethodType.CARD)
                .setMode(SessionCreateParams.Mode.PAYMENT)
                .setSuccessUrl(frontendUrl + "/payment/success?order_id=" + orderId)
                .setCancelUrl(frontendUrl + "/payment/cancel?order_id=" + orderId)
                .putMetadata("order_id", orderId.toString())
                .addLineItem(SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPriceData(SessionCreateParams.LineItem.PriceData.builder()
                                .setCurrency("inr")
                                .setUnitAmount(order.payableInPaise())
                                .setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder()
                                        .setName("Order #" + orderId)
                                        .build())
                                .build())
                        .build())
                .build();

        Session session = Session.create(params);
        Map<String, String> response = new HashMap<>();
        response.put("payment_url", session.getUrl());
        return new ResponseEntity<>(response, HttpStatus.OK);
    }

    @PostMapping("/webhook")
    public ResponseEntity<String> handleStripeWebhook(@RequestBody String payload,
                                                      @RequestHeader("Stripe-Signature") String sigHeader) {
        long orderId;
        long amount;
        try {
            Event event = Webhook.constructEvent(payload, sigHeader, endpointSecret);
            if (!"checkout.session.completed".equals(event.getType())) {
                return ResponseEntity.ok("Ignored");
            }
            // Read the signed session even when Stripe's event API version differs from the SDK.
            JsonNode session = mapper.readTree(event.getDataObjectDeserializer().getRawJson());
            if (!"paid".equals(session.path("payment_status").asText())) {
                return ResponseEntity.ok("Unpaid");
            }
            JsonNode total = session.path("amount_total");
            if (!"inr".equals(session.path("currency").asText()) || !total.isIntegralNumber() || !total.canConvertToLong()) {
                return ResponseEntity.badRequest().body("Invalid payment");
            }
            orderId = Long.parseLong(session.path("metadata").path("order_id").asText());
            amount = total.longValue();
        } catch (Exception e) {
            return ResponseEntity.badRequest().body("Invalid webhook");
        }

        try {
            // Only the transaction that committed the pending-to-paid transition returns an order.
            orderService.completePayment(orderId, amount)
                    .ifPresent(order -> emailApiService.sendOrderUpdateEmail(order, "PLACED"));
        } catch (OrderException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body("Payment could not be applied");
        }
        return ResponseEntity.ok("Success");
    }
}