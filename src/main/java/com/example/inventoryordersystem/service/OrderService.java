package com.example.inventoryordersystem.service;

import com.example.inventoryordersystem.dto.request.OrderCreateRequest;
import com.example.inventoryordersystem.dto.request.OrderItemRequest;
import com.example.inventoryordersystem.dto.response.OrderResponse;
import com.example.inventoryordersystem.entity.*;
import com.example.inventoryordersystem.exception.BusinessException;
import com.example.inventoryordersystem.exception.ResourceNotFoundException;
import com.example.inventoryordersystem.repository.CustomerRepository;
import com.example.inventoryordersystem.repository.OrderRepository;
import com.example.inventoryordersystem.repository.ProductRepository;
import com.example.inventoryordersystem.repository.StockHistoryRepository;
import com.example.inventoryordersystem.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OrderService {

    private record PreparedItem(Product product, Integer quantity, BigDecimal unitPrice) {
    }

    private final OrderRepository orderRepository;
    private final CustomerRepository customerRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final StockHistoryRepository stockHistoryRepository;

    @Transactional
    public OrderResponse createOrder(OrderCreateRequest request, String currentUsername) {
        OrderStatus initialStatus = request.getStatus() != null ? request.getStatus() : OrderStatus.ORDERED;
        if (initialStatus != OrderStatus.DRAFT && initialStatus != OrderStatus.ORDERED) {
            throw new BusinessException("受注作成時に指定できるステータスは DRAFT または ORDERED のみです: " + initialStatus);
        }

        Customer customer = customerRepository.findById(request.getCustomerId())
                .orElseThrow(() -> new ResourceNotFoundException("指定された取引先が存在しません ID: " + request.getCustomerId()));

        User user = userRepository.findByEmail(currentUsername)
                .orElseThrow(() -> new ResourceNotFoundException("ログインユーザーが見つかりません: " + currentUsername));

        String orderCode = "ORD-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        // 同一リクエスト内の同一商品を明細ごとに集約
        Map<Long, Integer> requestedQuantitiesByProductId = new LinkedHashMap<>();
        for (OrderItemRequest itemReq : request.getOrderItems()) {
            requestedQuantitiesByProductId.merge(itemReq.getProductId(), itemReq.getQuantity(), Integer::sum);
        }

        // ループ内 findById を避け、対象商品をまとめて取得
        List<Product> fetchedProducts = productRepository.findAllById(requestedQuantitiesByProductId.keySet());
        Map<Long, Product> productsById = new LinkedHashMap<>();
        for (Product product : fetchedProducts) {
            productsById.put(product.getId(), product);
        }

        for (Map.Entry<Long, Integer> entry : requestedQuantitiesByProductId.entrySet()) {
            Long productId = entry.getKey();
            int totalRequestedQty = entry.getValue();

            Product product = productsById.get(productId);
            if (product == null) {
                throw new ResourceNotFoundException("指定された商品が存在しません ID: " + productId);
            }

            if (initialStatus == OrderStatus.ORDERED) {
                allocateStock(product, totalRequestedQty);
            }
        }

        BigDecimal totalAmount = BigDecimal.ZERO;
        List<PreparedItem> preparedItems = new ArrayList<>();
        for (OrderItemRequest itemReq : request.getOrderItems()) {
            Product product = productsById.get(itemReq.getProductId());
            BigDecimal unitPrice = product.getPrice();
            BigDecimal subTotal = unitPrice.multiply(BigDecimal.valueOf(itemReq.getQuantity()));
            totalAmount = totalAmount.add(subTotal);
            preparedItems.add(new PreparedItem(product, itemReq.getQuantity(), unitPrice));
        }

        Order order = Order.builder()
                .orderCode(orderCode)
                .customer(customer)
                .user(user)
                .status(initialStatus)
                .totalAmount(totalAmount)
                .orderedAt(LocalDateTime.now())
                .orderItems(new ArrayList<>())
                .build();

        for (PreparedItem item : preparedItems) {
            OrderItem orderItem = OrderItem.builder()
                    .order(order)
                    .product(item.product())
                    .quantity(item.quantity())
                    .unitPrice(item.unitPrice())
                    .build();
            order.getOrderItems().add(orderItem);
        }

        Order savedOrder = orderRepository.save(order);
        return OrderResponse.fromEntity(savedOrder);
    }

    @Transactional
    public OrderResponse updateOrderStatus(Long orderId, OrderStatus nextStatus) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("受注が見つかりません。ID: " + orderId));

        OrderStatus currentStatus = order.getStatus();
        currentStatus.validateTransitionTo(nextStatus);

        if (currentStatus == OrderStatus.DRAFT && nextStatus == OrderStatus.ORDERED) {
            for (OrderItem item : order.getOrderItems()) {
                allocateStock(item.getProduct(), item.getQuantity());
            }
        } else if (nextStatus == OrderStatus.SHIPPED) {
            for (OrderItem item : order.getOrderItems()) {
                Product product = item.getProduct();
                int quantity = item.getQuantity();

                int currentStock = product.getCurrentStock() != null ? product.getCurrentStock() : 0;
                int allocatedStock = product.getAllocatedStock() != null ? product.getAllocatedStock() : 0;

                int updatedCurrentStock = currentStock - quantity;
                int updatedAllocatedStock = allocatedStock - quantity;

                if (updatedCurrentStock < 0 || updatedAllocatedStock < 0) {
                    throw new BusinessException(
                            "商品名: " + product.getName() + " の在庫が不足しているため出荷できません。（現在庫: "
                                    + currentStock + ", 引き当て在庫: " + allocatedStock + "）"
                    );
                }

                product.setCurrentStock(updatedCurrentStock);
                product.setAllocatedStock(updatedAllocatedStock);

                StockHistory outboundHistory = StockHistory.builder()
                        .product(product)
                        .user(order.getUser())
                        .changeType(StockChangeType.OUTBOUND)
                        .quantityChange(-quantity)
                        .reason("受注出荷: " + order.getOrderCode())
                        .build();
                stockHistoryRepository.save(outboundHistory);
            }
        } else if (nextStatus == OrderStatus.CANCELED && currentStatus != OrderStatus.DRAFT) {
            for (OrderItem item : order.getOrderItems()) {
                Product product = item.getProduct();
                int quantity = item.getQuantity();

                int allocatedStock = product.getAllocatedStock() != null ? product.getAllocatedStock() : 0;
                int releasedAllocatedStock = Math.max(0, allocatedStock - quantity);
                product.setAllocatedStock(releasedAllocatedStock);
            }
        }

        order.setStatus(nextStatus);
        Order savedOrder = orderRepository.save(order);
        return OrderResponse.fromEntity(savedOrder);
    }

    private void allocateStock(Product product, int quantity) {
        int currentStock = product.getCurrentStock() != null ? product.getCurrentStock() : 0;
        int allocatedStock = product.getAllocatedStock() != null ? product.getAllocatedStock() : 0;
        int availableStock = currentStock - allocatedStock;

        if (availableStock < quantity) {
            throw new BusinessException(
                    "商品名: " + product.getName() + " の引き当て可能在庫が不足しています。（引き当て可能数: " + availableStock + "）"
            );
        }

        product.setAllocatedStock(allocatedStock + quantity);
    }
}