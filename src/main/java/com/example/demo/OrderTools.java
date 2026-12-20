package com.example.demo;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class OrderTools {

    private final PolicyRagService policyRagService;
    private final Map<String, String> orderDb = new ConcurrentHashMap<>(Map.of(
            "1001", "机械键盘 | 已发货 | 顺丰单号 SF123456789",
            "1002", "人体工学椅 | 未发货 | 仓库打包中"
    ));

    public OrderTools(PolicyRagService policyRagService) {
        this.policyRagService = policyRagService;
    }

    @Tool(description = "根据订单号查询订单商品、发货状态和物流信息")
    public String queryOrder(@ToolParam(description = "订单编号，如 1001") String orderId) {
        System.out.println("🔧 [Spring AI 调用] queryOrder: " + orderId);
        return orderDb.getOrDefault(orderId, "未查到订单 " + orderId);
    }

    @Tool(description = "取消指定订单，仅未发货的订单可以取消")
    public String cancelOrder(@ToolParam(description = "要取消的订单编号，如 1002") String orderId) {
        System.out.println("🔧 [Spring AI 调用] cancelOrder: " + orderId);
        String info = orderDb.get(orderId);
        if (info == null) return "取消失败：订单 " + orderId + " 不存在。";
        if (info.contains("已发货")) return "取消失败：订单 " + orderId + " 已发货，无法取消。";
        if (info.contains("已取消")) return "订单 " + orderId + " 已经是取消状态。";
        orderDb.put(orderId, info.replace("未发货 | 仓库打包中", "已取消 | 退款处理中"));
        return "取消成功：订单 " + orderId + " 已更新为【已取消】。";
    }

    @Tool(description = "检索平台售后规则知识库（退换货政策、拆封规定、运费、退款时效等）")
    public String searchPolicy(@ToolParam(description = "检索关键词，如：机械键盘 拆封 退货") String query) {
        System.out.println("🔧 [Spring AI 调用] searchPolicy: " + query);
        return policyRagService.search(query, 2);
    }
}