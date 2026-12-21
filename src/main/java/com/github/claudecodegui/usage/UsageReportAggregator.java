package com.github.claudecodegui.usage;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.time.LocalDate;

import static com.github.claudecodegui.usage.UsageParser.Source;

/**
 * Backend port of the webview report aggregation (upstream UsageStatistics/data.ts).
 * Consumes the published hourly rows (UsageCache snapshot layout) and builds the
 * report payload for the dashboard; the frontend only formats values for display.
 */
public final class UsageReportAggregator {
    private static final List<String> SOURCES = List.of("Codex", "Claude", "Antigravity", "DSH", "Gemini", "OpenCode");

    /** One published hourly row, in UsageCache snapshot column order. */
    public record Row(String source, String hour, String model, String project, long input, long output,
                      long cache, long reasoning, Double usd, long chats, int reasoningKnown) {}

    /** Report filter, resolved by the frontend against the local date. */
    public record Filter(int period, String from, String to, String source, String today) {}

    /** Mutable accumulator matching the webview Totals shape; {@code source} is set on model rows only. */
    static final class Totals {
        String label = "";
        long n;
        long input;
        long output;
        long cache;
        long reasoning;
        boolean known = true;
        double usd;
        boolean unpriced;
        long chats;
        String source;
        Map<String, Totals> stacks = new LinkedHashMap<>();
    }

    record ProviderSummary(String name, int size) {}

    static final class Report {
        String from;
        String to;
        String first;
        String source;
        Totals info;
        Totals whole;
        Totals week;
        Totals month;
        List<Totals> daily;
        List<Totals> heat;
        List<String> active;
        List<Totals> trend;
        List<Totals> models;
        List<ProviderSummary> providers;
        List<Totals> projects;
    }

    private UsageReportAggregator() {}

    /** Parses snapshot JSON rows into typed rows; keeps malformed lines out of the report. */
    static List<Row> rows(Collection<com.google.gson.JsonArray> batches) {
        List<Row> rows = new ArrayList<>();
        for (com.google.gson.JsonArray batch : batches) {
            for (int i = 0; i < batch.size(); i++) {
                com.google.gson.JsonArray r = batch.get(i).getAsJsonArray();
                if (r.size() < 10) {
                    continue;
                }
                rows.add(new Row(r.get(0).getAsString(), r.get(1).getAsString(), r.get(2).getAsString(),
                        r.get(3).getAsString(), r.get(4).getAsLong(), r.get(5).getAsLong(), r.get(6).getAsLong(),
                        r.get(7).getAsLong(), r.get(8).isJsonNull() ? null : r.get(8).getAsDouble(),
                        r.get(9).getAsLong(), r.size() > 10 ? r.get(10).getAsInt() : 1));
            }
        }
        return rows;
    }

    /** Port of the webview aggregate(): same period semantics, stacks and trend grouping. */
    static Report aggregate(List<Row> rows, Filter filter) {
        String today = filter.today();
        String first = today;
        for (Row r : rows) {
            String day = r.hour().length() >= 10 ? r.hour().substring(0, 10) : today;
            if (day.compareTo(first) < 0) {
                first = day;
            }
        }
        LocalDate todayDate = LocalDate.parse(today);
        String from = switch (filter.period()) {
            case 0 -> today;
            case 1 -> shift(today, -6);
            case 2 -> today.substring(0, 8) + "01";
            case 3 -> first;
            default -> filter.from();
        };
        String to = filter.period() == 4 ? filter.to() : today;
        LocalDate fromDate = LocalDate.parse(from);
        LocalDate toDate = LocalDate.parse(to);

        Map<String, Totals> days = new LinkedHashMap<>();
        Map<String, Totals> models = new LinkedHashMap<>();
        Map<String, Totals> projects = new LinkedHashMap<>();
        Map<String, java.util.Set<String>> providers = new LinkedHashMap<>();
        List<Totals> hours = new ArrayList<>();
        for (int h = 0; h < 24; h++) {
            hours.add(point(String.format(Locale.ROOT, "%02d", h) + ":00"));
        }
        Totals info = point("");
        Totals whole = point("");
        Totals week = empty();
        Totals month = empty();
        String weekStart = shift(today, -6);
        String monthStart = shift(today, -29);

        for (Row r : rows) {
            String origin = r.source();
            String day = r.hour().substring(0, 10);
            Totals entry = new Totals();
            entry.label = day;
            entry.n = r.input() + r.output() + r.cache() + r.reasoning();
            entry.input = r.input();
            entry.output = r.output();
            entry.cache = r.cache();
            entry.reasoning = r.reasoning();
            entry.usd = r.usd() == null ? 0 : r.usd();
            entry.unpriced = r.usd() == null;
            entry.chats = r.chats();
            entry.known = r.reasoningKnown() != 0;
            boolean inRange = day.compareTo(from) >= 0 && day.compareTo(to) <= 0;
            if (inRange) {
                stack(whole, origin, entry);
                providers.computeIfAbsent(origin, k -> new java.util.HashSet<>());
                if (!r.model().isEmpty() && entry.n > 0) {
                    providers.get(origin).add(r.model());
                }
            }
            if (!filter.source().isEmpty() && !origin.equals(filter.source())) {
                continue;
            }
            Totals dayPoint = days.computeIfAbsent(day, k -> point(k));
            stack(dayPoint, origin, entry);
            if (day.compareTo(weekStart) >= 0 && day.compareTo(today) <= 0) {
                add(week, entry);
            }
            if (day.compareTo(monthStart) >= 0 && day.compareTo(today) <= 0) {
                add(month, entry);
            }
            if (!inRange) {
                continue;
            }
            stack(info, origin, entry);
            if (fromDate.equals(toDate)) {
                stack(hours.get(Integer.parseInt(r.hour().substring(11))), origin, entry);
            }
            Totals project = projects.computeIfAbsent(r.project(), k -> empty(k));
            add(project, entry);
            String key = origin + ":" + r.model();
            Totals model = models.get(key);
            if (model == null) {
                model = new Totals();
                model.label = r.model();
                model.source = origin;
                models.put(key, model);
            }
            add(model, entry);
        }

        List<Totals> daily = new ArrayList<>();
        for (LocalDate d = fromDate; !d.isAfter(toDate); d = d.plusDays(1)) {
            String label = d.toString();
            daily.add(days.getOrDefault(label, point(label)));
        }
        List<String> active = days.values().stream().filter(x -> x.n > 0).map(x -> x.label).sorted()
                .toList();
        int todayUtcDay = todayDate.getDayOfWeek().getValue() % 7;
        LocalDate heatStart = todayDate.plusDays(-70 - todayUtcDay);
        List<Totals> heat = new ArrayList<>();
        for (int i = 0; i < 77; i++) {
            String date = heatStart.plusDays(i).toString();
            heat.add(days.getOrDefault(date, point(date)));
        }
        List<Totals> trend = new ArrayList<>();
        if (fromDate.equals(toDate)) {
            trend = hours;
        } else {
            int stride = (int) Math.ceil((double) daily.size() / 42);
            if (stride < 1) {
                stride = 1;
            }
            for (int i = 0; i < daily.size(); i += stride) {
                List<Totals> slice = daily.subList(i, Math.min(i + stride, daily.size()));
                Totals last = slice.get(slice.size() - 1);
                Totals group = point(slice.size() > 1 ? slice.get(0).label + " – " + last.label : slice.get(0).label);
                for (Totals d : slice) {
                    for (String key : SOURCES) {
                        Totals stackEntry = d.stacks.get(key);
                        if (stackEntry != null) {
                            stack(group, key, stackEntry);
                        }
                    }
                }
                trend.add(group);
            }
        }
        List<Totals> modelList = models.values().stream().filter(v -> v.n > 0)
                .sorted((a, b) -> Long.compare(b.n, a.n)).toList();
        List<ProviderSummary> providerList = providers.entrySet().stream()
                .map(e -> new ProviderSummary(e.getKey(), e.getValue().size()))
                .sorted((a, b) -> Long.compare(whole.stacks.get(b.name()).n, whole.stacks.get(a.name()).n))
                .toList();

        Report report = new Report();
        report.from = from;
        report.to = to;
        report.first = first;
        report.source = filter.source();
        report.info = info;
        report.whole = whole;
        report.week = week;
        report.month = month;
        report.daily = daily;
        report.heat = heat;
        report.active = active;
        report.trend = trend;
        report.models = modelList;
        report.providers = providerList;
        report.projects = new ArrayList<>(projects.values());
        return report;
    }

    /** Port of the webview csv(): fully priced daily rows for the export dialog. */
    static String csv(Report report) {
        StringBuilder out = new StringBuilder();
        for (Totals v : report.daily) {
            if (out.length() > 0) {
                out.append("\r\n");
            }
            out.append(v.label).append(',')
                    .append(report.source.isEmpty() ? "All" : report.source).append(',')
                    .append(v.n).append(',')
                    .append(v.input).append(',')
                    .append(v.output).append(',')
                    .append(v.cache).append(',')
                    .append(v.known ? String.valueOf(v.reasoning) : "").append(',')
                    .append(v.unpriced ? "" : String.format(Locale.ROOT, "%.6f", v.usd)).append(',')
                    .append(count(v).map(String::valueOf).orElse(""));
        }
        return out.toString();
    }

    /** Port of the webview count(): chats, or null when activity has no chat, or 0 when empty. */
    private static java.util.Optional<Long> count(Totals v) {
        if (v.chats > 0) {
            return java.util.Optional.of(v.chats);
        }
        return v.n > 0 ? java.util.Optional.empty() : java.util.Optional.of(0L);
    }

    private static String shift(String date, int delta) {
        return LocalDate.parse(date).plusDays(delta).toString();
    }

    private static Totals empty() {
        return new Totals();
    }

    private static Totals empty(String label) {
        Totals t = empty();
        t.label = label;
        return t;
    }

    private static Totals point(String label) {
        Totals t = empty(label);
        return t;
    }

    private static void add(Totals a, Totals b) {
        a.n += b.n;
        a.known &= b.known;
        a.input += b.input;
        a.output += b.output;
        a.cache += b.cache;
        a.reasoning += b.reasoning;
        a.usd += b.usd;
        a.unpriced |= b.unpriced;
        a.chats += b.chats;
    }

    private static void stack(Totals p, String source, Totals entry) {
        add(p, entry);
        add(p.stacks.computeIfAbsent(source, k -> empty(k)), entry);
    }
}
