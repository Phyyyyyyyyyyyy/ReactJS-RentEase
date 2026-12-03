package com.rentease.domain;

import java.util.List;
import java.util.function.Consumer;

import org.springframework.stereotype.Component;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.util.Fmt;

/**
 * Demo data: one account per role, three sample properties with units, and one pending
 * application. Skips anything that already exists, so it is safe to run again. Used when the
 * server starts with SEED_DEMO_DATA=true.
 */
@Component
public class Seed {
    public static final String DEMO_PASSWORD = "RentEase@2026";

    private record DemoUser(String username, String email, String first, String last, String role, String phone) {}

    private static final List<DemoUser> DEMO_USERS = List.of(
        new DemoUser("admin", "admin@rentease.local", "System", "Administrator", "admin", "0917 000 0001"),
        new DemoUser("owner", "owner@rentease.local", "Maria", "Santos", "owner", "0917 000 0002"),
        new DemoUser("tenant", "tenant@rentease.local", "Juan", "Dela Cruz", "tenant", "0917 000 0003"),
        new DemoUser("manager", "manager@rentease.local", "Ana", "Reyes", "manager", "0917 000 0004"));

    private record DemoUnit(String name, int beds, int baths, int area, long rentPesos, String status) {}

    private record DemoProperty(String name, String type, String address, String city, String description, String amenities,
            boolean managed, List<DemoUnit> units) {}

    private static final String V = "vacant";
    private static final String O = "occupied";
    private static final List<DemoProperty> DEMO_PROPERTIES = List.of(
        new DemoProperty("Cebu City Residences", "apartment", "Salinas Drive, Lahug", "Cebu City",
            "Accessible apartment property near schools, offices, and public transportation.",
            "Wi-Fi Ready, Parking, CCTV",
            true, // the demo manager looks after this one
            List.of(new DemoUnit("Unit 101", 1, 1, 28, 8500, V), new DemoUnit("Unit 102", 1, 1, 28, 8500, O),
                new DemoUnit("Unit 201", 2, 1, 40, 12000, V))),
        new DemoProperty("Banilad Townhomes", "townhouse", "Gov. M. Cuenco Avenue, Banilad", "Cebu City",
            "Quiet residential units with practical access to commercial areas and transport routes.",
            "Parking, Pet Friendly, Water Included", false,
            List.of(new DemoUnit("Townhome A", 2, 2, 68, 18000, V), new DemoUnit("Townhome B", 2, 2, 70, 18500, V))),
        new DemoProperty("Mabolo Studio Hub", "studio", "M.J. Cuenco Avenue, Mabolo", "Cebu City",
            "Compact studio units intended for students and young professionals.",
            "Wi-Fi Ready, CCTV", false,
            List.of(new DemoUnit("Studio 3A", 0, 1, 20, 7000, O), new DemoUnit("Studio 3B", 0, 1, 21, 7200, V))));

    private final Db db;
    private final Users users;

    public Seed(Db db, Users users) {
        this.db = db;
        this.users = users;
    }

    public void seedUsers(String password, Consumer<String> log) {
        for (DemoUser u : DEMO_USERS) {
            if (db.get("SELECT 1 AS x FROM users WHERE LOWER(username) = LOWER(?)", u.username()) != null) {
                log.accept("  skip   " + u.username() + " (already exists)");
                continue;
            }
            users.createUser(new Users.NewUser(u.username(), u.email(), password, u.first(), u.last(), u.role(), u.phone(),
                "", "", true, null));
            log.accept("  create " + u.username() + " (" + Users.ROLE_LABEL.get(u.role()) + ")");
        }
        log.accept("Demo password: " + password);
    }

    public void seedProperties(String password, Consumer<String> log) {
        if (db.get("SELECT 1 AS x FROM users WHERE username = 'owner'") == null) seedUsers(password, log);
        Row owner = db.get("SELECT id FROM users WHERE username = 'owner'");
        Row manager = db.get("SELECT id FROM users WHERE username = 'manager' AND role = 'manager'");

        for (DemoProperty data : DEMO_PROPERTIES) {
            if (db.get("SELECT 1 AS x FROM properties WHERE name = ?", data.name()) != null) {
                log.accept("  skip   " + data.name() + " (already exists)");
                continue;
            }
            db.tx(() -> {
                long propertyId = db.insert("""
                    INSERT INTO properties (owner_id, manager_id, name, property_type, address, city, description, amenities, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)""", owner.id(), data.managed() && manager != null ? manager.id() : null,
                    data.name(), data.type(), data.address(), data.city(), data.description(), data.amenities(), Fmt.nowIso());
                for (DemoUnit unit : data.units()) {
                    db.insert("""
                        INSERT INTO units (property_id, name, bedrooms, bathrooms, floor_area, monthly_rent, status)
                        VALUES (?, ?, ?, ?, ?, ?, ?)""", propertyId, unit.name(), unit.beds(), unit.baths(), unit.area(),
                        unit.rentPesos() * 100, unit.status());
                }
            });
            log.accept("  create " + data.name() + " (" + data.units().size() + " units)");
        }

        Row tenant = db.get("SELECT id FROM users WHERE username = 'tenant'");
        Row unit = db.get("""
            SELECT u.id FROM units u JOIN properties p ON p.id = u.property_id
            WHERE p.name = 'Cebu City Residences' AND u.name = 'Unit 201'""");
        if (tenant != null && unit != null
                && db.get("SELECT 1 AS x FROM applications WHERE tenant_id = ? AND unit_id = ?", tenant.id(), unit.id()) == null) {
            String now = Fmt.nowIso();
            db.insert("""
                INSERT INTO applications (tenant_id, unit_id, message, status, created_at, updated_at)
                VALUES (?, ?, ?, 'pending', ?, ?)""", tenant.id(), unit.id(),
                "I am interested in the two-bedroom unit and can move in next month.", now, now);
            log.accept("  create pending application for tenant → Unit 201");
        }
    }
}
