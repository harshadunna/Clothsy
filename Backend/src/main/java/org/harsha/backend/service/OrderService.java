package org.harsha.backend.service;

import org.harsha.backend.exception.OrderException;
import org.harsha.backend.model.Order;
import org.harsha.backend.model.User;

import java.util.List;
import java.util.Optional;

public interface OrderService {

    Order createOrder(User user, Long addressId) throws OrderException;

    Order findOrderById(Long orderId, User caller) throws OrderException;

    List<Order> usersOrderHistory(Long userId);

    Optional<Order> completePayment(Long orderId, long amountInPaise) throws OrderException;

    Order confirmedOrder(Long orderId) throws OrderException;

    Order shippedOrder(Long orderId) throws OrderException;

    Order deliveredOrder(Long orderId) throws OrderException;

    Order cancelOrder(Long orderId) throws OrderException;

    List<Order> getAllOrders();

    void deleteOrder(Long orderId) throws OrderException;

    Order cancelOrderItems(Long orderId, List<Long> itemIdsToCancel, User caller) throws OrderException;

    Order returnOrderItems(Long orderId, List<Long> itemIdsToReturn, User caller) throws OrderException;

    Order returnPickedOrder(Long orderId) throws OrderException;

    Order returnReceivedOrder(Long orderId) throws OrderException;

    Order refundInitiatedOrder(Long orderId) throws OrderException;

    Order refundCompletedOrder(Long orderId) throws OrderException;
}