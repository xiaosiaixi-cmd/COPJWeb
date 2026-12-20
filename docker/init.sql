CREATE DATABASE IF NOT EXISTS aftersale_agent DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE aftersale_agent;

CREATE TABLE IF NOT EXISTS orders (
                                      order_id VARCHAR(32) PRIMARY KEY,
                                      product_name VARCHAR(100) NOT NULL,
                                      status VARCHAR(32) NOT NULL COMMENT '未发货 / 已发货 / 已取消',
                                      logistics_info VARCHAR(200) NOT NULL,
                                      amount DECIMAL(10, 2) NOT NULL,
                                      updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

INSERT INTO orders (order_id, product_name, status, logistics_info, amount) VALUES
                                                                                ('1001', '机械键盘', '已发货', '顺丰单号 SF123456789', 499.00),
                                                                                ('1002', '人体工学椅', '未发货', '仓库打包中', 1299.00),
                                                                                ('1003', '无线降噪耳机', '未发货', '等待揽收', 699.00)
ON DUPLICATE KEY UPDATE product_name = VALUES(product_name);