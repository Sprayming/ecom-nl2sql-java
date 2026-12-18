package course.text2sql;

import java.util.*;
import static course.text2sql.Types.*;

final class MeaningEvidence {
    static boolean metric(Session session) {
        if (session.choice.metric() != null) return session.choice.metric().equals(session.decision.plan().metric());
        // 最近一次谈到口径的用户消息覆盖旧口径；只补日期不使旧歧义重新生效。
        for (int i = session.messages.size() - 1; i >= 0; i--) {
            String text = session.messages.get(i);
            boolean ambiguous = Catalog.DATA.ambiguousTerms().keySet().stream()
                    .anyMatch(term -> text.toLowerCase(Locale.ROOT).contains(term.toLowerCase(Locale.ROOT)));
            String explicit = explicitMetric(text);
            if ((ambiguous || explicit != null) && text.matches(".*(?:不是|并非|不要按|不按|而非|或者).*")) return false;
            if (explicit != null) return explicit.equals(session.decision.plan().metric());
            if (ambiguous) return false;
        }
        return true;
    }
    private static String explicitMetric(String text) {
        // 先匹配更具体的新口径，避免被「退款率/订单量/GMV/退款金额」等旧口径抢走。
        if (text.contains("实物退款率") || text.contains("商品退款率")) {
            return "goods_refund_rate";
        }
        if (text.contains("实物订单量") || text.contains("实物单量") || text.contains("实物订单数")) {
            return "goods_order_cnt";
        }
        if (text.matches(".*(?:品类|实物|虚拟|权益卡).*GMV.*")) {
            return text.contains("占比") ? "category_gmv_share" : "category_gmv";
        }
        if (text.matches(".*(?:权益卡|卡片).*(?:退款金额|退款额).*")) {
            return "card_refund_amount";
        }
        // 否定或互斥口径不靠“出现了指标名”来解除追问。
        if (text.contains("退款完成率") || text.contains("售后通过率") || text.contains("审批通过率")) {
            return "refund_completion_rate";
        }
        if (text.matches(".*(?:退款率|退款单占比|退款订单占比).*")) return "refund_rate";
        if (text.matches(".*(?:客单价|平均订单金额|单均价|每单金额).*")) return "avg_order_amount";
        if (text.matches(".*(?:下单买家|活跃买家|买家数|成交买家).*")) return "active_buyers";
        if (text.matches(".*(?:退款金额|退款额|退款总额|退了多少钱).*")) return "refund_amount";
        if (text.matches(".*(?:售后单量|售后单数|售后笔数).*")) return "after_sale_orders";
        if (text.matches(".*(?:退款单量|退款单数|退款笔数|退款订单数).*")) return "refund_orders";
        if (text.matches(".*(?:成交订单数|成交订单量|成交单量|订单笔数).*")) return "order_count";
        if (text.matches(".*(?:成交额|成交金额|交易额|流水|营收).*")) return "gmv";
        return null;
    }
    static boolean date(Session session) {
        Plan plan = session.decision.plan();
        if (session.choice.start() != null) return session.choice.start().equals(plan.start()) && session.choice.end().equals(plan.end());
        List<Evidence> quotes = session.decision.evidence().getOrDefault("date", List.of());
        // 必须解析引用本身，且结果与计划一致；普通业务词不能充当日期。
        List<Evidence> dates = quotes.stream().filter(item -> DateEvidence.parse(item.quote()).isPresent()).toList();
        return !dates.isEmpty() && dates.stream().allMatch(item ->
                DateEvidence.parse(item.quote()).orElseThrow().matches(plan)
                && DateEvidence.parse(session.messages.get(item.message())).map(range -> range.matches(plan)).orElse(false));
    }
}
