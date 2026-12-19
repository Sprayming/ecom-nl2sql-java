package course.text2sql;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static course.text2sql.Types.*;

class DatabaseLessonTest {
    private static ReadOnlyQueryExecutor executor() {
        String path = System.getProperty("nl2sql.db", "data/ecom_platform.db");
        return new ReadOnlyQueryExecutor(new DriverManagerDataSource("jdbc:sqlite:" + path));
    }
    /** 按第一个维度列把「维度值, 指标值」结果摊平成 Map，便于断言分组结果。 */
    private static Map<String, Double> byDimension(String metric, String dimension) throws SQLException {
        Map<String, Double> values = new HashMap<>();
        for (List<Object> row : executor().execute(SemanticSqlCompiler.compile(
                new Plan(metric, "2026-08-01", "2026-10-09", List.of(dimension), null, null, false)))) {
            values.put(String.valueOf(row.get(0)), ((Number) row.get(1)).doubleValue());
        }
        return values;
    }
    @Test void compiledSqlRunsAndWritesAreBlocked() throws Exception {
        var rows = executor().execute(SemanticSqlCompiler.compile(
                new Plan("refund_rate", "2026-10-01", "2026-10-22", List.of(), null, null, false)));
        assertEquals(1, rows.size());
        double rate = ((Number) rows.get(0).get(0)).doubleValue();
        assertTrue(rate > 0.05 && rate < 0.07, "退款率应约等于 退款单量/成交单量");
        assertThrows(SQLException.class, () -> executor().execute(new Sql("DELETE FROM ads_order_day_metric", List.of())));
    }
    @Test void freeZoneFreightIsZeroAndRemoteZoneIsNot() throws Exception {
        Map<String, Double> freight = byDimension("freight_income", "freight_zone");
        assertEquals(0.0, freight.get("free"), 1e-9, "江浙沪包邮区运费必须恒为 0");
        assertEquals(37720.0, freight.get("remote"), 1e-6);
        assertEquals(36260.0, freight.get("standard"), 1e-6);
        assertTrue(freight.get("remote") > 0 && freight.get("standard") > 0, "非包邮区运费必须大于 0");
        Map<String, Double> avg = byDimension("avg_freight", "freight_zone");
        assertEquals(0.0, avg.get("free"), 1e-9);
        assertEquals(32.18, avg.get("remote"), 1e-9, "偏远地区首重 18 元，单均运费应高于其余地区");
        assertEquals(9.58, avg.get("standard"), 1e-9);
        assertTrue(avg.get("remote") > avg.get("standard"));
    }
    @Test void categoryGmvShareSplitsMallGmv() throws Exception {
        Map<String, Double> share = byDimension("category_gmv_share", "category");
        assertEquals(0.2077, share.get("physical"), 1e-9);
        assertEquals(0.7923, share.get("virtual"), 1e-9);
        assertEquals(1.0, share.get("physical") + share.get("virtual"), 1e-9, "两个品类的 GMV 占比之和应为 100%");
        Map<String, Double> gmv = byDimension("category_gmv", "category");
        assertEquals(570659.2, gmv.get("physical"), 1e-6);
        assertEquals(2177366.69, gmv.get("virtual"), 1e-6);
    }
    @Test void redeemedCardsCannotBeRefunded() throws Exception {
        List<List<Object>> applied = executor().execute(SemanticSqlCompiler.compile(
                new Plan("card_apply_cnt", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        List<List<Object>> approved = executor().execute(SemanticSqlCompiler.compile(
                new Plan("card_approved_cnt", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        List<List<Object>> redeemedRejected = executor().execute(SemanticSqlCompiler.compile(
                new Plan("card_redeem_reject_cnt", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        long apply = ((Number) applied.get(0).get(0)).longValue();
        long pass = ((Number) approved.get(0).get(0)).longValue();
        long redeemRejected = ((Number) redeemedRejected.get(0).get(0)).longValue();
        assertEquals(4095, apply);
        assertEquals(1781, pass);
        assertEquals(2314, redeemRejected);
        assertEquals(apply, pass + redeemRejected, "被拒的申请都是核销后拒退，通过量与核销后拒退量之和应等于申请量");
        Map<String, Double> rate = new HashMap<>();
        for (List<Object> row : executor().execute(SemanticSqlCompiler.compile(
                new Plan("card_redeem_reject_rate", "2026-08-01", "2026-10-09", List.of(), null, null, false)))) {
            rate.put("reject", ((Number) row.get(0)).doubleValue());
        }
        assertEquals(1.0, rate.get("reject"), 1e-9, "拒退应全部发生在已核销的卡上");
        List<List<Object>> approveRate = executor().execute(SemanticSqlCompiler.compile(
                new Plan("card_approve_rate", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        assertEquals(0.4349, ((Number) approveRate.get(0).get(0)).doubleValue(), 1e-9);
    }
    @Test void physicalGoodsMetricsReadTheGoodsTable() throws Exception {
        List<List<Object>> orders = executor().execute(SemanticSqlCompiler.compile(
                new Plan("goods_order_cnt", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        assertEquals(6601, ((Number) orders.get(0).get(0)).intValue());
        List<List<Object>> refundRate = executor().execute(SemanticSqlCompiler.compile(
                new Plan("goods_refund_rate", "2026-08-01", "2026-10-09", List.of(), null, null, false)));
        assertEquals(0.076, ((Number) refundRate.get(0).get(0)).doubleValue(), 1e-9);
        Map<String, Double> bySub = byDimension("goods_order_cnt", "sub_category");
        assertEquals(2504.0, bySub.get("玻璃水"), 1e-9);
        assertEquals(4, bySub.size());
    }
}
