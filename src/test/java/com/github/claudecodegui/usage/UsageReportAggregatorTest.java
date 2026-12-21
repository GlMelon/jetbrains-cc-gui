package com.github.claudecodegui.usage;

import org.junit.Test;

import java.util.List;

import static com.github.claudecodegui.usage.UsageReportAggregator.Filter;
import static com.github.claudecodegui.usage.UsageReportAggregator.Report;
import static com.github.claudecodegui.usage.UsageReportAggregator.Row;
import static com.github.claudecodegui.usage.UsageReportAggregator.aggregate;
import static com.github.claudecodegui.usage.UsageReportAggregator.csv;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Ports of the aggregate/csv assertions from the upstream data.test.ts (display-only helpers stay in the webview). */
public class UsageReportAggregatorTest {
    private static final Filter FILTER = new Filter(2, "2026-11-30", "2026-12-02", "", "2026-12-16");

    private static List<Row> rows() {
        return List.of(
                new Row("Claude", "2026-11-30T23", "claude-sonnet-4-6", "private", 5, 6, 7, 8, 0.45, 1, 1),
                new Row("Codex", "2026-12-01T0", "gpt-5.4", "private", 10, 20, 30, 40, 1.0, 2, 1),
                new Row("DSH", "2026-12-16T7", "deepseek-v4-pro", "secret", 1, 2, 3, 4, null, 0, 1));
    }

    @Test public void keepsUnpricedTokensOutOfTheCostButMarksTheTotalAsALowerBound() {
        Report r = aggregate(rows(), FILTER);
        assertEquals(110, r.info.n);
        assertTrue(r.info.unpriced);
        assertEquals(1.0, r.info.usd, 1e-9);
        assertFalse(r.info.stacks.get("Codex").unpriced);
        assertTrue(r.info.stacks.get("DSH").unpriced);
        assertEquals(10, r.week.n);
        // month spans today-29..today, so the out-of-range Claude row still feeds it.
        assertEquals(136, r.month.n);
        assertEquals(16, r.daily.size());
        assertEquals(10, r.trend.get(r.trend.size() - 1).stacks.get("DSH").n);
        assertEquals(3, r.active.size());
        assertEquals("gpt-5.4", r.models.get(0).label);
    }

    @Test public void filtersHourlyWeeklyAndCustomRangesAndPreservesSourceDenominators() {
        Report r = aggregate(rows(), new Filter(0, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today()));
        assertEquals(24, r.trend.size());
        assertEquals(10, r.trend.get(7).n);

        assertEquals(10, aggregate(rows(), new Filter(1, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today())).info.n);
        assertEquals(126, aggregate(rows(), new Filter(4, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today())).info.n);

        Report cx = aggregate(rows(), new Filter(2, FILTER.from(), FILTER.to(), "Codex", FILTER.today()));
        assertEquals(100, cx.info.n);
        // whole is accumulated before the source filter, keeping provider ratios honest.
        assertEquals(110, cx.whole.n);
        assertEquals(100, cx.projects.get(0).n);
        assertEquals(100, cx.month.n);
        assertEquals(1, aggregate(List.of(), new Filter(3, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today())).daily.size());
    }

    @Test public void exportsOnlyFullyPricedDailyCosts() {
        List<Row> day = List.of(
                new Row("Codex", "2026-12-16T1", "gpt-5.4", "p", 1, 0, 0, 0, 0.25, 0, 1),
                new Row("Claude", "2026-12-16T2", "unknown", "p", 1, 0, 0, 0, null, 0, 1));
        assertEquals("2026-12-16,All,1,1,0,0,0,0.250000,", csv(aggregate(day.subList(0, 1), new Filter(0, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today()))));
        assertEquals("2026-12-16,All,2,2,0,0,0,,", csv(aggregate(day, new Filter(0, FILTER.from(), FILTER.to(), FILTER.source(), FILTER.today()))));
        String mixed = csv(aggregate(rows(), FILTER));
        assertFalse(mixed.contains("secret"));
        assertFalse(mixed.contains("private"));
        assertFalse(mixed.contains("gpt"));
        assertFalse(mixed.contains("deepseek"));
        assertTrue(mixed.contains("2026-12-16,All,10,1,2,3,4,,"));
    }
}
