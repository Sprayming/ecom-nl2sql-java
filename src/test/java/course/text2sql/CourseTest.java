package course.text2sql;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static course.text2sql.Types.*;

/** 所有模型响应均为教学模拟；不调用外部API。 */
class CourseTest {
    static String response(String status, String reason, Object plan) {
        Map<String,Object> value=new LinkedHashMap<>();
        value.put("status",status);value.put("reason",reason);value.put("plan",plan);
        value.put("tables",List.of("ads_order_day_metric"));value.put("missing_fields",List.of());value.put("evidence",Map.of());
        return Json.write(value);
    }
    @Test void unsupportedNullPlanBecomesRejection() {
        for(String reason:List.of("此口径不支持","该请求不受支持","超出支持范围","请求被拒绝，故reject")) {
            var d=QueryPlanner.parseDecision(response("query",reason,null));
            assertEquals("reject",d.status());assertNull(d.plan());assertEquals(reason,d.reason());
        }
    }
    @Test void missingPlanWithoutRejectionIsStillAnError() {
        assertThrows(IllegalArgumentException.class,()->QueryPlanner.parseDecision(response("query","查询成交额",null)));
        assertThrows(RuntimeException.class,()->QueryPlanner.parseDecision("{broken"));
    }
    @Test void supportedPlanAndClarificationAreNotReclassified() {
        var plan=new Plan("gmv","2026-11-01","2026-12-01",List.of("day"),null,null,false);
        assertEquals("query",QueryPlanner.parseDecision(response("query","本题可以查询，其他口径不支持",plan)).status());
        assertEquals("clarify",QueryPlanner.parseDecision(response("clarify","请选择口径",plan)).status());
    }
    @Test void codeFenceAndJsonNullHaveAWorkingRepairPath() {
        var plan=new Plan("gmv","2026-11-01","2026-12-01",List.of("day"),null,null,false);
        String correct=response("query","明确",plan);
        assertNull(QueryPlanner.parseDecision("```json\n"+correct+"\n```").plan().city());
        assertNull(QueryPlanner.parseDecision(correct).plan().cities());
        assertFalse(Json.resource("decision-schema.json").isBlank());
    }
    @Test void sqlBindsValuesAndExpandsCityFilter() {
        var sql=SemanticSqlCompiler.compile(new Plan("gmv","2026-11-01","2026-12-01",List.of("day"),null,List.of("上海","北京"),false));
        assertTrue(sql.text().contains("a.city_name IN (?,?)"));
        assertEquals(List.of("2026-11-01","2026-12-01","上海","北京"),sql.params());
        assertFalse(sql.text().contains("2026-11-01"));
        var rate=SemanticSqlCompiler.compile(new Plan("refund_rate","2026-11-01","2026-12-01",List.of(),null,null,false));
        assertTrue(rate.text().contains("SUM(a.refund_orders)"));
    }
    @Test void ruleMetricsCompileOnTheirOwnAdsTables() {
        var freight=SemanticSqlCompiler.compile(new Plan("freight_income","2026-08-01","2026-10-09",List.of("freight_zone"),"上海市",null,false));
        assertTrue(freight.text().contains("FROM ads_goods_city_day a"));
        assertTrue(freight.text().contains("a.freight_zone"));
        assertTrue(freight.text().contains("a.city_name = ?"));
        assertEquals(List.of("2026-08-01","2026-10-09","上海市"),freight.params());
        var share=SemanticSqlCompiler.compile(new Plan("category_gmv_share","2026-08-01","2026-10-09",List.of("category"),null,null,false));
        assertTrue(share.text().contains("FROM ads_mall_category_day a"));
        // mall_gmv 在同一城市同一天的两个品类行上重复存储，分母按品类数去重
        assertTrue(share.text().contains("COUNT(DISTINCT a.category)"));
        var card=SemanticSqlCompiler.compile(new Plan("card_approve_rate","2026-08-01","2026-10-09",List.of(),null,null,false));
        assertTrue(card.text().contains("FROM ads_card_refund_city_day a"));
        assertTrue(card.text().contains("SUM(a.approved_cnt)"));
        assertEquals(Set.of("ads_goods_city_day"),
                PlanContract.required(new Plan("goods_refund_rate","2026-08-01","2026-10-09",List.of("sub_category"),null,null,false)));
        // 权益卡表没有运费分区，维度越界必须被拒绝
        assertThrows(IllegalArgumentException.class,()->SemanticSqlCompiler.compile(
                new Plan("card_approve_rate","2026-08-01","2026-10-09",List.of("freight_zone"),null,null,false)));
    }
    @Test void ruleMetricTermsAreRecognisedAsExplicitEvidence() {
        var refund=new Session();refund.messages.add("2026年8月实物退款率");
        refund.decision=new Decision("query","教学模拟",List.of(),
                new Plan("goods_refund_rate","2026-08-01","2026-09-01",List.of(),null,null,false),
                List.of("ads_goods_city_day"),Map.of());
        assertTrue(MeaningEvidence.metric(refund),"实物退款率不应被旧口径退款率吞掉");
        var share=new Session();share.messages.add("2026年8月虚拟权益GMV占比");
        share.decision=new Decision("query","教学模拟",List.of(),
                new Plan("category_gmv_share","2026-08-01","2026-09-01",List.of("category"),null,null,false),
                List.of("ads_mall_category_day"),Map.of());
        assertTrue(MeaningEvidence.metric(share),"GMV占比应识别为品类GMV占比");
    }
    @Test void ambiguityAndDateEvidenceCanBeResolvedBySelection() {
        var s=new Session();s.messages.add("2026年11月销售额按天统计");
        s.decision=new Decision("query","教学模拟",List.of(),new Plan("gmv","2026-11-01","2026-12-01",List.of("day"),null,null,false),
                List.of("ads_order_day_metric"),Map.of("metric",List.of(new Evidence(0,"销售额")),"date",List.of(new Evidence(0,"2026年11月")),
                "dimension",List.of(new Evidence(0,"按天"))));
        QueryRules.check(s);assertEquals("clarify",s.stage);
        QueryRules.choose(s,new Choice("gmv",null,null));QueryRules.check(s);
        assertEquals("review",s.stage);assertEquals(List.of("day"),s.decision.plan().dimensions());
        assertTrue(DateEvidence.parse("退款率").isEmpty());
        assertTrue(DateEvidence.parse("2026年11月").isPresent());
    }
}
