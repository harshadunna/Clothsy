package org.harsha.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.parser.PdfTextExtractor;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import org.harsha.backend.controller.OrderController;
import org.harsha.backend.controller.PaymentController;
import org.harsha.backend.exception.GlobalException;
import org.harsha.backend.model.Order;
import org.harsha.backend.model.OrderItem;
import org.harsha.backend.model.User;
import org.harsha.backend.repository.OrderRepository;
import org.harsha.backend.service.EmailApiService;
import org.harsha.backend.service.OrderServiceImplementation;
import org.harsha.backend.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.WebRequest;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderAccessTest {
    @Mock OrderRepository orders;
    @Mock UserService users;
    @Mock EmailApiService emails;
    @InjectMocks OrderServiceImplementation service;
    private OrderController controller;
    private PaymentController payments;
    private final Order order = new Order();
    private final User caller = new User();

    @BeforeEach
    void setup() throws Exception {
        controller = new OrderController(service, users);
        payments = new PaymentController(service, emails, users, new ObjectMapper());
        User owner = new User();
        owner.setId(1010L);
        order.setUser(owner);
        order.setId(5L);
        order.setOrderStatus("PENDING");
        order.getPaymentDetails().setStatus("PENDING");
        order.setTotalDiscountedPrice(2998);
        when(users.findUserProfileByJwt("token")).thenReturn(caller);
        when(orders.findOrderById(5L)).thenReturn(Optional.of(order));
    }

    @ParameterizedTest
    @CsvSource({"1010, ROLE_CUSTOMER", "20, ADMIN", "21, ROLE_ADMIN"})
    void ownerAndAdminsCanReadCancelAndReturn(long callerId, String role) throws Exception {
        caller.setId(callerId);
        caller.setRole(role);
        when(orders.findForUpdate(5L)).thenReturn(Optional.of(order));
        when(orders.save(order)).thenReturn(order);
        OrderItem item = new OrderItem();
        item.setId(9L);
        item.setPrice(3100);
        item.setDiscountedPrice(2998);
        item.setQuantity(2);
        order.setTotalPrice(3100);
        order.getOrderItems().add(item);

        assertSame(order, controller.findOrderById(5L, "token").getBody());
        assertSame(order, controller.cancelOrderItems(5L, List.of(9L), "token").getBody());
        assertEquals("CANCELLED", item.getItemStatus());
        assertEquals(0, order.getPayableTotal());

        order.setOrderStatus("DELIVERED");
        item.setItemStatus("DELIVERED");
        assertSame(order, controller.returnOrderItems(5L, List.of(9L), "token").getBody());
        assertEquals("RETURN_REQUESTED", item.getItemStatus());
    }

    @Test
    void otherCustomerGetsForbiddenOnAllFourRoutes() {
        caller.setId(20L);
        caller.setRole("ROLE_CUSTOMER");
        when(orders.findForUpdate(5L)).thenReturn(Optional.of(order));
        var denied = assertThrows(AccessDeniedException.class, () -> controller.findOrderById(5L, "token"));
        assertEquals(HttpStatus.FORBIDDEN,
                new GlobalException().handleAccessDenied(denied, mock(WebRequest.class)).getStatusCode());
        assertThrows(AccessDeniedException.class, () -> controller.cancelOrderItems(5L, List.of(9L), "token"));
        assertThrows(AccessDeniedException.class, () -> controller.returnOrderItems(5L, List.of(9L), "token"));
        try (var stripe = mockStatic(Session.class)) {
            assertThrows(AccessDeniedException.class, () -> payments.createPaymentLink(5L, "token"));
            stripe.verifyNoInteractions();
        }
        verify(orders, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({"1010, ROLE_CUSTOMER, 2998, 100, 309800", "20, ADMIN, 2999, 0, 299900",
            "21, ROLE_ADMIN, 3500, 0, 350000"})
    void authorizedCheckoutChargesExactlyTheDisplayedTotal(long callerId, String role, int subtotal,
                                                           int shipping, long paise) throws Exception {
        caller.setId(callerId);
        caller.setRole(role);
        order.setTotalDiscountedPrice(subtotal);
        var json = new ObjectMapper().valueToTree(order);
        assertEquals(shipping, json.required("shippingFee").intValue());
        assertEquals(subtotal + shipping, json.required("payableTotal").intValue());
        assertInvoiceTotals(order, shipping, subtotal + shipping);

        try (var stripe = mockStatic(Session.class)) {
            stripe.when(() -> Session.create(any(SessionCreateParams.class))).thenAnswer(call -> {
                SessionCreateParams params = call.getArgument(0);
                assertEquals(1, params.getLineItems().size());
                var line = params.getLineItems().get(0);
                assertEquals(1L, line.getQuantity());
                assertEquals("inr", line.getPriceData().getCurrency());
                assertEquals(paise, line.getPriceData().getUnitAmount());
                Session session = new Session();
                session.setUrl("https://checkout.example.test");
                return session;
            });
            assertEquals("https://checkout.example.test",
                    payments.createPaymentLink(5L, "token").getBody().get("payment_url"));
        }
    }

    private void assertInvoiceTotals(Order order, int shipping, int payable) throws Exception {
        EmailApiService templates = new EmailApiService(new ObjectMapper());
        String html = ReflectionTestUtils.invokeMethod(templates, "buildProcessingHtml", order);
        String total = String.format("%,d", payable);
        assertTrue(html.contains("Shipping</span><span>₹ " + shipping + "</span>"));
        assertTrue(html.contains("₹ " + total + "</span>"));

        byte[] pdf = ReflectionTestUtils.invokeMethod(templates, "generateInvoicePdf", order);
        try (PdfReader reader = new PdfReader(pdf)) {
            String text = new PdfTextExtractor(reader).getTextFromPage(1).replaceAll("[\\s₹]+", "");
            assertTrue(text.contains("Shipping" + (shipping == 0 ? "FREE" : shipping)), text);
            assertTrue(text.contains("TOTAL" + total), text);
        }
    }
}
