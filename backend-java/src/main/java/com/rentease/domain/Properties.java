package com.rentease.domain;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.rentease.db.Row;
import com.rentease.media.ImageType;
import com.rentease.util.Fmt;

/** Properties, units and applications: shared rules and the JSON shapes the React app reads. */
public final class Properties {
    private Properties() {}

    public static final List<String[]> PROPERTY_TYPES = List.of(
        new String[] {"apartment", "Apartment"},
        new String[] {"house", "House"},
        new String[] {"townhouse", "Townhouse"},
        new String[] {"studio", "Studio"},
        new String[] {"condo", "Condominium"},
        new String[] {"boarding", "Boarding House"});
    private static final Map<String, String> TYPE_LABEL = Users.labels(PROPERTY_TYPES);

    public static final List<String[]> UNIT_STATUSES = List.of(new String[] {"vacant", "Vacant"}, new String[] {"occupied", "Occupied"});

    public static final List<String[]> LISTING_TYPES = List.of(new String[] {"rent", "For rent"}, new String[] {"rent_to_own", "Rent-to-own"});
    private static final Map<String, String> LISTING_LABEL = Users.labels(LISTING_TYPES);

    public static final List<String[]> APPLICATION_STATUSES = List.of(
        new String[] {"pending", "Pending"},
        new String[] {"approved", "Approved"},
        new String[] {"rejected", "Rejected"},
        new String[] {"withdrawn", "Withdrawn"});
    public static final Map<String, String> STATUS_LABEL = Users.labels(APPLICATION_STATUSES);

    /** SQL: the signed-in user owns or manages property `alias` (params: user id twice). */
    public static String runs(String alias) {
        return "(" + alias + ".owner_id = ? OR " + alias + ".manager_id = ?)";
    }

    /** Photos per property, and the largest photo accepted. */
    public static final int MAX_PHOTOS = 10;
    public static final long MAX_PHOTO_BYTES = 5L * 1024 * 1024;

    /** SQL column: the cover photo (first by sort order) of property `p`, as cover_photo. */
    public static final String COVER_PHOTO = "(SELECT ph.path FROM property_photos ph WHERE ph.property_id = p.id"
        + " ORDER BY ph.sort_order, ph.id LIMIT 1) AS cover_photo";

    public static final String PHOTOS_SELECT = "SELECT * FROM property_photos WHERE property_id = ? ORDER BY sort_order, id";

    public static Map<String, Object> photoJson(Row photo) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", photo.get("id"));
        data.put("url", ImageType.fileUrl(photo.str("path")));
        return data;
    }

    public static final String MANAGER_JOIN = "LEFT JOIN users m ON m.id = p.manager_id";
    public static final String MANAGER_COLUMNS = """
        m.username AS m_username, m.first_name AS m_first_name, m.last_name AS m_last_name,
          m.email AS m_email, m.phone AS m_phone, m.profile_photo AS m_profile_photo""";

    /** "Monthly", "Every 2 months", ... */
    public static String intervalLabel(Integer months) {
        return Leases.intervalLabel(months);
    }

    /** 500 basis points -> "5.00" (percent per year). */
    public static String percent(Long bp) {
        return bp == null ? null : Fmt.money(bp);
    }

    public static Map<String, Object> propertyJson(Row p) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", p.get("id"));
        data.put("name", p.get("name"));
        data.put("property_type", p.get("property_type"));
        data.put("type_display", TYPE_LABEL.get(p.str("property_type")));
        data.put("address", p.get("address"));
        data.put("city", p.get("city"));
        data.put("description", p.get("description"));
        data.put("amenities", p.get("amenities"));
        data.put("amenity_list", Arrays.stream(p.text("amenities").split(",")).map(String::strip).filter(a -> !a.isEmpty()).toList());
        for (String extra : List.of("vacant_count", "unit_count", "pending_count")) {
            if (p.has(extra)) data.put(extra, p.num(extra));
        }
        if (p.has("min_rent")) data.put("min_rent", Fmt.money(p.lng("min_rent")));
        if (p.has("cover_photo")) data.put("cover", ImageType.fileUrl(p.str("cover_photo")));
        // The assigned Property Manager, when the query joined it in.
        if (p.has("m_username")) {
            data.put("manager", p.get("manager_id") != null
                ? Users.userBrief(Users.person("id", p.get("manager_id"), "username", p.get("m_username"),
                    "first_name", p.get("m_first_name"), "last_name", p.get("m_last_name"), "email", p.get("m_email"),
                    "phone", p.get("m_phone"), "profile_photo", p.get("m_profile_photo")), true)
                : null);
        }
        return data;
    }

    public static Map<String, Object> unitJson(Row u) {
        Map<String, Object> data = new LinkedHashMap<>();
        String listing = u.str("listing_type") == null || u.str("listing_type").isEmpty() ? "rent" : u.str("listing_type");
        Integer interval = u.integer("payment_interval_months");
        data.put("id", u.get("id"));
        data.put("name", u.get("name"));
        data.put("bedrooms", u.get("bedrooms"));
        data.put("bathrooms", u.get("bathrooms"));
        data.put("floor_area", u.get("floor_area"));
        data.put("monthly_rent", Fmt.money(u.lng("monthly_rent")));
        data.put("status", u.get("status"));
        data.put("is_vacant", "vacant".equals(u.str("status")));
        data.put("listing_type", listing);
        data.put("listing_display", LISTING_LABEL.get(listing));
        data.put("payment_interval_months", interval == null || interval == 0 ? 1 : interval);
        data.put("payment_terms", intervalLabel(interval));
        if ("rent_to_own".equals(u.str("listing_type"))) {
            data.put("contract_price", Fmt.money(u.lng("contract_price")));
            data.put("term_years", u.get("term_years"));
            data.put("interest_rate", percent(u.lng("interest_rate_bp")));
            data.put("reservation_fee", Fmt.money(u.lng("reservation_fee")));
        }
        if (u.has("pending_count")) data.put("pending_count", u.num("pending_count"));
        return data;
    }

    public static final String APPLICATION_SELECT = """
        SELECT a.*, u.name AS unit_name, u.monthly_rent AS unit_rent, u.status AS unit_status, u.property_id,
          p.name AS property_name, p.address AS property_address, p.city AS property_city, p.owner_id,
          t.username AS t_username, t.first_name AS t_first_name, t.last_name AS t_last_name,
          t.email AS t_email, t.phone AS t_phone, t.profile_photo AS t_profile_photo
        FROM applications a
        JOIN units u ON u.id = a.unit_id
        JOIN properties p ON p.id = u.property_id
        JOIN users t ON t.id = a.tenant_id""";

    public static Row tenantOf(Row a) {
        return Users.person("id", a.get("tenant_id"), "username", a.get("t_username"), "first_name", a.get("t_first_name"),
            "last_name", a.get("t_last_name"), "email", a.get("t_email"), "phone", a.get("t_phone"),
            "profile_photo", a.get("t_profile_photo"));
    }

    public static Map<String, Object> applicationJson(Row a, boolean forOwner) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("id", a.get("id"));
        data.put("status", a.get("status"));
        data.put("status_display", STATUS_LABEL.get(a.str("status")));
        data.put("message", a.get("message"));
        data.put("preferred_move_in", Fmt.iso(a.str("preferred_move_in")));
        data.put("created_at", Fmt.iso(a.str("created_at")));
        data.put("can_withdraw", "pending".equals(a.str("status")));
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("id", a.get("property_id"));
        property.put("name", a.get("property_name"));
        property.put("address", a.get("property_address"));
        property.put("city", a.get("property_city"));
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("id", a.get("unit_id"));
        unit.put("name", a.get("unit_name"));
        unit.put("monthly_rent", Fmt.money(a.lng("unit_rent")));
        unit.put("is_vacant", "vacant".equals(a.str("unit_status")));
        unit.put("property", property);
        data.put("unit", unit);
        if (forOwner) data.put("tenant", Users.userBrief(tenantOf(a), true));
        return data;
    }
}
