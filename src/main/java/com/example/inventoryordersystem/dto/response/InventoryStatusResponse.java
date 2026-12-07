package com.example.inventoryordersystem.dto.response;

import com.example.inventoryordersystem.entity.Product;

public record InventoryStatusResponse(
        Long productId,
        String productCode,
        String productName,
        Integer currentStock,
        Integer allocatedStock,
        Integer availableStock,
        Integer safetyStock,
        boolean belowSafetyStock,
        Integer version
) {
    public static InventoryStatusResponse fromEntity(Product product) {
        int current = product.getCurrentStock() != null ? product.getCurrentStock() : 0;
        int allocated = product.getAllocatedStock() != null ? product.getAllocatedStock() : 0;
        int available = current - allocated;
        int safety = product.getSafetyStock() != null ? product.getSafetyStock() : 0;
        return new InventoryStatusResponse(
                product.getId(),
                product.getProductCode(),
                product.getName(),
                current,
                allocated,
                available,
                safety,
                available < safety,
                product.getVersion()
        );
    }
}
