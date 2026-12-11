package com.example.inventoryordersystem.service;

import com.example.inventoryordersystem.dto.request.OrderCreateRequest;
import com.example.inventoryordersystem.dto.request.OrderItemRequest;
import com.example.inventoryordersystem.dto.response.OrderResponse;
import com.example.inventoryordersystem.entity.Customer;
import com.example.inventoryordersystem.entity.*;
import com.example.inventoryordersystem.repository.CustomerRepository;
import com.example.inventoryordersystem.repository.OrderRepository;
import com.example.inventoryordersystem.repository.ProductRepository;
import com.example.inventoryordersystem.repository.StockHistoryRepository;
import com.example.inventoryordersystem.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceStatusTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private CustomerRepository customerRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private StockHistoryRepository stockHistoryRepository;

    @InjectMocks
    private OrderService orderService;

    private Customer customer;
    private User user;
    private Product product;

    @BeforeEach
    void setUp() {
        customer = Customer.builder()
                .id(1L)
                .customerCode("CUST-001")
                .name("テスト顧客")
                .build();

        user = User.builder()
                .id(1L)
                .email("staff@example.com")
                .passwordHash("hashed")
                .name("担当者")
                .role(Role.STAFF)
                .build();

        product = Product.builder()
                .id(10L)
                .productCode("PROD-010")
                .name("テスト商品")
                .price(new BigDecimal("1000.00"))
                .currentStock(20)
                .allocatedStock(0)
                .safetyStock(5)
                .version(0)
                .build();
    }

    @Test
    @DisplayName("受注作成（ステータス省略時）：デフォルト ORDERED で作成され allocatedStock が増加すること")
    void createOrder_DefaultOrdered_AllocatesStock() {
        OrderItemRequest itemRequest = OrderItemRequest.builder()
                .productId(10L)
                .quantity(4)
                .build();
        OrderCreateRequest request = OrderCreateRequest.builder()
                .customerId(1L)
                .orderItems(List.of(itemRequest))
                .build();

        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));
        when(userRepository.findByEmail("staff@example.com")).thenReturn(Optional.of(user));
        when(productRepository.findAllById(Set.of(10L))).thenReturn(List.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> {
            Order o = invocation.getArgument(0);
            o.setStatus(o.getStatus());
            return Order.builder()
                    .id(100L)
                    .orderCode(o.getOrderCode())
                    .customer(o.getCustomer())
                    .user(o.getUser())
                    .status(o.getStatus())
                    .totalAmount(o.getTotalAmount())
                    .orderedAt(LocalDateTime.now())
                    .orderItems(o.getOrderItems())
                    .build();
        });

        OrderResponse response = orderService.createOrder(request, "staff@example.com");

        assertThat(response.getStatus()).isEqualTo(OrderStatus.ORDERED);
        assertThat(product.getCurrentStock()).isEqualTo(20);
        assertThat(product.getAllocatedStock()).isEqualTo(4);
    }

    @Test
    @DisplayName("受注作成（DRAFT 指定時）：在庫引き当てが行われず allocatedStock が 0 のままであること")
    void createOrder_Draft_DoesNotAllocateStock() {
        OrderItemRequest itemRequest = OrderItemRequest.builder()
                .productId(10L)
                .quantity(4)
                .build();
        OrderCreateRequest request = OrderCreateRequest.builder()
                .customerId(1L)
                .status(OrderStatus.DRAFT)
                .orderItems(List.of(itemRequest))
                .build();

        when(customerRepository.findById(1L)).thenReturn(Optional.of(customer));
        when(userRepository.findByEmail("staff@example.com")).thenReturn(Optional.of(user));
        when(productRepository.findAllById(Set.of(10L))).thenReturn(List.of(product));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.createOrder(request, "staff@example.com");

        assertThat(response.getStatus()).isEqualTo(OrderStatus.DRAFT);
        assertThat(product.getCurrentStock()).isEqualTo(20);
        assertThat(product.getAllocatedStock()).isEqualTo(0);
    }

    @Test
    @DisplayName("DRAFT -> ORDERED 遷移：allocatedStock が加算されること")
    void updateOrderStatus_DraftToOrdered_AllocatesStock() {
        product.setAllocatedStock(2);
        Order order = createOrderWithItem(OrderStatus.DRAFT, 5);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.updateOrderStatus(1L, OrderStatus.ORDERED);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.ORDERED);
        assertThat(product.getCurrentStock()).isEqualTo(20);
        assertThat(product.getAllocatedStock()).isEqualTo(7);
    }

    @Test
    @DisplayName("PREPARING -> SHIPPED 遷移：currentStock と allocatedStock が減算され OUTBOUND 履歴が記録されること")
    void updateOrderStatus_PreparingToShipped_DecrementsStocksAndRecordsHistory() {
        product.setCurrentStock(20);
        product.setAllocatedStock(6);
        Order order = createOrderWithItem(OrderStatus.PREPARING, 6);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.updateOrderStatus(1L, OrderStatus.SHIPPED);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(product.getCurrentStock()).isEqualTo(14);
        assertThat(product.getAllocatedStock()).isEqualTo(0);

        ArgumentCaptor<StockHistory> captor = ArgumentCaptor.forClass(StockHistory.class);
        verify(stockHistoryRepository).save(captor.capture());
        StockHistory savedHistory = captor.getValue();
        assertThat(savedHistory.getChangeType()).isEqualTo(StockChangeType.OUTBOUND);
        assertThat(savedHistory.getQuantityChange()).isEqualTo(-6);
        assertThat(savedHistory.getProduct()).isEqualTo(product);
        assertThat(savedHistory.getUser()).isEqualTo(user);
    }

    @Test
    @DisplayName("ORDERED -> CANCELED 遷移：allocatedStock が還元され currentStock は維持されること")
    void updateOrderStatus_OrderedToCanceled_ReleasesAllocatedStock() {
        product.setCurrentStock(20);
        product.setAllocatedStock(8);
        Order order = createOrderWithItem(OrderStatus.ORDERED, 5);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.updateOrderStatus(1L, OrderStatus.CANCELED);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(product.getCurrentStock()).isEqualTo(20);
        assertThat(product.getAllocatedStock()).isEqualTo(3);
        verify(stockHistoryRepository, never()).save(any(StockHistory.class));
    }

    @Test
    @DisplayName("DRAFT -> CANCELED 遷移：引き当て未実施のため allocatedStock に影響しないこと")
    void updateOrderStatus_DraftToCanceled_NoStockChange() {
        product.setCurrentStock(20);
        product.setAllocatedStock(2);
        Order order = createOrderWithItem(OrderStatus.DRAFT, 5);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponse response = orderService.updateOrderStatus(1L, OrderStatus.CANCELED);

        assertThat(response.getStatus()).isEqualTo(OrderStatus.CANCELED);
        assertThat(product.getCurrentStock()).isEqualTo(20);
        assertThat(product.getAllocatedStock()).isEqualTo(2);
    }

    private Order createOrderWithItem(OrderStatus status, int quantity) {
        Order order = Order.builder()
                .id(1L)
                .orderCode("ORD-20261208-TEST01")
                .customer(customer)
                .user(user)
                .status(status)
                .totalAmount(product.getPrice().multiply(BigDecimal.valueOf(quantity)))
                .orderedAt(LocalDateTime.now())
                .orderItems(new ArrayList<>())
                .build();

        OrderItem item = OrderItem.builder()
                .id(10L)
                .order(order)
                .product(product)
                .quantity(quantity)
                .unitPrice(product.getPrice())
                .build();
        order.getOrderItems().add(item);
        return order;
    }
}