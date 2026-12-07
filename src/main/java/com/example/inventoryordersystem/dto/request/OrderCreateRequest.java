package com.example.inventoryordersystem.dto.request;

import com.example.inventoryordersystem.entity.OrderStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderCreateRequest {

    @NotNull(message = "取引先IDは必須です。")
    private Long customerId;

    private OrderStatus status;

    @NotEmpty(message = "受注明細は1件以上指定してください。")
    @Valid
    private List<OrderItemRequest> orderItems;
}