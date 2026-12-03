package com.rentease.api;

import static com.rentease.domain.Properties.APPLICATION_SELECT;
import static com.rentease.domain.Properties.COVER_PHOTO;
import static com.rentease.domain.Properties.MANAGER_COLUMNS;
import static com.rentease.domain.Properties.MANAGER_JOIN;
import static com.rentease.domain.Properties.PHOTOS_SELECT;
import static com.rentease.domain.Properties.runs;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Leases;
import com.rentease.domain.Notifications;
import com.rentease.domain.Properties;
import com.rentease.domain.Users;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;
import com.rentease.http.Form;
import com.rentease.http.Query;
import com.rentease.http.RequestData;
import com.rentease.http.UploadedFile;
import com.rentease.media.ImageType;
import com.rentease.media.MediaStorage;
import com.rentease.util.Fmt;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Properties API.
 *
 * Tenant endpoints filter by the signed-in tenant and owner endpoints by the signed-in owner,
 * so nobody can view or change another person's properties, units, or applications (they get a 404).
 *
 * Owners run their own properties. A Property Manager runs the properties an owner assigned to
 * them: they can view them, review applications, and handle payments, but only the owner can
 * edit properties and units or assign managers.
 */
@RestController
public class PropertiesController {
    private static final String DUPLICATE_PROPERTY_MESSAGE = "You already have a property with this name at this address.";
    private static final String INVALID_CHOICE = "Select a valid choice. That choice is not one of the available choices.";

    private final Db db;
    private final Leases leases;
    private final Notifications notifications;
    private final MediaStorage media;

    public PropertiesController(Db db, Leases leases, Notifications notifications, MediaStorage media) {
        this.db = db;
        this.leases = leases;
        this.notifications = notifications;
        this.media = media;
    }

    // ------------------------------------------------------------- helpers

    /** Only the owner may change a property, its units, or its manager. */
    private static void requireOwner(Row user) {
        if (!"owner".equals(user.str("role"))) throw ApiException.message(403, "Only the property owner can change this.");
    }

    private static String moveInDate(Form form) {
        String date = form.date("preferred_move_in", false);
        if (date != null && date.compareTo(Fmt.today()) < 0) form.error("preferred_move_in", "Move-in date cannot be in the past.");
        return date;
    }

    private static ApiException duplicateProperty() {
        return ApiException.formErrors(Map.of("non_field_errors", List.of(DUPLICATE_PROPERTY_MESSAGE)));
    }

    private static ApiException duplicateUnit() {
        return ApiException.formErrors(Map.of("name", List.of("This property already has a unit with that name.")));
    }

    private static String protectedMessage(String name) {
        return name + " has tenancy, lease, or payment records, so it can't be deleted. "
            + "End the lease instead; the records stay for the statement of account.";
    }

    private static ResponseEntity<Map<String, Object>> created(Map<String, Object> body) {
        return ResponseEntity.status(201).body(body);
    }

    private Map<String, Object> cleanProperty(RequestData body, long ownerId, long exceptId) {
        Form form = body.form();
        Map<String, Object> values = new LinkedHashMap<>();
        String name = form.text("name", 150);
        values.put("name", name);
        values.put("property_type", form.choice("property_type", Properties.PROPERTY_TYPES));
        String address = form.text("address", 255);
        values.put("address", address);
        String city = form.text("city", 100);
        values.put("city", city);
        values.put("description", form.optionalText("description", null));
        values.put("amenities", form.optionalText("amenities", 255));
        if (!name.isEmpty() && !address.isEmpty() && !city.isEmpty() && form.ok("name") && form.ok("address") && form.ok("city")) {
            Row clash = db.get("""
                SELECT 1 AS x FROM properties WHERE owner_id = ? AND LOWER(name) = LOWER(?) AND LOWER(address) = LOWER(?)
                AND LOWER(city) = LOWER(?) AND id <> ?""", ownerId, name, address, city, exceptId);
            if (clash != null) form.formError(DUPLICATE_PROPERTY_MESSAGE);
        }
        form.check();
        return values;
    }

    private Map<String, Object> cleanUnit(RequestData body, long propertyId, Row current) {
        long exceptId = current != null ? current.id() : 0;
        Form form = body.form();
        Map<String, Object> values = new LinkedHashMap<>();
        String name = form.text("name", 100);
        values.put("name", name);
        values.put("bedrooms", form.integer("bedrooms", true, 0, 32767));
        values.put("bathrooms", form.integer("bathrooms", true, 0, 32767));
        values.put("floor_area", form.integer("floor_area", true, 0, 2147483647));
        Long rent = form.money("monthly_rent");
        values.put("monthly_rent", rent);
        values.put("status", form.choice("status", Properties.UNIT_STATUSES));
        // Editing without sending a type keeps the unit's current one.
        String currentListing = current != null && current.str("listing_type") != null && !current.str("listing_type").isEmpty()
            ? current.str("listing_type") : "rent";
        String listing = form.has("listing_type") ? form.choice("listing_type", Properties.LISTING_TYPES) : currentListing;
        values.put("listing_type", listing);
        values.put("contract_price", null);
        values.put("term_years", null);
        values.put("interest_rate_bp", null);
        values.put("reservation_fee", 0L);
        // Payment terms: pay every N months (1 to 12). Editing without it keeps the current terms.
        Integer currentInterval = current != null ? current.integer("payment_interval_months") : null;
        values.put("payment_interval_months", form.has("payment_interval_months")
            ? form.integer("payment_interval_months", true, 1, 12)
            : (currentInterval == null || currentInterval == 0 ? 1 : currentInterval));
        // Rent-to-own units also need the contract terms. monthly_rent is then the monthly payment.
        if ("rent_to_own".equals(listing)) {
            Long price = form.money("contract_price", true, 1);
            values.put("contract_price", price);
            values.put("term_years", form.integer("term_years", true, 1, 50));
            // Stored in basis points (5% = 500); recorded for reference, not used to compute payments.
            Long rate = form.money("interest_rate", false, 0);
            values.put("interest_rate_bp", rate);
            if (rate != null && form.ok("interest_rate") && rate > 10000) {
                form.error("interest_rate", "Ensure this value is less than or equal to 100.");
            }
            Long fee = form.money("reservation_fee", false, 0);
            values.put("reservation_fee", fee == null ? 0L : fee);
            if (price != null && price != 0 && rent != null && rent != 0 && form.ok("contract_price") && form.ok("monthly_rent")
                    && rent > price) {
                form.error("monthly_rent", "The monthly payment can’t be more than the contract price.");
            }
        }
        if (!name.isEmpty() && form.ok("name")) {
            Row clash = db.get("SELECT 1 AS x FROM units WHERE property_id = ? AND LOWER(name) = LOWER(?) AND id <> ?",
                propertyId, name, exceptId);
            if (clash != null) form.error("name", "This property already has a unit with that name.");
        }
        if (rent != null && form.ok("monthly_rent") && rent <= 0) {
            form.error("monthly_rent", "rent_to_own".equals(listing)
                ? "The monthly payment must be greater than zero." : "Monthly rent must be greater than zero.");
        }
        form.check();
        return values;
    }

    /** True if the units matching `where` have a tenancy (approved application) or any payment on record. */
    private boolean hasTenancyRecords(String where, long value) {
        return db.get("""
            SELECT 1 AS x FROM applications a JOIN units u ON u.id = a.unit_id
            WHERE %s AND (a.approved_at IS NOT NULL OR EXISTS (SELECT 1 FROM payments pay WHERE pay.tenancy_id = a.id))
            LIMIT 1""".formatted(where), value) != null;
    }

    /** A property's photos, cover first. */
    private List<Map<String, Object>> photos(long propertyId) {
        return db.all(PHOTOS_SELECT, propertyId).stream().map(Properties::photoJson).toList();
    }

    /** Status tabs with counts, and the list filtered to the chosen status. */
    private record ApplicationList(String status, List<Map<String, Object>> tabs, List<Row> rows) {}

    private ApplicationList applicationList(String where, Object[] params, String requested, boolean allFirst) {
        List<Row> rows = db.all(APPLICATION_SELECT + " WHERE " + where + " ORDER BY a.created_at DESC, a.id DESC", params);
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String[] s : Properties.APPLICATION_STATUSES) counts.put(s[0], 0L);
        for (Row row : rows) counts.merge(row.str("status"), 1L, Long::sum);
        List<Map<String, Object>> tabs = new ArrayList<>();
        for (String[] s : Properties.APPLICATION_STATUSES) tabs.add(tab(s[0], s[1], counts.get(s[0])));
        Map<String, Object> everything = tab(allFirst ? "" : "all", "All", rows.size());
        if (allFirst) tabs.add(0, everything);
        else tabs.add(everything);
        boolean valid = counts.containsKey(requested);
        return new ApplicationList(valid ? requested : (String) everything.get("value"), tabs,
            valid ? rows.stream().filter(r -> requested.equals(r.str("status"))).toList() : rows);
    }

    private static Map<String, Object> tab(String value, String label, long count) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("value", value);
        m.put("label", label);
        m.put("count", count);
        return m;
    }

    // ---------------------------------------------------------------- tenant

    @Endpoint(roles = "tenant")
    @GetMapping("/api/browse/")
    public Map<String, Object> browse(HttpServletRequest req) {
        Map<String, Object> query = Query.of(req);
        boolean bound = !query.isEmpty();
        Form form = new Form(bound ? query : Map.of());
        String q = form.optionalText("q", null);
        String type = form.choice("type", Properties.PROPERTY_TYPES, false);
        Integer maxRent = form.integer("max_rent", false, 0, null);
        boolean availableOnly = List.of("1", "true", "on").contains(Query.text(req, "available"));
        boolean invalid = bound && !form.valid();

        // Every property with at least one unit is listed; fully occupied ones are shown (marked as
        // such) after the ones with a vacancy. "Starts at" is the cheapest vacant unit, or the
        // cheapest unit when none is vacant.
        String vacant = "SUM(CASE WHEN u.status = 'vacant' THEN 1 ELSE 0 END)";
        String minRent = "COALESCE(MIN(CASE WHEN u.status = 'vacant' THEN u.monthly_rent END), MIN(u.monthly_rent))";
        List<String> where = new ArrayList<>();
        List<String> having = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (availableOnly) having.add(vacant + " > 0");
        if (bound && !invalid) {
            if (!q.isEmpty()) {
                String like = "%" + q.toLowerCase().replaceAll("([\\\\%_])", "\\\\$1") + "%";
                where.add("(LOWER(p.name) LIKE ? ESCAPE '\\' OR LOWER(p.address) LIKE ? ESCAPE '\\' OR LOWER(p.city) LIKE ? ESCAPE '\\')");
                params.add(like);
                params.add(like);
                params.add(like);
            }
            if (!type.isEmpty()) {
                where.add("p.property_type = ?");
                params.add(type);
            }
            if (maxRent != null) {
                having.add(minRent + " <= ?");
                params.add(maxRent * 100L);
            }
        }
        List<Row> properties = db.all("""
            SELECT p.*, %s AS vacant_count, COUNT(u.id) AS unit_count, %s AS min_rent, %s
            FROM properties p JOIN units u ON u.property_id = p.id
            %s
            GROUP BY p.id%s
            ORDER BY CASE WHEN %s > 0 THEN 0 ELSE 1 END, p.name, p.id""".formatted(vacant, minRent, COVER_PHOTO,
                where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where),
                having.isEmpty() ? "" : " HAVING " + String.join(" AND ", having), vacant), params.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("properties", properties.stream().map(Properties::propertyJson).toList());
        result.put("invalid_filter", invalid);
        return result;
    }

    @Endpoint(roles = "tenant")
    @GetMapping("/api/browse/{id}/")
    public Map<String, Object> browseProperty(@PathVariable String id, @CurrentUser Row user) {
        Row prop = db.get("SELECT * FROM properties WHERE id = ?", Ids.parse(id));
        if (prop == null) throw ApiException.notFound();
        Row owner = db.get("SELECT * FROM users WHERE id = ?", prop.num("owner_id"));
        List<Row> units = db.all("SELECT * FROM units WHERE property_id = ? ORDER BY name, id", prop.id());
        List<Row> pending = db.all("""
            SELECT a.unit_id FROM applications a JOIN units u ON u.id = a.unit_id
            WHERE a.tenant_id = ? AND a.status = 'pending' AND u.property_id = ? ORDER BY a.created_at DESC, a.id DESC""",
            user.id(), prop.id());
        Map<String, Object> ownerJson = new LinkedHashMap<>();
        ownerJson.put("full_name", Users.displayName(owner));
        ownerJson.put("phone", owner.get("phone"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("property", Properties.propertyJson(prop));
        result.put("photos", photos(prop.id()));
        result.put("owner", ownerJson);
        result.put("units", units.stream().map(Properties::unitJson).toList());
        result.put("pending_unit_ids", pending.stream().map(r -> r.get("unit_id")).toList());
        result.put("can_apply", units.stream().anyMatch(u -> "vacant".equals(u.str("status"))));
        return result;
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/browse/{id}/apply/")
    public ResponseEntity<Map<String, Object>> apply(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row prop = db.get("SELECT * FROM properties WHERE id = ?", Ids.parse(id));
        if (prop == null) throw ApiException.notFound();
        Form form = body.form();
        String unitId = form.text("unit");
        if (!form.ok("unit")) form.errors().put("unit", new ArrayList<>(List.of("Please choose a vacant unit.")));
        Row unit = null;
        if (!unitId.isEmpty()) {
            // Only this property's vacant units can be chosen.
            if (unitId.matches("\\d{1,15}")) {
                unit = db.get("SELECT * FROM units WHERE id = ? AND property_id = ? AND status = 'vacant'",
                    Long.parseLong(unitId), prop.id());
            }
            if (unit == null) form.error("unit", INVALID_CHOICE);
        }
        String moveIn = moveInDate(form);
        String message = form.optionalText("message", null);
        String alreadyPending = "You already have a pending application for this unit.";
        if (unit != null && db.get("SELECT 1 AS x FROM applications WHERE tenant_id = ? AND unit_id = ? AND status = 'pending'",
                user.id(), unit.id()) != null) {
            form.formError(alreadyPending);
        }
        form.check();
        String now = Fmt.nowIso();
        long applicationId;
        try {
            applicationId = db.insert("""
                INSERT INTO applications (tenant_id, unit_id, message, preferred_move_in, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'pending', ?, ?)""", user.id(), unit.id(), message, moveIn, now, now);
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw ApiException.formErrors(Map.of("non_field_errors", List.of(alreadyPending)));
            throw error;
        }
        notifications.notify(notifications.runnersOfUnit(unit.id()), "application",
            Users.displayName(user) + " applied for " + unit.str("name") + " at " + prop.str("name") + ".", "/owner/applications");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", applicationId);
        result.put("message", "Application for " + unit.str("name") + " submitted. The owner will review it soon.");
        return created(result);
    }

    @Endpoint(roles = "tenant")
    @GetMapping("/api/applications/")
    public Map<String, Object> applications(@CurrentUser Row user, HttpServletRequest req) {
        ApplicationList list = applicationList("a.tenant_id = ?", new Object[] {user.id()}, Query.text(req, "status"), true);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", list.status());
        result.put("status_tabs", list.tabs());
        result.put("applications", list.rows().stream().map(a -> Properties.applicationJson(a, false)).toList());
        return result;
    }

    /** Filtering by tenant means a tenant can only see and edit their own applications. */
    private Row ownApplication(String id, Row user) {
        Row a = db.get(APPLICATION_SELECT + " WHERE a.id = ? AND a.tenant_id = ?", Ids.parse(id), user.id());
        if (a == null) throw ApiException.notFound();
        return a;
    }

    @Endpoint(roles = "tenant")
    @GetMapping("/api/applications/{id}/")
    public Map<String, Object> application(@PathVariable String id, @CurrentUser Row user) {
        return Map.of("application", Properties.applicationJson(ownApplication(id, user), false));
    }

    @Endpoint(roles = "tenant")
    @PutMapping("/api/applications/{id}/")
    public Map<String, Object> updateApplication(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row a = ownApplication(id, user);
        if (!"pending".equals(a.str("status"))) throw ApiException.fail("Only pending applications can be edited.");
        Form form = body.form();
        String moveIn = moveInDate(form);
        String message = form.optionalText("message", null);
        form.check();
        int changes = db.run("UPDATE applications SET preferred_move_in = ?, message = ?, updated_at = ? WHERE id = ? AND status = 'pending'",
            moveIn, message, Fmt.nowIso(), a.id());
        if (changes == 0) throw ApiException.fail("Only pending applications can be edited.");
        return Map.of("message", "Application for " + a.str("unit_name") + " updated.");
    }

    @Endpoint(roles = "tenant")
    @PostMapping("/api/applications/{id}/withdraw/")
    public Map<String, Object> withdraw(@PathVariable String id, @CurrentUser Row user) {
        Row a = ownApplication(id, user);
        int changes = db.run("UPDATE applications SET status = 'withdrawn', updated_at = ? WHERE id = ? AND status = 'pending'",
            Fmt.nowIso(), a.id());
        if (changes == 0) throw ApiException.fail("Only pending applications can be withdrawn.");
        return Map.of("message", "Application for " + a.str("unit_name") + " withdrawn.");
    }

    // ------------------------------------------------------- owner and manager

    /** A property the signed-in owner owns (for changes). */
    private Row ownProperty(String id, Row user) {
        requireOwner(user);
        Row prop = db.get("SELECT * FROM properties WHERE id = ? AND owner_id = ?", Ids.parse(id), user.id());
        if (prop == null) throw ApiException.notFound();
        return prop;
    }

    /** A property the signed-in owner owns or manager manages (for viewing). */
    private Row runProperty(String id, Row user) {
        Row prop = db.get("SELECT p.*, " + MANAGER_COLUMNS + " FROM properties p " + MANAGER_JOIN + " WHERE p.id = ? AND " + runs("p"),
            Ids.parse(id), user.id(), user.id());
        if (prop == null) throw ApiException.notFound();
        return prop;
    }

    @Endpoint(roles = {"owner", "manager"})
    @GetMapping("/api/owner/properties/")
    public Map<String, Object> ownerProperties(@CurrentUser Row user) {
        List<Row> properties = db.all("""
            SELECT p.*, %s, %s,
              (SELECT COUNT(*) FROM units u WHERE u.property_id = p.id) AS unit_count,
              (SELECT COUNT(*) FROM units u WHERE u.property_id = p.id AND u.status = 'vacant') AS vacant_count,
              (SELECT COUNT(*) FROM applications a JOIN units u ON u.id = a.unit_id
                WHERE u.property_id = p.id AND a.status = 'pending') AS pending_count
            FROM properties p %s WHERE %s ORDER BY p.name, p.id""".formatted(MANAGER_COLUMNS, COVER_PHOTO, MANAGER_JOIN, runs("p")),
            user.id(), user.id());
        return Map.of("properties", properties.stream().map(Properties::propertyJson).toList());
    }

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/properties/")
    public ResponseEntity<Map<String, Object>> createProperty(@CurrentUser Row user, RequestData body) {
        requireOwner(user);
        Map<String, Object> v = cleanProperty(body, user.id(), 0);
        long newId;
        try {
            newId = db.insert("""
                INSERT INTO properties (owner_id, name, property_type, address, city, description, amenities, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", user.id(), v.get("name"), v.get("property_type"), v.get("address"),
                v.get("city"), v.get("description"), v.get("amenities"), Fmt.nowIso());
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw duplicateProperty();
            throw error;
        }
        Row prop = db.get("SELECT * FROM properties WHERE id = ?", newId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("property", Properties.propertyJson(prop));
        result.put("message", prop.str("name") + " added. Now add its units so tenants can apply.");
        return created(result);
    }

    @Endpoint(roles = {"owner", "manager"})
    @GetMapping("/api/owner/properties/{id}/")
    public Map<String, Object> ownerProperty(@PathVariable String id, @CurrentUser Row user) {
        Row prop = runProperty(id, user);
        List<Row> units = db.all("""
            SELECT u.*, (SELECT COUNT(*) FROM applications a WHERE a.unit_id = u.id AND a.status = 'pending') AS pending_count
            FROM units u WHERE u.property_id = ? ORDER BY u.name, u.id""", prop.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("property", Properties.propertyJson(prop));
        result.put("photos", photos(prop.id()));
        result.put("units", units.stream().map(Properties::unitJson).toList());
        result.put("can_edit", "owner".equals(user.str("role")));
        return result;
    }

    @Endpoint(roles = {"owner", "manager"})
    @PutMapping("/api/owner/properties/{id}/")
    public Map<String, Object> updateProperty(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row prop = ownProperty(id, user);
        Map<String, Object> v = cleanProperty(body, user.id(), prop.id());
        try {
            db.run("""
                UPDATE properties SET name = ?, property_type = ?, address = ?, city = ?, description = ?, amenities = ?
                WHERE id = ?""", v.get("name"), v.get("property_type"), v.get("address"), v.get("city"), v.get("description"),
                v.get("amenities"), prop.id());
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw duplicateProperty();
            throw error;
        }
        Row updated = db.get("SELECT * FROM properties WHERE id = ?", prop.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("property", Properties.propertyJson(updated));
        result.put("message", updated.str("name") + " updated.");
        return result;
    }

    /**
     * Like Django's on_delete=PROTECT: a property with tenancy records (leases, payments) can't be
     * deleted, since that would erase them. Pending or rejected applications are removed with it.
     */
    @Endpoint(roles = {"owner", "manager"})
    @DeleteMapping("/api/owner/properties/{id}/")
    public Map<String, Object> deleteProperty(@PathVariable String id, @CurrentUser Row user) {
        Row prop = ownProperty(id, user);
        List<String> photoPaths = db.tx(() -> {
            if (hasTenancyRecords("u.property_id = ?", prop.id())) throw ApiException.fail(protectedMessage(prop.str("name")));
            List<String> paths = db.all(PHOTOS_SELECT, prop.id()).stream().map(p -> p.str("path")).toList();
            db.run("DELETE FROM properties WHERE id = ?", prop.id());
            return paths;
        });
        photoPaths.forEach(media::remove);
        return Map.of("message", prop.str("name") + " deleted.");
    }

    // ------------------------------------------------------------------ photos

    /**
     * The owner adds one photo per request (the page sends several one after another).
     * The first photo becomes the cover; later ones go to the end.
     */
    @Endpoint(roles = "owner", uploads = true)
    @PostMapping("/api/owner/properties/{id}/photos/")
    public ResponseEntity<Map<String, Object>> addPhoto(@PathVariable String id, @CurrentUser Row user, RequestData body)
            throws IOException {
        Row prop = ownProperty(id, user);
        Form form = body.form();
        UploadedFile file = form.file("photo");
        if (file == null) form.error("photo", "Choose a photo to upload.");
        else if (ImageType.of(file) == null) form.error("photo", ImageType.INVALID_IMAGE);
        else if (file.size() > Properties.MAX_PHOTO_BYTES) form.error("photo", "Each photo must be 5 MB or smaller.");
        form.check();
        String full = "A property can have up to " + Properties.MAX_PHOTOS + " photos. Remove one to add another.";
        if (db.get("SELECT COUNT(*) AS n FROM property_photos WHERE property_id = ?", prop.id()).num("n") >= Properties.MAX_PHOTOS) {
            throw ApiException.formErrors(Map.of("photo", List.of(full)));
        }
        String path = media.save("property_photos", file);
        try {
            db.tx(() -> {
                // Locking the property makes two uploads at once count one after the other.
                db.get("SELECT id FROM properties WHERE id = ? FOR UPDATE", prop.id());
                Row taken = db.get("SELECT COUNT(*) AS n, COALESCE(MAX(sort_order), -1) AS last FROM property_photos WHERE property_id = ?",
                    prop.id());
                if (taken.num("n") >= Properties.MAX_PHOTOS) throw ApiException.formErrors(Map.of("photo", List.of(full)));
                db.insert("INSERT INTO property_photos (property_id, path, sort_order, created_at) VALUES (?, ?, ?, ?)",
                    prop.id(), path, taken.num("last") + 1, Fmt.nowIso());
            });
        } catch (RuntimeException error) {
            media.remove(path);
            throw error;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("photos", photos(prop.id()));
        result.put("message", "Photo added to " + prop.str("name") + ".");
        return created(result);
    }

    private Row ownPhoto(String id, Row user) {
        Row photo = db.get("""
            SELECT ph.*, p.name AS property_name FROM property_photos ph JOIN properties p ON p.id = ph.property_id
            WHERE ph.id = ? AND p.owner_id = ?""", Ids.parse(id), user.id());
        if (photo == null) throw ApiException.notFound();
        return photo;
    }

    /** Make a photo the cover: it moves before all the others. */
    @Endpoint(roles = "owner")
    @PostMapping("/api/owner/photos/{id}/cover/")
    public Map<String, Object> makeCover(@PathVariable String id, @CurrentUser Row user) {
        Row photo = ownPhoto(id, user);
        long propertyId = photo.num("property_id");
        db.run("""
            UPDATE property_photos SET sort_order = (SELECT MIN(sort_order) - 1 FROM property_photos WHERE property_id = ?)
            WHERE id = ?""", propertyId, photo.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("photos", photos(propertyId));
        result.put("message", "Cover photo of " + photo.str("property_name") + " changed.");
        return result;
    }

    @Endpoint(roles = "owner")
    @DeleteMapping("/api/owner/photos/{id}/")
    public Map<String, Object> deletePhoto(@PathVariable String id, @CurrentUser Row user) {
        Row photo = ownPhoto(id, user);
        db.run("DELETE FROM property_photos WHERE id = ?", photo.id());
        media.remove(photo.str("path"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("photos", photos(photo.num("property_id")));
        result.put("message", "Photo removed from " + photo.str("property_name") + ".");
        return result;
    }

    /** The owner picks a Property Manager for a property (or none). */
    @Endpoint(roles = "owner")
    @PutMapping("/api/owner/properties/{id}/manager/")
    public Map<String, Object> setManager(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row prop = ownProperty(id, user);
        Form form = body.form();
        String choice = form.optionalText("manager", null);
        Row manager = null;
        if (!choice.isEmpty()) {
            if (choice.matches("\\d{1,15}")) {
                manager = db.get("SELECT * FROM users WHERE id = ? AND role = 'manager' AND is_active = 1", Long.parseLong(choice));
            }
            if (manager == null) form.error("manager", INVALID_CHOICE);
        }
        form.check();
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager != null ? manager.id() : null, prop.id());
        return Map.of("message", manager != null
            ? Users.displayName(manager) + " now manages " + prop.str("name") + "."
            : prop.str("name") + " no longer has a manager.");
    }

    /** Active Property Managers an owner can assign. */
    @Endpoint(roles = "owner")
    @GetMapping("/api/owner/managers/")
    public Map<String, Object> managers() {
        List<Row> managers = db.all("SELECT * FROM users WHERE role = 'manager' AND is_active = 1 ORDER BY first_name, last_name, username");
        return Map.of("managers", managers.stream().map(m -> Users.userBrief(m, true)).toList());
    }

    @Endpoint(roles = "owner")
    @PostMapping("/api/owner/properties/{id}/units/")
    public ResponseEntity<Map<String, Object>> createUnit(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row prop = ownProperty(id, user);
        Map<String, Object> v = cleanUnit(body, prop.id(), null);
        long unitId;
        try {
            unitId = db.insert("""
                INSERT INTO units (property_id, name, bedrooms, bathrooms, floor_area, monthly_rent, status, listing_type,
                  contract_price, term_years, interest_rate_bp, reservation_fee, payment_interval_months)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", prop.id(), v.get("name"), v.get("bedrooms"), v.get("bathrooms"),
                v.get("floor_area"), v.get("monthly_rent"), v.get("status"), v.get("listing_type"), v.get("contract_price"),
                v.get("term_years"), v.get("interest_rate_bp"), v.get("reservation_fee"), v.get("payment_interval_months"));
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw duplicateUnit();
            throw error;
        }
        Row unit = db.get("SELECT * FROM units WHERE id = ?", unitId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unit", Properties.unitJson(unit));
        result.put("message", unit.str("name") + " added to " + prop.str("name") + ".");
        return created(result);
    }

    private Row ownUnit(String id, Row user) {
        Row unit = db.get("""
            SELECT u.*, p.name AS property_name FROM units u JOIN properties p ON p.id = u.property_id
            WHERE u.id = ? AND p.owner_id = ?""", Ids.parse(id), user.id());
        if (unit == null) throw ApiException.notFound();
        return unit;
    }

    @Endpoint(roles = "owner")
    @GetMapping("/api/owner/units/{id}/")
    public Map<String, Object> unit(@PathVariable String id, @CurrentUser Row user) {
        Row unit = ownUnit(id, user);
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("id", unit.get("property_id"));
        property.put("name", unit.get("property_name"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unit", Properties.unitJson(unit));
        result.put("property", property);
        return result;
    }

    @Endpoint(roles = "owner")
    @PutMapping("/api/owner/units/{id}/")
    public Map<String, Object> updateUnit(@PathVariable String id, @CurrentUser Row user, RequestData body) {
        Row unit = ownUnit(id, user);
        Map<String, Object> v = cleanUnit(body, unit.num("property_id"), unit);
        try {
            db.run("""
                UPDATE units SET name = ?, bedrooms = ?, bathrooms = ?, floor_area = ?, monthly_rent = ?, status = ?,
                  listing_type = ?, contract_price = ?, term_years = ?, interest_rate_bp = ?, reservation_fee = ?,
                  payment_interval_months = ?
                WHERE id = ?""", v.get("name"), v.get("bedrooms"), v.get("bathrooms"), v.get("floor_area"), v.get("monthly_rent"),
                v.get("status"), v.get("listing_type"), v.get("contract_price"), v.get("term_years"), v.get("interest_rate_bp"),
                v.get("reservation_fee"), v.get("payment_interval_months"), unit.id());
        } catch (RuntimeException error) {
            if (Db.isUniqueViolation(error)) throw duplicateUnit();
            throw error;
        }
        Row updated = db.get("SELECT * FROM units WHERE id = ?", unit.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unit", Properties.unitJson(updated));
        result.put("message", updated.str("name") + " updated.");
        return result;
    }

    @Endpoint(roles = "owner")
    @DeleteMapping("/api/owner/units/{id}/")
    public Map<String, Object> deleteUnit(@PathVariable String id, @CurrentUser Row user) {
        Row unit = ownUnit(id, user);
        db.tx(() -> {
            if (hasTenancyRecords("u.id = ?", unit.id())) throw ApiException.fail(protectedMessage(unit.str("name")));
            db.run("DELETE FROM units WHERE id = ?", unit.id());
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("message", unit.str("name") + " deleted.");
        result.put("property_id", unit.get("property_id"));
        return result;
    }

    @Endpoint(roles = {"owner", "manager"})
    @GetMapping("/api/owner/applications/")
    public Map<String, Object> ownerApplications(@CurrentUser Row user, HttpServletRequest req) {
        String status = Query.get(req, "status");
        ApplicationList list = applicationList(runs("p"), new Object[] {user.id(), user.id()}, status == null ? "pending" : status, false);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", list.status());
        result.put("status_tabs", list.tabs());
        result.put("applications", list.rows().stream().map(a -> Properties.applicationJson(a, true)).toList());
        return result;
    }

    @Endpoint(roles = {"owner", "manager"})
    @PostMapping("/api/owner/applications/{id}/{decision}/")
    public Map<String, Object> decide(@PathVariable String id, @PathVariable String decision, @CurrentUser Row user) {
        if (!decision.equals("approve") && !decision.equals("reject")) throw ApiException.notFound();
        long applicationId = Ids.parse(id);
        return db.tx(() -> {
            Row a = db.get(APPLICATION_SELECT + " WHERE a.id = ? AND " + runs("p"), applicationId, user.id(), user.id());
            if (a == null) throw ApiException.notFound();
            String tenantName = Users.displayName(Properties.tenantOf(a));
            String notPending = "Only pending applications can be approved or rejected.";
            if (!"pending".equals(a.str("status"))) throw ApiException.fail(notPending);
            String now = Fmt.nowIso();
            String where = a.str("property_name") + " " + a.str("unit_name");

            if (decision.equals("reject")) {
                int changes = db.run("UPDATE applications SET status = 'rejected', updated_at = ? WHERE id = ? AND status = 'pending'",
                    now, a.id());
                if (changes == 0) throw ApiException.fail(notPending);
                notifications.notify(a.lng("tenant_id"), "application", "Your application for " + where + " was not approved.",
                    "/applications");
                return Map.<String, Object>of("message", tenantName + "'s application for " + a.str("unit_name") + " rejected.");
            }

            // Each update only applies if the row is still in the expected state, so two approvals
            // at the same moment can't both succeed.
            int occupied = db.run("UPDATE units SET status = 'occupied' WHERE id = ? AND status = 'vacant'", a.num("unit_id"));
            if (occupied == 0) {
                throw ApiException.fail(a.str("unit_name") + " is already occupied. Mark it vacant first, or reject this application.");
            }
            int approved = db.run("UPDATE applications SET status = 'approved', approved_at = ?, updated_at = ? WHERE id = ? AND status = 'pending'",
                now, now, a.id());
            if (approved == 0) throw ApiException.fail(notPending);
            // The approval creates the lease from the unit's current terms (rent: 12 months; rent-to-own: the contract term).
            Row unitRow = db.get("SELECT * FROM units WHERE id = ?", a.num("unit_id"));
            leases.createLease(Users.person("id", a.id(), "approved_at", now, "preferred_move_in", a.get("preferred_move_in")), unitRow);
            notifications.notify(a.lng("tenant_id"), "application", "Your application for " + where
                + " was approved! Your lease and rent are on the Rent & Payments page.", "/payments");
            // The unit is taken now, so every other pending application for it is rejected.
            List<Long> others = db.all("SELECT tenant_id FROM applications WHERE unit_id = ? AND status = 'pending' AND id <> ?",
                a.num("unit_id"), a.id()).stream().map(o -> o.lng("tenant_id")).toList();
            notifications.notify(others, "application", "Your application for " + where
                + " was not approved: the unit has been rented.", "/applications");
            int rejected = db.run("UPDATE applications SET status = 'rejected', updated_at = ? WHERE unit_id = ? AND status = 'pending' AND id <> ?",
                now, a.num("unit_id"), a.id());
            String note = rejected != 0
                ? " " + rejected + " other pending application" + (rejected != 1 ? "s were" : " was") + " rejected."
                : "";
            return Map.<String, Object>of("message", tenantName + " approved for " + a.str("unit_name")
                + ". The unit is now marked occupied." + note);
        });
    }
}
