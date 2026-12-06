package course.text2sql;

import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** 支持的日期语法；不能确定连续区间时交给日期选择器。 */
final class DateEvidence {
    // 与 policy.txt 中的业务日期保持一致；数据覆盖到这一天。
    private static final LocalDate TODAY = LocalDate.of(2026, 10, 8);
    private static final String DATE = "(?:(\\d{4})年)?(?:(\\d{1,2})月)?(\\d{1,2})日";
    private static final String MONTH = "(?:(\\d{4})年)?(\\d{1,2})月";
    record Range(LocalDate start, LocalDate end) {
        boolean matches(Types.Plan plan) {
            if (start.toString().equals(plan.start()) && end.toString().equals(plan.end())) return true;
            // 业务当月允许「月初 ~ 业务今天+1」的 MTD 口径：数据本身只到业务今天，
            // 与完整自然月查询结果一致，不应因模型按今天截断而要求澄清。
            return start.equals(TODAY.withDayOfMonth(1))
                    && start.toString().equals(plan.start())
                    && TODAY.plusDays(1).toString().equals(plan.end());
        }
    }
    static Optional<Range> parse(String text) {
        try { return Optional.ofNullable(read(text.replaceAll("\\s+", ""))); }
        catch (DateTimeException exception) { return Optional.empty(); }
    }
    private static Range read(String text) {
        // 离散日期和排除条件不能压成一个连续区间。
        if (text.matches(".*(?:日和|日、|日及|不要|排除|不含|不包括).*")) return null;
        var days = Pattern.compile(DATE).matcher(text);
        List<LocalDate> dates = new ArrayList<>();
        int year = TODAY.getYear(), month = TODAY.getMonthValue(), previousEnd = -1;
        while (days.find()) {
            if (previousEnd >= 0 && !text.substring(previousEnd, days.start()).matches("至|到|—|~|～|-")) return null;
            year = days.group(1) == null ? year : Integer.parseInt(days.group(1));
            month = days.group(2) == null ? month : Integer.parseInt(days.group(2));
            dates.add(LocalDate.of(year, month, Integer.parseInt(days.group(3))));
            previousEnd = days.end();
        }
        if (!dates.isEmpty()) return interval(dates);
        var iso = Pattern.compile("(?<!\\d)\\d{4}-\\d{2}-\\d{2}(?!\\d)").matcher(text);
        previousEnd = -1;
        while (iso.find()) {
            if (previousEnd >= 0 && !text.substring(previousEnd, iso.start()).matches("至|到|/|~|～")) return null;
            dates.add(LocalDate.parse(iso.group())); previousEnd = iso.end();
        }
        if (!dates.isEmpty()) return interval(dates);
        var relative = List.of("今天", "昨天", "本月", "上月");
        if (relative.stream().filter(text::contains).count() > 1) return null;
        for (String word : relative) {
            if (!text.contains(word)) continue;
            LocalDate start = word.equals("昨天") ? TODAY.minusDays(1) : TODAY;
            if (word.endsWith("月")) start = TODAY.withDayOfMonth(1).minusMonths(word.equals("上月") ? 1 : 0);
            return new Range(start, word.endsWith("月") ? start.plusMonths(1) : start.plusDays(1));
        }
        var quarter = Pattern.compile("(?:(\\d{4})年)?第([一二三四1-4])季度").matcher(text);
        if (quarter.find()) {
            int q = "一二三四".indexOf(quarter.group(2)) + 1;
            if (q == 0) q = Integer.parseInt(quarter.group(2));
            LocalDate start = LocalDate.of(quarter.group(1) == null ? year : Integer.parseInt(quarter.group(1)), q * 3 - 2, 1);
            return new Range(start, start.plusMonths(3));
        }
        var months = Pattern.compile(MONTH).matcher(text);
        previousEnd = -1;
        while (months.find()) {
            if (previousEnd >= 0 && !text.substring(previousEnd, months.start()).matches("至|到|—|~|～|-")) return null;
            year = months.group(1) == null ? year : Integer.parseInt(months.group(1));
            dates.add(LocalDate.of(year, Integer.parseInt(months.group(2)), 1)); previousEnd = months.end();
        }
        if (!dates.isEmpty()) {
            if (dates.size() > 2 || dates.get(0).isAfter(dates.get(dates.size()-1))) return null;
            return new Range(dates.get(0), dates.get(dates.size()-1).plusMonths(1));
        }
        var annual = Pattern.compile("(\\d{4})年(?:全年|整年)").matcher(text);
        if (annual.find()) {
            LocalDate start = LocalDate.of(Integer.parseInt(annual.group(1)), 1, 1);
            return new Range(start, start.plusYears(1));
        }
        return null;
    }
    private static Range interval(List<LocalDate> dates) {
        if (dates.size() > 2 || dates.get(0).isAfter(dates.get(dates.size()-1))) return null;
        return new Range(dates.get(0), dates.get(dates.size()-1).plusDays(1));
    }
}
