package org.harsha.backend.model;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonManagedReference;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;


@JsonIgnoreProperties({"hibernateLazyInitializer", "handler"})
@Entity
@Table(name = "orders", indexes = {@Index(name = "idx_order_status", columnList = "orderStatus")})
@Data
@NoArgsConstructor
@AllArgsConstructor
public class Order {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String orderId;

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    private User user;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @JsonManagedReference
    private List<OrderItem> orderItems = new ArrayList<>();

    private LocalDate orderDate;
    private LocalDate deliveryDate;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "shipping_address_id")
    private Address shippingAddress;

    @Embedded
    private PaymentDetails paymentDetails = new PaymentDetails();

    private double totalPrice;
    private Integer totalDiscountedPrice;
    private Integer discount;
    private String orderStatus;
    private int totalItem;
    private LocalDateTime createdAt;
    private String trackingNumber;
    private LocalDateTime shippedAt;
    private LocalDateTime estimatedDeliveryAt;
    private LocalDateTime returnRequestedAt;


    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_tracking_history", joinColumns = @JoinColumn(name = "order_id"))
    @Column(name = "tracking_event")
    private List<String> trackingHistory = new ArrayList<>();

    // Keep the persisted discounted subtotal separate from the charge, including shipping.
    public int getShippingFee() {
        return totalDiscountedPrice != null && totalDiscountedPrice > 0 && totalDiscountedPrice < 2999 ? 100 : 0;
    }

    public int getPayableTotal() {
        return totalDiscountedPrice == null ? 0 : Math.max(0, totalDiscountedPrice) + getShippingFee();
    }

    public long payableInPaise() {
        return getPayableTotal() * 100L;
    }

    public boolean awaitingPayment() {
        return "PENDING".equals(orderStatus) && paymentDetails != null && "PENDING".equals(paymentDetails.getStatus());
    }

    public boolean paymentCompleted() {
        return paymentDetails != null && "COMPLETED".equals(paymentDetails.getStatus());
    }

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (orderDate == null) orderDate = LocalDate.now();
    }
}