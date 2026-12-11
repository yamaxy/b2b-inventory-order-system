package com.example.inventoryordersystem.dto.response;

import com.example.inventoryordersystem.entity.Product;

public record InventoryAlertResponse(
        Long productId,
        String productCode,
        String productName,
        Integer currentStock,
        Integer allocatedStock,
        Integer availableStock,
        Integer safetyStock,
        Integer shortageQuantity
) {
    public static InventoryAlertResponse fromEntity(Product product) {
        int current = product.getCurrentStock() != null ? product.getCurrentStock() : 0;
        int allocated = product.getAllocatedStock() != null ? product.getAllocatedStock() : 0;
        int available = current - allocated;
        int safety = product.getSafetyStock() != null ? product.getSafetyStock() : 0;
        int shortage = Math.max(0, safety - available);
        return new InventoryAlertResponse(
                product.getId(),
                product.getProductCode(),
                product.getName(),
                current,
                allocated,
                available,
                safety,
                shortage
        );
    }
}
