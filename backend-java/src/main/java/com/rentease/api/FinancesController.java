package com.rentease.api;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.Query;
import com.rentease.http.RequestData;
import com.rentease.util.Csv;
import com.rentease.util.Fmt;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Expenses and financial reports, for property owners.
 *
 * Income is rent actually received: confirmed payments, by the date they were paid. Expenses are
 * what the owner recorded for each property. Net = income - expenses. Reports cover any date
 * range and can be downloaded as CSV.
 */
@RestController
@Endpoint(roles = "owner")
public class FinancesController {
    public static final List<String[]> EXPENSE_CATEGORIES = List.of(
        new String[] {"maintenance", "Maintenance"},
        new String[] {"repairs", "Repairs"},
        new String[] {"utilities", "Utilities"},
        new String[] {"taxes", "Taxes & fees"},
        new String[] {"insurance", "Insurance"},
        new String[] {"salaries", "Salaries & services"},
        new String[] {"cleaning", "Cleaning"},
        new String[] {"other", "Other"});
    private static final Map<String, String> CATEGORY_LABEL = Users.labels(EXPENSE_CATEGORIES);

    private final Db db;

    public FinancesController(Db db) {
        this.db = db;
    }

    private static Map<String, Object> expenseJson(Row e) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("id", e.get("property_id"));
        property.put("name", e.get("property_name"));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", e.get("id"));
        data.put("property", property);
        data.put("category", e.get("category"));
        data.put("category_display", CATEGORY_LABEL.get(e.str("category")));
        data.put("amount", Fmt.money(e.lng("amount")));
        data.put("spent_on", e.get("spent_on"));
        data.put("note", e.get("note"));
        data.put("created_at", Fmt.iso(e.str("created_at")));
        return data;
    }

    public record Period(String start, String end) {}

    /** The report's date range from ?start=&end= (default: this month so far). */
    static Period period(HttpServletRequest req) {
        String day = Fmt.today();
        String start = Query.text(req, "start");
        String end = Query.text(req, "end");
        start = Fmt.isValidDate(start) ? start : day.substring(0, 8) + "01";
        end = Fmt.isValidDate(end) ? end : day;
        if (start.compareTo(end) > 0) {
            throw ApiException.formErrors(Map.of("end", List.of("The end date must be on or after the start date.")));
        }
        return new Period(start, end);
    }

    /** A whole number from text of digits only, or -1 (matches nothing) when it's too big. */
    private static long digits(String text) {
        return text.length() <= 18 ? Long.parseLong(text) : -1;
    }

    // ---------------------------------------------------------------- report

    public record PropertyTotals(long id, String name, long income, long payments, long expenses) {
        long net() {
            return income - expenses;
        }
    }

    public record CategoryTotal(String category, String label, long total) {}

    public record Report(String start, String end, long totalIncome, long totalExpenses, List<PropertyTotals> properties,
            List<CategoryTotal> categories) {
        long net() {
            return totalIncome - totalExpenses;
        }
    }

    /** Income, expenses, and net for the owner's properties between `start` and `end` (inclusive). */
    public Report financialReport(long ownerId, Period period) {
        List<Row> properties = db.all("SELECT id, name FROM properties WHERE owner_id = ? ORDER BY name, id", ownerId);
        List<Row> income = db.all("""
            SELECT u.property_id, SUM(pay.amount) AS total, COUNT(*) AS n FROM payments pay
            JOIN applications a ON a.id = pay.tenancy_id JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
            WHERE p.owner_id = ? AND pay.status = 'confirmed' AND pay.paid_on >= ? AND pay.paid_on <= ?
            GROUP BY u.property_id""", ownerId, period.start(), period.end());
        List<Row> expenses = db.all("""
            SELECT e.property_id, e.category, SUM(e.amount) AS total FROM expenses e JOIN properties p ON p.id = e.property_id
            WHERE p.owner_id = ? AND e.spent_on >= ? AND e.spent_on <= ? GROUP BY e.property_id, e.category""",
            ownerId, period.start(), period.end());
        Map<Long, long[]> byProperty = new LinkedHashMap<>(); // income, payments, expenses
        for (Row p : properties) byProperty.put(p.id(), new long[3]);
        for (Row row : income) {
            long[] t = byProperty.get(row.num("property_id"));
            t[0] = row.num("total");
            t[1] = row.num("n");
        }
        Map<String, Long> byCategory = new HashMap<>();
        for (Row row : expenses) {
            byProperty.get(row.num("property_id"))[2] += row.num("total");
            byCategory.merge(row.str("category"), row.num("total"), Long::sum);
        }
        List<PropertyTotals> rows = new ArrayList<>();
        for (Row p : properties) {
            long[] t = byProperty.get(p.id());
            rows.add(new PropertyTotals(p.id(), p.str("name"), t[0], t[1], t[2]));
        }
        List<CategoryTotal> categories = EXPENSE_CATEGORIES.stream().filter(c -> byCategory.containsKey(c[0]))
            .map(c -> new CategoryTotal(c[0], c[1], byCategory.get(c[0]))).toList();
        return new Report(period.start(), period.end(), rows.stream().mapToLong(PropertyTotals::income).sum(),
            rows.stream().mapToLong(PropertyTotals::expenses).sum(), rows, categories);
    }

    /** "YYYY-MM" for each of the last `count` months, oldest first, ending with the month of `day`. */
    public static List<String> lastMonths(String day, int count) {
        LocalDate first = LocalDate.parse(day).withDayOfMonth(1);
        List<String> months = new ArrayList<>();
        for (int i = count - 1; i >= 0; i--) months.add(first.minusMonths(i).toString().substring(0, 7));
        return months;
    }

    public record MonthTotals(String month, long income, long expenses) {
        long net() {
            return income - expenses;
        }
    }

    /** Income and expenses for each of the owner's last `count` months (this month so far included). */
    public List<MonthTotals> monthlyTotals(long ownerId, int count, String day) {
        List<String> months = lastMonths(day, count);
        String start = months.get(0) + "-01";
        Map<String, Long> income = new HashMap<>();
        for (Row r : db.all("""
                SELECT SUBSTR(pay.paid_on, 1, 7) AS month, SUM(pay.amount) AS total FROM payments pay
                JOIN applications a ON a.id = pay.tenancy_id JOIN units u ON u.id = a.unit_id JOIN properties p ON p.id = u.property_id
                WHERE p.owner_id = ? AND pay.status = 'confirmed' AND pay.paid_on >= ? AND pay.paid_on <= ?
                GROUP BY SUBSTR(pay.paid_on, 1, 7)""", ownerId, start, day)) {
            income.put(r.str("month"), r.num("total"));
        }
        Map<String, Long> spent = new HashMap<>();
        for (Row r : db.all("""
                SELECT SUBSTR(e.spent_on, 1, 7) AS month, SUM(e.amount) AS total FROM expenses e JOIN properties p ON p.id = e.property_id
                WHERE p.owner_id = ? AND e.spent_on >= ? AND e.spent_on <= ? GROUP BY SUBSTR(e.spent_on, 1, 7)""",
                ownerId, start, day)) {
            spent.put(r.str("month"), r.num("total"));
        }
        return months.stream().map(m -> new MonthTotals(m, income.getOrDefault(m, 0L), spent.getOrDefault(m, 0L))).toList();
    }

    // -------------------------------------------------------------- expenses

    @GetMapping("/api/owner/expenses/")
    public Map<String, Object> expenses(@CurrentUser Row user, HttpServletRequest req) {
        Period p = period(req);
        List<Object> params = new ArrayList<>(List.of(user.id(), p.start(), p.end()));
        String where = "p.owner_id = ? AND e.spent_on >= ? AND e.spent_on <= ?";
        String property = Query.text(req, "property");
        if (property.matches("\\d+")) {
            where += " AND e.property_id = ?";
            params.add(digits(property));
        }
        List<Row> expenses = db.all("""
            SELECT e.*, p.name AS property_name FROM expenses e JOIN properties p ON p.id = e.property_id
            WHERE %s ORDER BY e.spent_on DESC, e.id DESC""".formatted(where), params.toArray());
        List<Map<String, Object>> categories = new ArrayList<>();
        for (String[] c : EXPENSE_CATEGORIES) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", c[0]);
            m.put("label", c[1]);
            categories.add(m);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("start", p.start());
        result.put("end", p.end());
        result.put("expenses", expenses.stream().map(FinancesController::expenseJson).toList());
        result.put("total", Fmt.money(expenses.stream().mapToLong(e -> e.num("amount")).sum()));
        result.put("categories", categories);
        return result;
    }

    @PostMapping("/api/owner/expenses/")
    public ResponseEntity<Map<String, Object>> addExpense(@CurrentUser Row user, RequestData body) {
        Form form = body.form();
        String propertyId = form.text("property");
        String category = form.choice("category", EXPENSE_CATEGORIES);
        Long amount = form.money("amount", true, 1);
        String spentOn = form.date("spent_on");
        String note = form.optionalText("note", 255);
        Row prop = null;
        if (!propertyId.isEmpty()) {
            // Only the owner's own properties can be chosen.
            if (propertyId.matches("\\d+")) {
                prop = db.get("SELECT * FROM properties WHERE id = ? AND owner_id = ?", digits(propertyId), user.id());
            }
            if (prop == null) form.error("property", "Select a valid choice. That choice is not one of the available choices.");
        }
        if (spentOn != null && spentOn.compareTo(Fmt.today()) > 0) form.error("spent_on", "The expense date cannot be in the future.");
        form.check();
        db.insert("INSERT INTO expenses (property_id, category, amount, spent_on, note, created_at) VALUES (?, ?, ?, ?, ?, ?)",
            prop.id(), category, amount, spentOn, note, Fmt.nowIso());
        return ResponseEntity.status(201).body(Map.of("message",
            CATEGORY_LABEL.get(category) + " expense of " + Fmt.peso(amount) + " recorded for " + prop.str("name") + "."));
    }

    @DeleteMapping("/api/owner/expenses/{id}/")
    public Map<String, Object> deleteExpense(@PathVariable String id, @CurrentUser Row user) {
        Row expense = db.get("SELECT e.* FROM expenses e JOIN properties p ON p.id = e.property_id WHERE e.id = ? AND p.owner_id = ?",
            Ids.parse(id), user.id());
        if (expense == null) throw ApiException.notFound();
        db.run("DELETE FROM expenses WHERE id = ?", expense.id());
        return Map.of("message", "Expense of " + Fmt.peso(expense.num("amount")) + " deleted.");
    }

    // --------------------------------------------------------------- reports

    @GetMapping("/api/owner/reports/")
    public Map<String, Object> report(@CurrentUser Row user, HttpServletRequest req) {
        Report r = financialReport(user.id(), period(req));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("start", r.start());
        result.put("end", r.end());
        result.put("total_income", Fmt.money(r.totalIncome()));
        result.put("total_expenses", Fmt.money(r.totalExpenses()));
        result.put("net", Fmt.money(r.net()));
        result.put("properties", r.properties().stream().map(p -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.id());
            m.put("name", p.name());
            m.put("income", Fmt.money(p.income()));
            m.put("payments", p.payments());
            m.put("expenses", Fmt.money(p.expenses()));
            m.put("net", Fmt.money(p.net()));
            return m;
        }).toList());
        result.put("categories", r.categories().stream().map(c -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("category", c.category());
            m.put("label", c.label());
            m.put("total", Fmt.money(c.total()));
            return m;
        }).toList());
        result.put("today", Fmt.today());
        return result;
    }

    @GetMapping("/api/owner/reports/monthly/")
    public Map<String, Object> monthly(@CurrentUser Row user, HttpServletRequest req) {
        // 6 or 12 months (the default).
        String requested = Query.text(req, "months").strip();
        int count = 12;
        try {
            if (!requested.isEmpty() && Double.parseDouble(requested) == 6) count = 6;
        } catch (NumberFormatException notNumber) {
            // not a number: the default
        }
        List<Map<String, Object>> months = monthlyTotals(user.id(), count, Fmt.today()).stream().map(m -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("month", m.month());
            data.put("income", Fmt.money(m.income()));
            data.put("expenses", Fmt.money(m.expenses()));
            data.put("net", Fmt.money(m.net()));
            return data;
        }).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("months", months);
        result.put("today", Fmt.today());
        return result;
    }

    /** The report as a CSV file (opens in Excel or Google Sheets). */
    @GetMapping("/api/owner/reports/export/")
    public ResponseEntity<byte[]> export(@CurrentUser Row user, HttpServletRequest req) {
        Report r = financialReport(user.id(), period(req));
        List<Row> expenses = db.all("""
            SELECT e.*, p.name AS property_name FROM expenses e JOIN properties p ON p.id = e.property_id
            WHERE p.owner_id = ? AND e.spent_on >= ? AND e.spent_on <= ? ORDER BY e.spent_on, e.id""",
            user.id(), r.start(), r.end());
        List<List<Object>> lines = new ArrayList<>();
        lines.add(Csv.row("RentEase financial report", r.start() + " to " + r.end()));
        lines.add(List.of());
        lines.add(Csv.row("Property", "Payments received (PHP)", "Payments", "Expenses (PHP)", "Net (PHP)"));
        for (PropertyTotals p : r.properties()) {
            lines.add(Csv.row(p.name(), Fmt.money(p.income()), p.payments(), Fmt.money(p.expenses()), Fmt.money(p.net())));
        }
        lines.add(Csv.row("Total", Fmt.money(r.totalIncome()), r.properties().stream().mapToLong(PropertyTotals::payments).sum(),
            Fmt.money(r.totalExpenses()), Fmt.money(r.net())));
        lines.add(List.of());
        lines.add(Csv.row("Expenses"));
        lines.add(Csv.row("Date", "Property", "Category", "Amount (PHP)", "Note"));
        for (Row e : expenses) {
            lines.add(Csv.row(e.get("spent_on"), e.get("property_name"), CATEGORY_LABEL.get(e.str("category")),
                Fmt.money(e.lng("amount")), e.get("note")));
        }
        return Csv.download(lines, "rentease-report-" + r.start() + "-to-" + r.end() + ".csv");
    }
}
