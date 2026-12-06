package course.text2sql;

import java.sql.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.stereotype.Component;
import static course.text2sql.Types.Sql;

@Component
public class ReadOnlyQueryExecutor {
    private final DataSource dataSource;
    public ReadOnlyQueryExecutor(DataSource dataSource) { this.dataSource = dataSource; }
    public List<List<Object>> execute(Sql sql) throws SQLException {
        // SQLite 不支持数据库账号级只读，这里在入口再挡一次写语句。
        String head = sql.text().stripLeading().toUpperCase(Locale.ROOT);
        if (!head.startsWith("SELECT") && !head.startsWith("WITH")) throw new SQLException("仅允许只读查询");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql.text())) {
                statement.setQueryTimeout(3);
                statement.setMaxRows(1001);
                for (int i = 0; i < sql.params().size(); i++) statement.setObject(i + 1, sql.params().get(i));
                List<List<Object>> rows = new ArrayList<>();
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        List<Object> row = new ArrayList<>();
                        for (int i = 1; i <= result.getMetaData().getColumnCount(); i++) row.add(result.getObject(i));
                        rows.add(row);
                        if (rows.size() > 1000) throw new SQLException("结果超过1000行，请缩小范围");
                    }
                }
                connection.rollback();
                return rows;
            }
        }
    }
}
