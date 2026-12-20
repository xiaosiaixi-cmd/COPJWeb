package com.example.demo;

import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class PolicyRagService {

    // 模拟已切分好的《平台售后规则手册》文档切片（Chunks）
    private final List<String> knowledgeChunks = List.of(
            "【数码外设退换规则】机械键盘、鼠标、耳机等数码外设，未拆封支持7天无理由退货；一旦拆封，如无硬件质量问题不支持7天无理由退货，仅支持15天内质量问题免费换新。",
            "【家具大件退换规则】人体工学椅、书桌等大件家具，未发货前随时免费取消；发货后因个人原因退货需买家承担80元往返物流费，质量问题免运费。",
            "【生鲜食品售后规则】生鲜水果签收后24小时内如发现腐烂变质，拍照上传即可申请极速仅退款，无需退回商品。",
            "【退款到账时效】订单取消或退货验收通过后，微信或支付宝原路退款通常在1到3个工作日内到账，银行卡退款为3到7个工作日。"
    );

    // 模拟 RAG 召回：根据查询词计算相关度并取 Top-K 个切片
    public String search(String query, int topK) {
        List<String> matched = knowledgeChunks.stream()
                .sorted(Comparator.comparingInt((String chunk) -> score(query, chunk)).reversed())
                .limit(topK)
                .collect(Collectors.toList());

        System.out.println("📚 [RAG 知识库召回] 检索词: " + query + " -> 命中 " + matched.size() + " 条规则");
        return String.join("\n", matched);
    }

    // 简易中文二元词（Bigram）重合度打分（用于演示召回排序原理）
    private int score(String query, String chunk) {
        int s = 0;
        String clean = query.replaceAll("\\s+", "");
        for (int i = 0; i < clean.length() - 1; i++) {
            String gram = clean.substring(i, i + 2);
            if (chunk.contains(gram)) {
                s += 2;
            }
        }
        for (int i = 0; i < clean.length(); i++) {
            if (chunk.indexOf(clean.charAt(i)) >= 0) {
                s += 1;
            }
        }
        return s;
    }
}