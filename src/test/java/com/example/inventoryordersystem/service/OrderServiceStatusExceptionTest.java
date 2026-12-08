package com.example.inventoryordersystem.service;

import com.example.inventoryordersystem.entity.Customer;
import com.example.inventoryordersystem.entity.Order;
import com.example.inventoryordersystem.entity.OrderItem;
import com.example.inventoryordersystem.entity.OrderStatus;
import com.example.inventoryordersystem.entity.Product;
import com.example.inventoryordersystem.entity.Role;
import com.example.inventoryordersystem.entity.User;
import com.example.inventoryordersystem.exception.BusinessException;
import com.example.inventoryordersystem.repository.CustomerRepository;
import com.example.inventoryordersystem.repository.OrderRepository;
import com.example.inventoryordersystem.repository.ProductRepository;
import com.example.inventoryordersystem.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@Transactional
class OrderServiceStatusExceptionTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Customer savedCustomer;
    private User savedUser;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        savedCustomer = customerRepository.save(Customer.builder()
                .customerCode("CUST-EXC-" + suffix)
                .name("例外テスト顧客")
                .build());

        savedUser = userRepository.findByEmail("exc-staff@example.com")
                .orElseGet(() -> userRepository.save(User.builder()
                        .email("exc-staff@example.com")
                        .passwordHash("hashed")
                        .name("例外テスト担当者")
                        .role(Role.STAFF)
                        .build()));
    }

    @ParameterizedTest(name = "{0} -> {1} は不正遷移として例外が発生する")
    @CsvSource({
            "DRAFT, PREPARING",
            "DRAFT, SHIPPED",
            "ORDERED, DRAFT",
            "ORDERED, SHIPPED",
            "PREPARING, DRAFT",
            "PREPARING, ORDERED",
            "SHIPPED, DRAFT",
            "SHIPPED, ORDERED",
            "SHIPPED, PREPARING",
            "SHIPPED, CANCELED",
            "CANCELED, DRAFT",
            "CANCELED, ORDERED",
            "CANCELED, PREPARING",
            "CANCELED, SHIPPED"
    })
    @DisplayName("許可されていないステータス遷移の場合は例外が発生すること")
    void updateOrderStatus_InvalidTransitions_ThrowsException(OrderStatus current, OrderStatus next) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Product product = productRepository.save(Product.builder()
                .productCode("PROD-EXC-" + suffix)
                .name("遷移テスト商品")
                .price(new BigDecimal("1000.00"))
                .currentStock(20)
                .allocatedStock(0)
                .safetyStock(5)
                .version(0)
                .build());

        Order order = createAndSaveOrder(product, current, 2);

        assertThatThrownBy(() -> orderService.updateOrderStatus(order.getId(), next))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("DRAFT -> ORDERED 遷移時に引き当て可能数が不足している場合は BusinessException が発生すること")
    void updateOrderStatus_DraftToOrdered_InsufficientAvailableStock_ThrowsBusinessException() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Product product = productRepository.save(Product.builder()
                .productCode("PROD-SHORT-" + suffix)
                .name("引き当て不足商品")
                .price(new BigDecimal("1000.00"))
                .currentStock(10)
                .allocatedStock(8)
                .safetyStock(2)
                .version(0)
                .build());

        Order order = createAndSaveOrder(product, OrderStatus.DRAFT, 5);

        assertThatThrownBy(() -> orderService.updateOrderStatus(order.getId(), OrderStatus.ORDERED))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("引き当て可能在庫が不足しています");
    }

    @Test
    @DisplayName("楽観的ロック競合発生時に ObjectOptimisticLockingFailureException が発生すること")
    void optimisticLockConflict_ThrowsException() {
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        txTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Product savedProduct = txTemplate.execute(status -> productRepository.save(Product.builder()
                .productCode("PROD-OPT-" + suffix)
                .name("楽観ロック商品")
                .price(new BigDecimal("2000.00"))
                .currentStock(10)
                .allocatedStock(0)
                .safetyStock(2)
                .version(0)
                .build()));

        Long productId = savedProduct.getId();

        Product firstTxProduct = txTemplate.execute(status -> productRepository.findById(productId).orElseThrow());
        txTemplate.execute(status -> {
            Product concurrentProduct = productRepository.findById(productId).orElseThrow();
            concurrentProduct.setAllocatedStock(3);
            return productRepository.saveAndFlush(concurrentProduct);
        });

        firstTxProduct.setAllocatedStock(5);
        assertThatThrownBy(() -> txTemplate.execute(status -> productRepository.saveAndFlush(firstTxProduct)))
                .isInstanceOf(ObjectOptimisticLockingFailureException.class);
    }

    private Order createAndSaveOrder(Product product, OrderStatus status, int quantity) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Order order = Order.builder()
                .orderCode("ORD-" + suffix)
                .customer(savedCustomer)
                .user(savedUser)
                .status(status)
                .totalAmount(product.getPrice().multiply(BigDecimal.valueOf(quantity)))
                .orderedAt(LocalDateTime.now())
                .orderItems(new ArrayList<>())
                .build();

        OrderItem item = OrderItem.builder()
                .order(order)
                .product(product)
                .quantity(quantity)
                .unitPrice(product.getPrice())
                .build();
        order.getOrderItems().add(item);
        return orderRepository.save(order);
    }
}