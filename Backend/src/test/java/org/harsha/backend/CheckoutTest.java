package org.harsha.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.net.Webhook;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.harsha.backend.controller.PaymentController;
import org.harsha.backend.exception.OrderException;
import org.harsha.backend.model.*;
import org.harsha.backend.repository.AddressRepository;
import org.harsha.backend.repository.OrderRepository;
import org.harsha.backend.service.CartService;
import org.harsha.backend.service.EmailApiService;
import org.harsha.backend.service.OrderServiceImplementation;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CheckoutTest {
    @Mock OrderRepository orders;
    @Mock CartService carts;
    @Mock AddressRepository addresses;
    @Mock EntityManager entityManager;
    @Mock EmailApiService emails;
    @InjectMocks OrderServiceImplementation service;
    private final User user = new User();
    private final Product product = new Product();
    private final Size medium = new Size("M", 4);
    private final Cart cart = new Cart();
    private final String signingKey = UUID.randomUUID().toString();
    private PaymentController payments;

    @BeforeEach
    void setup() {
        payments = new PaymentController(service, emails, null, new ObjectMapper());
        ReflectionTestUtils.setField(payments, "endpointSecret", signingKey);
        user.setId(1L);
        Address address = new Address();
        address.setUser(user);
        when(addresses.findById(2L)).thenReturn(Optional.of(address));
        when(carts.findUserCart(1L)).thenReturn(cart);
        product.setId(3L);
        product.setTitle("Linen shirt");
        product.setQuantity(5);
        product.getSizes().add(medium);
        cart.setTotalDiscountedPrice(2998);
    }

    private void addItem(long id, String size, int quantity) {
        CartItem item = new CartItem();
        item.setId(id);
        item.setProduct(product);
        item.setQuantity(quantity);
        item.setSize(size);
        item.setPrice(3200);
        item.setDiscountedPrice(2998);
        cart.getCartItems().add(item);
    }

    private Order pendingOrder() throws Exception {
        addItem(10L, "m", 2);
        when(orders.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
        Order order = service.createOrder(user, 2L);
        order.setId(8L);
        when(orders.findForUpdate(8L)).thenReturn(Optional.of(order));
        return order;
    }

    @ParameterizedTest
    @CsvSource({"0, M, 5, 4", "-1, M, 5, 4", "3, M, 2, 4", "3, M, 5, 2", "1, XL, 5, 4"})
    void rejectsInvalidQuantityOrStaleStockBeforeSaving(int requested, String size, int stock, int sizeStock) {
        addItem(10L, size, requested);
        doAnswer(call -> {
            product.setQuantity(stock);
            medium.setQuantity(sizeStock);
            return null;
        }).when(entityManager).refresh(product, LockModeType.PESSIMISTIC_WRITE);

        var error = assertThrows(OrderException.class, () -> service.createOrder(user, 2L));
        assertTrue(error.getMessage().contains("Linen shirt (size " + size + ")"));
        verifyNoInteractions(orders, emails);
    }

    @ParameterizedTest
    @CsvSource({"M, 10", "L, 5"})
    void checksCombinedDemandAcrossLines(String secondSize, int stock) {
        product.setQuantity(stock);
        product.getSizes().add(new Size("L", 4));
        addItem(10L, "m", 3);
        addItem(11L, secondSize, 3);
        assertThrows(OrderException.class, () -> service.createOrder(user, 2L));
        verifyNoInteractions(orders, emails);
    }

    @Test
    void noShippingForEmptyOrZeroSubtotal() {
        assertThrows(OrderException.class, () -> service.createOrder(user, 2L));
        Order order = new Order();
        order.setTotalDiscountedPrice(0);
        assertEquals(0, order.getShippingFee());
        assertEquals(0, order.payableInPaise());
        verifyNoInteractions(orders, emails);
    }

    @Test
    void signedPaymentAndReplaysDeductAndNotifyOnlyOnce() throws Exception {
        Order order = pendingOrder();
        assertTrue(order.awaitingPayment());
        assertEquals(3098, order.getPayableTotal());
        assertEquals(5, product.getQuantity());
        assertEquals(4, medium.getQuantity());
        verifyNoInteractions(emails);

        assertEquals(HttpStatus.OK, webhook("paid", "inr", 309800));
        assertEquals("PLACED", order.getOrderStatus());
        assertEquals("COMPLETED", order.getPaymentDetails().getStatus());
        assertEquals(HttpStatus.OK, webhook("paid", "inr", 309800));
        service.confirmedOrder(8L);
        assertEquals(HttpStatus.OK, webhook("paid", "inr", 309800));
        assertEquals("CONFIRMED", order.getOrderStatus());
        assertEquals(3, product.getQuantity());
        assertEquals(2, medium.getQuantity());
        verify(entityManager, times(2)).refresh(product, LockModeType.PESSIMISTIC_WRITE);
        verify(emails).sendOrderUpdateEmail(order, "PLACED");
        verifyNoMoreInteractions(emails);
    }

    @Test
    void allowsProductsWithoutSizeVariants() throws Exception {
        product.getSizes().clear();
        Order order = pendingOrder();
        assertEquals(HttpStatus.OK, webhook("paid", "inr", 309800));
        assertTrue(order.paymentCompleted());
        assertEquals(3, product.getQuantity());
    }

    @Test
    void unpaidCancellationDoesNotManufactureStock() throws Exception {
        Order order = pendingOrder();
        order.getOrderItems().get(0).setId(12L);
        service.cancelOrderItems(8L, List.of(12L), user);
        assertEquals(HttpStatus.CONFLICT, webhook("paid", "inr", 309800));
        assertEquals(5, product.getQuantity());
        assertEquals(4, medium.getQuantity());
        assertEquals(0, order.getPayableTotal());
        verifyNoInteractions(emails);
    }

    @Test
    void stockLostDuringCheckoutCannotBeOverdrawn() throws Exception {
        Order order = pendingOrder();
        medium.setQuantity(1);
        assertEquals(HttpStatus.CONFLICT, webhook("paid", "inr", 309800));
        assertTrue(order.awaitingPayment());
        assertEquals(5, product.getQuantity());
        assertEquals(1, medium.getQuantity());
        verifyNoInteractions(emails);
    }

    @Test
    void invalidSignatureUnpaidWrongCurrencyAndShortPaymentCannotPlaceOrder() throws Exception {
        Order order = pendingOrder();
        assertEquals(HttpStatus.BAD_REQUEST, payments.handleStripeWebhook("{}", "invalid").getStatusCode());
        assertEquals(HttpStatus.OK, webhook("unpaid", "inr", 309800));
        assertEquals(HttpStatus.BAD_REQUEST, webhook("paid", "usd", 309800));
        assertEquals(HttpStatus.CONFLICT, webhook("paid", "inr", 299800));
        assertTrue(order.awaitingPayment());
        assertEquals(5, product.getQuantity());
        verifyNoInteractions(emails);
    }

    private HttpStatusCode webhook(String status, String currency, long paise) throws Exception {
        String payload = """
                {"object":"event","type":"checkout.session.completed","data":{"object":{
                  "object":"checkout.session","metadata":{"order_id":"8"},
                  "payment_status":"%s","currency":"%s","amount_total":%d}}}
                """.formatted(status, currency, paise);
        long timestamp = Webhook.Util.getTimeNow();
        String signature = Webhook.Util.computeHmacSha256(signingKey, timestamp + "." + payload);
        return payments.handleStripeWebhook(payload, "t=" + timestamp + ",v1=" + signature).getStatusCode();
    }
}
