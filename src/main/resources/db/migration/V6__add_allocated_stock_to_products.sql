-- =====================================================================
-- products テーブルへの引き当て在庫数 (allocated_stock) カラム追加
-- =====================================================================
ALTER TABLE products
    ADD COLUMN allocated_stock INT NOT NULL DEFAULT 0;

CREATE INDEX idx_products_allocated_stock ON products(allocated_stock);