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
        // 否定或互斥口径不靠“出现了指标名”来解除追问。
        if (text.contains("核销率")) {
            // 真实数据只有购卡口径：核销人数 / 购卡人数，不再要求用户说明发放/领取/结算。
            return "redemption_rate";
        }
        if (text.matches(".*(?:取消率|取消订单占比|订单取消率).*")) return "cancel_rate";
        if (text.matches(".*(?:客单价|平均订单金额|单均价|每单收入).*")) return "avg_order_amount";
        if (text.matches(".*(?:活跃司机|出车司机|接单司机|购卡司机|买卡司机).*")) return "active_drivers";
        if (text.matches(".*(?:发券量|发券数|发放量|券发放数|发放数量|购卡人数|购卡量|买卡人数).*")) return "coupon_issued";
        if (text.matches(".*(?:核销数|已核销张数|核销量|用券数|使用张数|核销人数|用券人数).*")) return "coupon_used";
        if (text.matches(".*(?:已完成订单数|完成订单数|已完成订单量|完成订单量|完成单量|完单量|完单数).*")) return "order_count";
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
