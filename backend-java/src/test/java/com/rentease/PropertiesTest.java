package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.support.ApiTest;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Port of backend/test/properties.test.js. */
class PropertiesTest extends ApiTest {
    Row owner;
    Row tenant;
    Row apt;
    Row vacant;
    Row occupied;
    Row studio;
    Row studioUnit;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        tenant = makeUser("tenant", "tenant");
        apt = makeProperty(owner, "Lahug Apartments", "property_type", "apartment", "address", "Salinas Dr", "amenities", "Wi-Fi, Parking");
        vacant = makeUnit(apt, "101", 8500);
        occupied = makeUnit(apt, "102", 9000, "occupied");
        studio = makeProperty(owner, "Mabolo Studios", "property_type", "studio", "address", "MJ Cuenco");
        studioUnit = makeUnit(studio, "3A", 15000);
        Row full = makeProperty(owner, "Full House", "property_type", "house", "address", "Banilad");
        makeUnit(full, "Main", 20000, "occupied");
        client.login(tenant);
    }

    // ------------------------------------------------------------ tenant access

    @Test
    @DisplayName("tenant access: is tenant only")
    void tenantOnly() {
        List<String> urls = List.of("/browse/", "/browse/" + apt.id() + "/", "/applications/");
        client.login(owner);
        for (String url : urls) assertThat(client.get(url).status()).as(url).isEqualTo(403);
        client.logout();
        for (String url : urls) assertThat(client.get(url).status()).as(url).isEqualTo(401);
    }

    // ------------------------------------------------------------------ browse

    Set<String> names(String... query) {
        Map<String, String> q = new java.util.LinkedHashMap<>();
        for (int i = 0; i + 1 < query.length; i += 2) q.put(query[i], query[i + 1]);
        Response response = client.get("/browse/", q);
        assertThat(response.status()).isEqualTo(200);
        return new HashSet<>(pluck(response, "properties", "name"));
    }

    @Test
    @DisplayName("browse: lists every property with units, vacant ones first and fully occupied ones marked")
    void browseLists() {
        Response r = client.get("/browse/");
        assertThat(r.at("properties").valueStream()
            .map(p -> List.of(p.path("name").asString(), p.path("vacant_count").asLong(), p.path("unit_count").asLong())).toList())
            .containsExactly(List.of("Lahug Apartments", 1L, 2L), List.of("Mabolo Studios", 1L, 1L), List.of("Full House", 0L, 1L));
        // A property with no units at all isn't listed.
        makeProperty(owner, "Empty Lot", "address", "Talamban");
        assertThat(names()).doesNotContain("Empty Lot");
    }

    @Test
    @DisplayName("browse: can show only properties with a vacant unit")
    void browseAvailableOnly() {
        assertThat(names("available", "1")).containsExactlyInAnyOrder("Lahug Apartments", "Mabolo Studios");
        assertThat(names("available", "1", "type", "house")).isEmpty();
    }

    @Test
    @DisplayName("browse: searches and filters by type and maximum rent")
    void browseFilters() {
        assertThat(names("q", "mabolo")).containsExactly("Mabolo Studios");
        assertThat(names("q", "SALINAS")).containsExactly("Lahug Apartments");
        assertThat(names("q", "100%")).isEmpty();
        assertThat(names("type", "apartment")).containsExactly("Lahug Apartments");
        assertThat(names("max_rent", "10000")).containsExactly("Lahug Apartments");
        assertThat(names("max_rent", "20000")).containsExactlyInAnyOrder("Lahug Apartments", "Mabolo Studios", "Full House");
        assertThat(names("max_rent", "1000")).isEmpty();
    }

    @Test
    @DisplayName("browse: ignores an invalid maximum rent")
    void browseInvalidFilter() {
        assertThat(names("max_rent", "abc")).containsExactlyInAnyOrder("Lahug Apartments", "Mabolo Studios", "Full House");
        assertThat(client.get("/browse/", Map.of("max_rent", "abc")).bool("invalid_filter")).isTrue();
    }

    @Test
    @DisplayName("browse: shows the vacant count and starting rent")
    void browseCounts() {
        Response r = client.get("/browse/");
        assertThat(r.num("properties.0.vacant_count")).isEqualTo(1);
        assertThat(r.str("properties.0.min_rent")).isEqualTo("8500.00");
        assertThat(r.list("properties.0.amenity_list")).containsExactly("Wi-Fi", "Parking");
        // Starting rent counts only vacant units (102 at 9,000 is occupied); with none vacant, the cheapest unit.
        makeUnit(apt, "103", 5000, "occupied");
        Response again = client.get("/browse/");
        assertThat(minRent(again, "Lahug Apartments")).isEqualTo("8500.00");
        assertThat(minRent(again, "Full House")).isEqualTo("20000.00");
    }

    static String minRent(Response r, String name) {
        return r.at("properties").valueStream().filter(p -> p.path("name").asString().equals(name)).findFirst()
            .orElseThrow().path("min_rent").asString();
    }

    @Test
    @DisplayName("browse: opens a fully occupied property, but nothing can be applied for")
    void browseFullProperty() {
        long fullId = client.get("/browse/").at("properties").valueStream()
            .filter(p -> p.path("name").asString().equals("Full House")).findFirst().orElseThrow().path("id").asLong();
        Response r = client.get("/browse/" + fullId + "/");
        assertThat(r.bool("can_apply")).isFalse();
        assertThat(pluck(r, "units", "is_vacant")).containsExactly("false");
    }

    // ------------------------------------------------------------------- apply

    Response apply(Row unit, Object... extra) {
        Map<String, Object> body = map("unit", unit.id(), "message", "Hi");
        body.putAll(map(extra));
        return client.post("/browse/" + apt.id() + "/apply/", body);
    }

    @Test
    @DisplayName("apply: lists the units on the detail page")
    void applyDetail() {
        Response r = client.get("/browse/" + apt.id() + "/");
        assertThat(pluck(r, "units", "name")).containsExactly("101", "102");
        assertThat(r.bool("can_apply")).isTrue();
    }

    @Test
    @DisplayName("apply: applies for a vacant unit")
    void applyVacant() {
        Response response = apply(vacant);
        assertThat(response.status()).isEqualTo(201);
        assertThat(response.str("message")).contains("submitted");
        Row app = db.get("SELECT * FROM applications");
        assertThat(List.of(app.num("tenant_id"), app.num("unit_id"))).containsExactly(tenant.id(), vacant.id());
        assertThat(app.str("status")).isEqualTo("pending");
        assertThat(response.num("id")).isEqualTo(app.id());
        Response detail = client.get("/browse/" + apt.id() + "/");
        assertThat(detail.at("pending_unit_ids").valueStream().map(n -> n.asLong()).toList()).containsExactly(vacant.id());
    }

    @Test
    @DisplayName("apply: can't apply for an occupied unit")
    void applyOccupied() {
        assertThat(apply(occupied).status()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) AS n FROM applications")).isZero();
    }

    @Test
    @DisplayName("apply: can't apply twice while pending")
    void applyTwice() {
        apply(vacant);
        Response response = apply(vacant);
        assertThat(response.list("errors.non_field_errors").get(0)).contains("already have a pending application");
        assertThat(count("SELECT COUNT(*) AS n FROM applications")).isEqualTo(1);
    }

    @Test
    @DisplayName("apply: needs a unit of this property")
    void applyOtherProperty() {
        apply(studioUnit);
        assertThat(count("SELECT COUNT(*) AS n FROM applications")).isZero();
        Response missing = client.post("/browse/" + apt.id() + "/apply/", Map.of("message", "Hi"));
        assertThat(missing.list("errors.unit")).containsExactly("Please choose a vacant unit.");
    }

    @Test
    @DisplayName("apply: doesn't accept a move-in date in the past")
    void applyPastMoveIn() {
        Response response = apply(vacant, "preferred_move_in", Fmt.addDays(Fmt.today(), -1));
        assertThat(response.list("errors.preferred_move_in").get(0)).contains("cannot be in the past");
        assertThat(count("SELECT COUNT(*) AS n FROM applications")).isZero();
    }

    // --------------------------------------------------------- my applications

    Row mine;
    Row theirs;

    void twoApplications() {
        mine = makeApplication(tenant, vacant);
        theirs = makeApplication(makeUser("other", "tenant"), vacant, "message", "SECRET-NOTE");
    }

    @Test
    @DisplayName("my applications: lists only your own applications")
    void myApplicationsOnly() {
        twoApplications();
        Response response = client.get("/applications/");
        assertThat(ids(response, "applications")).containsExactly(mine.id());
        assertThat(response.text()).doesNotContain("SECRET-NOTE");
    }

    @Test
    @DisplayName("my applications: filters by status and counts each tab")
    void myApplicationsTabs() {
        twoApplications();
        Response r = client.get("/applications/", Map.of("status", "approved"));
        assertThat(r.size("applications")).isZero();
        Map<String, Long> counts = new java.util.HashMap<>();
        r.at("status_tabs").valueStream().forEach(t -> counts.put(t.path("value").asString(), t.path("count").asLong()));
        assertThat(List.of(counts.get(""), counts.get("pending"), counts.get("approved"))).containsExactly(1L, 1L, 0L);
    }

    @Test
    @DisplayName("my applications: withdraws your own pending application")
    void withdraw() {
        twoApplications();
        assertThat(client.post("/applications/" + mine.id() + "/withdraw/").str("message")).contains("withdrawn");
        assertThat(reload("applications", mine).str("status")).isEqualTo("withdrawn");
    }

    @Test
    @DisplayName("my applications: can't withdraw someone else's")
    void withdrawOthers() {
        twoApplications();
        assertThat(client.post("/applications/" + theirs.id() + "/withdraw/").status()).isEqualTo(404);
        assertThat(reload("applications", theirs).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("my applications: withdraw needs POST")
    void withdrawNeedsPost() {
        twoApplications();
        assertThat(client.get("/applications/" + mine.id() + "/withdraw/").status()).isEqualTo(405);
    }

    // -------------------------------------------------------- edit application

    @Test
    @DisplayName("edit application: edits your own pending application")
    void editOwn() {
        twoApplications();
        String moveIn = Fmt.addDays(Fmt.today(), 14);
        Response response = client.put("/applications/" + mine.id() + "/", Map.of("preferred_move_in", moveIn, "message", "Updated note"));
        assertThat(response.str("message")).contains("updated");
        Row fresh = reload("applications", mine);
        assertThat(List.of(fresh.str("preferred_move_in"), fresh.str("message"))).containsExactly(moveIn, "Updated note");
    }

    @Test
    @DisplayName("edit application: rejects a past move-in date")
    void editPastMoveIn() {
        twoApplications();
        Response response = client.put("/applications/" + mine.id() + "/",
            Map.of("preferred_move_in", Fmt.addDays(Fmt.today(), -1), "message", "x"));
        assertThat(response.list("errors.preferred_move_in").get(0)).contains("cannot be in the past");
        assertThat(reload("applications", mine).str("preferred_move_in")).isNull();
    }

    @Test
    @DisplayName("edit application: can't see or edit someone else's")
    void editOthers() {
        twoApplications();
        assertThat(client.get("/applications/" + theirs.id() + "/").status()).isEqualTo(404);
        assertThat(client.put("/applications/" + theirs.id() + "/", Map.of("message", "hacked")).status()).isEqualTo(404);
        assertThat(reload("applications", theirs).str("message")).isEqualTo("SECRET-NOTE");
    }

    @Test
    @DisplayName("edit application: only edits pending applications")
    void editOnlyPending() {
        twoApplications();
        db.run("UPDATE applications SET status = 'rejected' WHERE id = ?", mine.id());
        Response response = client.put("/applications/" + mine.id() + "/", Map.of("message", "too late"));
        assertThat(response.str("message")).contains("Only pending applications can be edited");
        assertThat(reload("applications", mine).str("message")).isEmpty();
    }

    @Test
    @DisplayName("edit application: owners can't use the tenant endpoint")
    void editOwnerForbidden() {
        twoApplications();
        client.login(owner);
        assertThat(client.get("/applications/" + mine.id() + "/").status()).isEqualTo(403);
    }

    // ------------------------------------------------------------------- owner

    Row otherOwner;
    Row theirProperty;
    Row theirUnit;

    void asOwner() {
        otherOwner = makeUser("other", "owner");
        theirProperty = makeProperty(otherOwner, "Not Mine", "property_type", "house", "address", "Talamban");
        theirUnit = makeUnit(theirProperty, "A", 5000);
        client.login(owner);
    }

    static Map<String, Object> propertyData(Object... overrides) {
        Map<String, Object> d = map("name", "Banilad Homes", "property_type", "house", "address", "Gov. Cuenco",
            "city", "Cebu City", "description", "", "amenities", "");
        d.putAll(map(overrides));
        return d;
    }

    @Test
    @DisplayName("owner access: owner endpoints are owner only")
    void ownerOnly() {
        asOwner();
        client.login(tenant);
        for (String url : List.of("/owner/properties/", "/owner/applications/", "/owner/properties/" + apt.id() + "/")) {
            assertThat(client.get(url).status()).as(url).isEqualTo(403);
        }
    }

    @Test
    @DisplayName("owner access: lists only your own properties, with counts")
    void ownerListsOwn() {
        asOwner();
        Response r = client.get("/owner/properties/");
        assertThat(pluck(r, "properties", "name")).containsExactlyInAnyOrder("Lahug Apartments", "Mabolo Studios", "Full House");
        var lahug = r.at("properties").valueStream().filter(p -> p.path("name").asString().equals("Lahug Apartments")).findFirst().orElseThrow();
        assertThat(List.of(lahug.path("unit_count").asLong(), lahug.path("vacant_count").asLong())).containsExactly(2L, 1L);
    }

    @Test
    @DisplayName("owner access: can't touch another owner's property or unit")
    void ownerOthers() {
        asOwner();
        assertThat(client.get("/owner/properties/" + theirProperty.id() + "/").status()).isEqualTo(404);
        assertThat(client.put("/owner/properties/" + theirProperty.id() + "/", propertyData()).status()).isEqualTo(404);
        assertThat(client.post("/owner/properties/" + theirProperty.id() + "/units/", Map.of()).status()).isEqualTo(404);
        assertThat(client.get("/owner/units/" + theirUnit.id() + "/").status()).isEqualTo(404);
        assertThat(client.delete("/owner/properties/" + theirProperty.id() + "/").status()).isEqualTo(404);
        assertThat(client.delete("/owner/units/" + theirUnit.id() + "/").status()).isEqualTo(404);
        assertThat(reload("properties", theirProperty)).isNotNull();
        assertThat(reload("units", theirUnit)).isNotNull();
    }

    @Test
    @DisplayName("owner properties: creates a property owned by you")
    void createProperty() {
        asOwner();
        Response response = client.post("/owner/properties/", propertyData());
        assertThat(response.status()).isEqualTo(201);
        Row prop = db.get("SELECT * FROM properties WHERE name = 'Banilad Homes'");
        assertThat(prop.num("owner_id")).isEqualTo(owner.id());
        assertThat(response.num("property.id")).isEqualTo(prop.id());
    }

    @Test
    @DisplayName("owner properties: requires the fields")
    void createPropertyRequired() {
        asOwner();
        Response response = client.post("/owner/properties/", Map.of("name", ""));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.has("errors.name")).isTrue();
    }

    @Test
    @DisplayName("owner properties: edits and deletes a property")
    void editDeleteProperty() {
        asOwner();
        client.put("/owner/properties/" + studio.id() + "/", propertyData("name", "Mabolo Lofts", "property_type", "studio", "address", "MJ Cuenco"));
        assertThat(reload("properties", studio).str("name")).isEqualTo("Mabolo Lofts");
        client.delete("/owner/properties/" + studio.id() + "/");
        assertThat(reload("properties", studio)).isNull();
        assertThat(reload("units", studioUnit)).isNull(); // its units go too
    }

    @Test
    @DisplayName("owner properties: rejects a duplicate property")
    void duplicateProperty() {
        asOwner();
        Response response = client.post("/owner/properties/", propertyData(
            "name", " lahug apartments ", "property_type", "apartment", "address", "SALINAS DR", "city", "cebu city"));
        assertThat(response.status()).isEqualTo(400);
        assertThat(response.list("errors.non_field_errors")).contains("You already have a property with this name at this address.");
        assertThat(count("SELECT COUNT(*) AS n FROM properties WHERE owner_id = ? AND LOWER(name) = 'lahug apartments'", owner.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("owner properties: rejects editing into a duplicate")
    void editIntoDuplicate() {
        asOwner();
        Response response = client.put("/owner/properties/" + studio.id() + "/",
            propertyData("name", "Lahug Apartments", "property_type", "studio", "address", "Salinas Dr"));
        assertThat(response.status()).isEqualTo(400);
        assertThat(reload("properties", studio).str("name")).isEqualTo("Mabolo Studios");
    }

    @Test
    @DisplayName("owner properties: allows the same name at another address or for another owner")
    void sameNameElsewhere() {
        asOwner();
        client.post("/owner/properties/", propertyData("name", "Lahug Apartments", "address", "Gorordo Ave"));
        client.login(otherOwner);
        client.post("/owner/properties/", propertyData("name", "Lahug Apartments", "address", "Salinas Dr"));
        assertThat(count("SELECT COUNT(*) AS n FROM properties WHERE name = 'Lahug Apartments'")).isEqualTo(3);
    }

    @Test
    @DisplayName("owner properties: saving an unchanged property is not a duplicate")
    void unchangedNotDuplicate() {
        asOwner();
        Response response = client.put("/owner/properties/" + apt.id() + "/",
            propertyData("name", "Lahug Apartments", "property_type", "apartment", "address", "Salinas Dr", "description", "Updated"));
        assertThat(response.status()).isEqualTo(200);
    }

    static Map<String, Object> unitData(Object... overrides) {
        Map<String, Object> d = map("name", "201", "bedrooms", 1, "bathrooms", 1, "floor_area", 30, "monthly_rent", 9500, "status", "vacant");
        d.putAll(map(overrides));
        return d;
    }

    @Test
    @DisplayName("owner units: adds a unit")
    void addUnit() {
        asOwner();
        assertThat(client.post("/owner/properties/" + apt.id() + "/units/", unitData()).status()).isEqualTo(201);
        assertThat(count("SELECT COUNT(*) AS n FROM units WHERE property_id = ? AND name = '201' AND monthly_rent = 950000", apt.id()))
            .isEqualTo(1);
    }

    @Test
    @DisplayName("owner units: accepts centavos")
    void unitCentavos() {
        asOwner();
        Response response = client.post("/owner/properties/" + apt.id() + "/units/", unitData("monthly_rent", "9500.50"));
        assertThat(response.str("unit.monthly_rent")).isEqualTo("9500.50");
        Response bad = client.post("/owner/properties/" + apt.id() + "/units/", unitData("name", "202", "monthly_rent", "1.234"));
        assertThat(bad.list("errors.monthly_rent")).containsExactly("Ensure that there are no more than 2 decimal places.");
    }

    @Test
    @DisplayName("owner units: rejects a duplicate unit name")
    void duplicateUnit() {
        asOwner();
        assertThat(client.post("/owner/properties/" + apt.id() + "/units/", unitData("name", "101")).has("errors.name")).isTrue();
    }

    @Test
    @DisplayName("owner units: allows the same unit name in another property")
    void sameUnitNameElsewhere() {
        asOwner();
        client.post("/owner/properties/" + studio.id() + "/units/", unitData("name", "101"));
        assertThat(count("SELECT COUNT(*) AS n FROM units WHERE property_id = ? AND name = '101'", studio.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("owner units: needs a rent above zero")
    void unitRentAboveZero() {
        asOwner();
        assertThat(client.post("/owner/properties/" + apt.id() + "/units/", unitData("monthly_rent", 0)).has("errors.monthly_rent")).isTrue();
    }

    @Test
    @DisplayName("owner units: edits a unit keeping its name, then deletes it")
    void editDeleteUnit() {
        asOwner();
        client.put("/owner/units/" + vacant.id() + "/", unitData("name", "101", "status", "occupied"));
        assertThat(reload("units", vacant).str("status")).isEqualTo("occupied");
        client.delete("/owner/units/" + vacant.id() + "/");
        assertThat(reload("units", vacant)).isNull();
    }

    // ---------------------------------------------------- owner applications

    Row app1;
    Row app2;
    Row theirApp;

    void ownerApplications() {
        asOwner();
        app1 = makeApplication(tenant, vacant);
        app2 = makeApplication(makeUser("tenant2", "tenant"), vacant);
        theirApp = makeApplication(tenant, theirUnit);
    }

    Response decide(Row app, String decision) {
        return client.post("/owner/applications/" + app.id() + "/" + decision + "/");
    }

    @Test
    @DisplayName("owner applications: lists only applications for your own units")
    void ownerListsApplications() {
        ownerApplications();
        Response r = client.get("/owner/applications/");
        assertThat(r.str("status")).isEqualTo("pending");
        assertThat(ids(r, "applications")).containsExactlyInAnyOrder(app1.id(), app2.id());
        assertThat(r.has("applications.0.tenant.email")).isTrue(); // owners see tenant contact details
    }

    @Test
    @DisplayName("owner applications: approving occupies the unit and rejects the others")
    void approve() {
        ownerApplications();
        assertThat(decide(app1, "approve").str("message")).contains("1 other pending application was rejected");
        assertThat(List.of(reload("applications", app1).str("status"), reload("applications", app2).str("status"),
            reload("units", vacant).str("status"))).containsExactly("approved", "rejected", "occupied");
    }

    @Test
    @DisplayName("owner applications: rejects")
    void reject() {
        ownerApplications();
        decide(app1, "reject");
        assertThat(reload("applications", app1).str("status")).isEqualTo("rejected");
        assertThat(reload("units", vacant).str("status")).isEqualTo("vacant");
    }

    @Test
    @DisplayName("owner applications: can't approve for an occupied unit")
    void approveOccupied() {
        ownerApplications();
        db.run("UPDATE units SET status = 'occupied' WHERE id = ?", vacant.id());
        assertThat(decide(app1, "approve").status()).isEqualTo(400);
        assertThat(reload("applications", app1).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("owner applications: only decides pending applications")
    void decideOnlyPending() {
        ownerApplications();
        db.run("UPDATE applications SET status = 'withdrawn' WHERE id = ?", app1.id());
        decide(app1, "approve");
        assertThat(reload("applications", app1).str("status")).isEqualTo("withdrawn");
        assertThat(reload("units", vacant).str("status")).isEqualTo("vacant");
    }

    @Test
    @DisplayName("owner applications: can't decide another owner's application")
    void decideOthers() {
        ownerApplications();
        assertThat(decide(theirApp, "approve").status()).isEqualTo(404);
        assertThat(reload("applications", theirApp).str("status")).isEqualTo("pending");
    }

    @Test
    @DisplayName("owner applications: an unknown decision is a 404")
    void unknownDecision() {
        ownerApplications();
        assertThat(client.post("/owner/applications/" + app1.id() + "/delete/").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("owner applications: counts pending applications in the sidebar badge")
    void badge() {
        ownerApplications();
        assertThat(client.get("/badges/").num("pending_applications")).isEqualTo(2);
    }
}
