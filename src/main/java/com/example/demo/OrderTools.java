package com.example.demo;

import jakarta.annotation.PostConstruct;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
public class OrderTools {

    private final JdbcTemplate jdbcTemplate;
    private final PolicyRagService policyRagService;

    public OrderTools(JdbcTemplate jdbcTemplate, PolicyRagService policyRagService) {
        this.jdbcTemplate = jdbcTemplate;
        this.policyRagService = policyRagService;
    }

    private record OrderRow(
            String orderId,
            String productName,
            String status,
            String logisticsInfo,
            BigDecimal amount
    ) {}

    @PostConstruct
    public void initOrderTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS orders (
                    order_id VARCHAR(32) PRIMARY KEY,
                    product_name VARCHAR(100) NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    logistics_info VARCHAR(200) NOT NULL,
                    amount DECIMAL(10, 2) NOT NULL,
                    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                )
                """);

        jdbcTemplate.execute("""
                INSERT IGNORE INTO orders (order_id, product_name, status, logistics_info, amount) VALUES
                ('1001', '机械键盘', '已发货', '顺丰单号 SF123456789', 499.00),
                ('1002', '人体工学椅', '未发货', '仓库打包中', 1299.00),
                ('1003', '无线降噪耳机', '未发货', '等待揽收', 699.00)
                """);
    }

    @Tool(description = "根据订单号查询真实数据库中的订单商品、金额、发货状态与物流单号")
    public String queryOrder(
            @ToolParam(description = "订单号，例如 1001、1002、1003") String orderId) {
        List<OrderRow> rows = jdbcTemplate.query(
                "SELECT order_id, product_name, status, logistics_info, amount FROM orders WHERE order_id = ?",
                (rs, rowNum) -> new OrderRow(
                        rs.getString("order_id"),
                        rs.getString("product_name"),
                        rs.getString("status"),
                        rs.getString("logistics_info"),
                        rs.getBigDecimal("amount")
                ),
                orderId
        );
        if (rows.isEmpty()) {
            return "未查到订单号 " + orderId + "，请核对订单号是否正确。";
        }
        OrderRow o = rows.get(0);
        return String.format("订单号：%s | 商品：%s | 金额：¥%s | 状态：%s | 物流：%s",
                o.orderId(), o.productName(), o.amount(), o.status(), o.logisticsInfo());
    }

    @Tool(description = "取消指定订单，仅允许取消状态为【未发货】的订单，操作会真实写入 MySQL 数据库")
    public String cancelOrder(
            @ToolParam(description = "要取消的订单号，例如 1002") String orderId) {
        // 乐观锁条件更新：保证并发下不会重复取消，也不会误取消已发货订单
        int updated = jdbcTemplate.update(
                "UPDATE orders SET status = '已取消', logistics_info = '用户已取消，退款原路退回中' WHERE order_id = ? AND status = '未发货'",
                orderId
        );
        if (updated == 1) {
            return "订单 " + orderId + " 已成功取消并写入数据库，退款将在 1~3 个工作日原路退回。";
        }
        // 更新影响行数为 0，查一下真实原因返回给用户
        List<OrderRow> rows = jdbcTemplate.query(
                "SELECT order_id, product_name, status, logistics_info, amount FROM orders WHERE order_id = ?",
                (rs, rowNum) -> new OrderRow(
                        rs.getString("order_id"),
                        rs.getString("product_name"),
                        rs.getString("status"),
                        rs.getString("logistics_info"),
                        rs.getBigDecimal("amount")
                ),
                orderId
        );
        if (rows.isEmpty()) {
            return "取消失败：订单 " + orderId + " 不存在。";
        }
        OrderRow o = rows.get(0);
        if ("已取消".equals(o.status())) {
            return "订单 " + orderId + " 之前已经取消过了，无需重复操作。";
        }
        return "取消失败：订单 " + orderId + "（" + o.productName() + "）当前状态为【" + o.status() + "】，无法直接取消，请走退货流程。";
    }

    @Tool(description = "检索平台售后政策、退换货规则、运费与退款时效等知识库内容")
    public String searchPolicy(
            @ToolParam(description = "要查询的售后规则关键词或问题") String query) {
        return policyRagService.search(query,2);
    }
}