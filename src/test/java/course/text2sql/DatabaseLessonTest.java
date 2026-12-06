package course.text2sql;

import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static course.text2sql.Types.*;

class DatabaseLessonTest {
    private static ReadOnlyQueryExecutor executor() {
        String path = System.getProperty("ride.db", "data/ride_hailing.db");
        return new ReadOnlyQueryExecutor(new DriverManagerDataSource("jdbc:sqlite:" + path));
    }
    @Test void compiledSqlRunsAndWritesAreBlocked() throws Exception {
        var rows = executor().execute(SemanticSqlCompiler.compile(
                new Plan("cancel_rate", "2026-10-01", "2026-11-21", List.of(), null, null, false)));
        assertEquals(1, rows.size());
        double rate = ((Number) rows.get(0).get(0)).doubleValue();
        assertTrue(rate > 0.13 && rate < 0.15, "取消率应约等于 (司机取消+乘客取消)/(完单+取消)");
        assertThrows(SQLException.class, () -> executor().execute(new Sql("DELETE FROM orders", List.of())));
    }
}
