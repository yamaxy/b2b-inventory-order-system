package com.example.inventoryordersystem.controller;

import com.example.inventoryordersystem.dto.request.OrderCreateRequest;
import com.example.inventoryordersystem.dto.request.OrderItemRequest;
import com.example.inventoryordersystem.dto.request.OrderStatusUpdateRequest;
import com.example.inventoryordersystem.entity.Customer;
import com.example.inventoryordersystem.entity.OrderStatus;
import com.example.inventoryordersystem.entity.Product;
import com.example.inventoryordersystem.entity.Role;
import com.example.inventoryordersystem.entity.User;
import com.example.inventoryordersystem.repository.CustomerRepository;
import com.example.inventoryordersystem.repository.ProductRepository;
import com.example.inventoryordersystem.repository.StockHistoryRepository;
import com.example.inventoryordersystem.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@Transactional
class OrderControllerTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CustomerRepository customerRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private StockHistoryRepository stockHistoryRepository;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private MockMvc mockMvc;

    private Customer customer;
    private Product product;
    private User staffUser;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();

        String suffix = UUID.randomUUID().toString().substring(0, 8);

        customer = customerRepository.save(Customer.builder()
                .customerCode("CUST-ORD-" + suffix)
                .name("受注テスト取引先")
                .phoneNumber("03-1234-5678")
                .address("東京都千代田区1-1-1")
                .build());

        product = productRepository.save(Product.builder()
                .productCode("PROD-ORD-" + suffix)
                .name("受注テスト商品")
                .price(new BigDecimal("1200.00"))
                .currentStock(30)
                .allocatedStock(0)
                .safetyStock(5)
                .version(0)
                .build());

        staffUser = userRepository.findByEmail("order-staff@example.com")
                .orElseGet(() -> userRepository.save(User.builder()
                        .email("order-staff@example.com")
                        .passwordHash("encoded-password")
                        .name("受注テスト担当者")
                        .role(Role.STAFF)
                        .build()));
    }

    @Test
    @DisplayName("受注作成（ステータス省略時）：デフォルト ORDERED で作成され allocatedStock が増加すること")
    @WithMockUser(username = "order-staff@example.com", roles = "STAFF")
    void createOrder_DefaultOrdered_Success() throws Exception {
        OrderCreateRequest request = OrderCreateRequest.builder()
                .customerId(customer.getId())
                .orderItems(List.of(OrderItemRequest.builder()
                        .productId(product.getId())
                        .quantity(5)
                        .build()))
                .build();

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ORDERED"))
                .andExpect(jsonPath("$.userId").value(staffUser.getId()));

        Product updatedProduct = productRepository.findById(product.getId()).orElseThrow();
        assertThat(updatedProduct.getCurrentStock()).isEqualTo(30);
        assertThat(updatedProduct.getAllocatedStock()).isEqualTo(5);
    }

    @Test
    @DisplayName("受注作成（DRAFT 指定時）：DRAFT で作成され allocatedStock が増えないこと")
    @WithMockUser(username = "order-staff@example.com", roles = "STAFF")
    void createOrder_Draft_Success() throws Exception {
        OrderCreateRequest request = OrderCreateRequest.builder()
                .customerId(customer.getId())
                .status(OrderStatus.DRAFT)
                .orderItems(List.of(OrderItemRequest.builder()
                        .productId(product.getId())
                        .quantity(5)
                        .build()))
                .build();

        mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"));

        Product updatedProduct = productRepository.findById(product.getId()).orElseThrow();
        assertThat(updatedProduct.getCurrentStock()).isEqualTo(30);
        assertThat(updatedProduct.getAllocatedStock()).isEqualTo(0);
    }

    @Test
    @DisplayName("受注ステータス遷移：DRAFT -> ORDERED -> PREPARING -> SHIPPED で実在庫減算と出庫履歴が記録されること")
    @WithMockUser(username = "order-staff@example.com", roles = "STAFF")
    void updateOrderStatus_LifecycleToShipped_Success() throws Exception {
        OrderCreateRequest createRequest = OrderCreateRequest.builder()
                .customerId(customer.getId())
                .status(OrderStatus.DRAFT)
                .orderItems(List.of(OrderItemRequest.builder()
                        .productId(product.getId())
                        .quantity(6)
                        .build()))
                .build();

        String createResponse = mockMvc.perform(post("/api/v1/orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        Long orderId = objectMapper.readTree(createResponse).get("id").asLong();

        mockMvc.perform(put("/api/v1/orders/{id}/status", orderId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(
                                OrderStatusUpdateRequest.builder().status(OrderStatus.ORDERED).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ORDERED"));

        assertThat(productRepository.findById(product.getId()).orElseThrow().getAllocatedStock()).isEqualTo(6);

        mockMvc.perform(put("/api/v1/orders/{id}/status", orderId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(
                                OrderStatusUpdateRequest.builder().status(OrderStatus.PREPARING).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PREPARING"));

        mockMvc.perform(put("/api/v1/orders/{id}/status", orderId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .characterEncoding("UTF-8")
                        .content(objectMapper.writeValueAsString(
                                OrderStatusUpdateRequest.builder().status(OrderStatus.SHIPPED).build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SHIPPED"));

        Product shippedProduct = productRepository.findById(product.getId()).orElseThrow();
        assertThat(shippedProduct.getCurrentStock()).isEqualTo(24);
        assertThat(shippedProduct.getAllocatedStock()).isEqualTo(0);
        assertThat(stockHistoryRepository.count()).isGreaterThan(0);
    }
}