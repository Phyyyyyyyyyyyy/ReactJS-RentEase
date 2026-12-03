package com.rentease;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.rentease.db.Row;
import com.rentease.media.ImageType;
import com.rentease.support.ApiTest;
import com.rentease.support.Client.FilePart;
import com.rentease.support.Response;
import com.rentease.util.Fmt;

/** Property photos: owners add, reorder and remove them; tenants see them when browsing. */
class PhotosTest extends ApiTest {
    static final byte[] PNG = HexFormat.of().parseHex("89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489");

    Row owner;
    Row tenant;
    Row apt;

    @BeforeEach
    void setUp() {
        owner = makeUser("owner", "owner");
        tenant = makeUser("tenant", "tenant");
        apt = makeProperty(owner, "Lahug Apartments");
        makeUnit(apt, "101", 8500);
        client.login(owner);
    }

    Response upload(Row property, String name, byte[] bytes) {
        return client.postForm("/owner/properties/" + property.id() + "/photos/", map("photo", new FilePart(name, bytes)));
    }

    String url(String name) {
        Response r = upload(apt, name, PNG);
        assertThat(r.status()).as(r.toString()).isEqualTo(201);
        return r.str("photos." + (r.size("photos") - 1) + ".url");
    }

    @Test
    @DisplayName("an owner adds photos; the first is the cover tenants see when browsing")
    void addsPhotos() {
        String first = url("front.png");
        String second = url("kitchen.png");
        assertThat(first).matches("^/media/property_photos/front_[0-9a-f]+\\.png$");
        assertThat(client.raw("GET", first, Map.of()).status()).isEqualTo(200);

        Response owned = client.get("/owner/properties/" + apt.id() + "/");
        assertThat(owned.size("photos")).isEqualTo(2);
        assertThat(List.of(owned.str("photos.0.url"), owned.str("photos.1.url"))).containsExactly(first, second);
        assertThat(client.get("/owner/properties/").str("properties.0.cover")).isEqualTo(first);

        client.login(tenant);
        assertThat(client.get("/browse/").str("properties.0.cover")).isEqualTo(first);
        Response detail = client.get("/browse/" + apt.id() + "/");
        assertThat(List.of(detail.str("photos.0.url"), detail.str("photos.1.url"))).containsExactly(first, second);
    }

    @Test
    @DisplayName("a property without photos has no cover")
    void noCover() {
        client.login(tenant);
        assertThat(client.get("/browse/").isNull("properties.0.cover")).isTrue();
        assertThat(client.get("/browse/" + apt.id() + "/").size("photos")).isZero();
    }

    @Test
    @DisplayName("any photo can become the cover")
    void makeCover() {
        String first = url("a.png");
        String second = url("b.png");
        String third = url("c.png");
        long thirdId = client.get("/owner/properties/" + apt.id() + "/").num("photos.2.id");
        Response r = client.post("/owner/photos/" + thirdId + "/cover/");
        assertThat(r.status()).isEqualTo(200);
        assertThat(List.of(r.str("photos.0.url"), r.str("photos.1.url"), r.str("photos.2.url"))).containsExactly(third, first, second);
        assertThat(client.get("/owner/properties/").str("properties.0.cover")).isEqualTo(third);
    }

    @Test
    @DisplayName("removing a photo deletes the file too")
    void removes() {
        String first = url("a.png");
        String second = url("b.png");
        long firstId = client.get("/owner/properties/" + apt.id() + "/").num("photos.0.id");
        Response r = client.delete("/owner/photos/" + firstId + "/");
        assertThat(r.status()).isEqualTo(200);
        assertThat(r.size("photos")).isEqualTo(1);
        assertThat(r.str("photos.0.url")).isEqualTo(second);
        assertThat(client.raw("GET", first, Map.of()).status()).isEqualTo(404);
        assertThat(client.delete("/owner/photos/" + firstId + "/").status()).isEqualTo(404);
    }

    @Test
    @DisplayName("deleting a property deletes its photo files")
    void deletingPropertyRemovesFiles() {
        String photo = url("a.png");
        assertThat(client.delete("/owner/properties/" + apt.id() + "/").status()).isEqualTo(200);
        assertThat(count("SELECT COUNT(*) AS n FROM property_photos")).isZero();
        assertThat(client.raw("GET", photo, Map.of()).status()).isEqualTo(404);
    }

    @Test
    @DisplayName("only real images up to 5 MB, and at most 10 per property")
    void rejects() {
        Response missing = client.postForm("/owner/properties/" + apt.id() + "/photos/", map("note", "x"));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.str("errors.photo.0")).isEqualTo("Choose a photo to upload.");

        Response notImage = upload(apt, "page.png", "<html><script>alert(1)</script></html>".getBytes());
        assertThat(notImage.status()).isEqualTo(400);
        assertThat(notImage.str("errors.photo.0")).isEqualTo(ImageType.INVALID_IMAGE);

        byte[] big = Arrays.copyOf(PNG, 6 * 1024 * 1024);
        Response tooBig = upload(apt, "big.png", big);
        assertThat(tooBig.status()).isEqualTo(400);
        assertThat(tooBig.str("errors.photo.0")).isEqualTo("Each photo must be 5 MB or smaller.");

        for (int i = 0; i < 10; i++) {
            db.insert("INSERT INTO property_photos (property_id, path, sort_order, created_at) VALUES (?, ?, ?, ?)",
                apt.id(), "property_photos/p" + i + "_00.png", i, Fmt.nowIso());
        }
        Response full = upload(apt, "eleven.png", PNG);
        assertThat(full.status()).isEqualTo(400);
        assertThat(full.str("errors.photo.0")).isEqualTo("A property can have up to 10 photos. Remove one to add another.");
        assertThat(count("SELECT COUNT(*) AS n FROM property_photos")).isEqualTo(10);
    }

    @Test
    @DisplayName("only the property's owner can change its photos")
    void ownerOnly() {
        String photo = url("a.png");
        long photoId = client.get("/owner/properties/" + apt.id() + "/").num("photos.0.id");
        Row manager = makeUser("manny", "manager");
        db.run("UPDATE properties SET manager_id = ? WHERE id = ?", manager.id(), apt.id());

        // Another owner can't see that the property or photo exists.
        client.login(makeUser("other", "owner"));
        assertThat(upload(apt, "x.png", PNG).status()).isEqualTo(404);
        assertThat(client.post("/owner/photos/" + photoId + "/cover/").status()).isEqualTo(404);
        assertThat(client.delete("/owner/photos/" + photoId + "/").status()).isEqualTo(404);

        // The manager sees the photos but can't change them; tenants can't either.
        client.login(manager);
        assertThat(client.get("/owner/properties/" + apt.id() + "/").str("photos.0.url")).isEqualTo(photo);
        for (Row who : List.of(manager, tenant)) {
            client.login(who);
            assertThat(upload(apt, "x.png", PNG).status()).isEqualTo(403);
            assertThat(client.delete("/owner/photos/" + photoId + "/").status()).isEqualTo(403);
        }
        client.logout();
        assertThat(upload(apt, "x.png", PNG).status()).isEqualTo(401);
        assertThat(count("SELECT COUNT(*) AS n FROM property_photos")).isEqualTo(1);
    }

    @Test
    @DisplayName("the tenant dashboard shows each application's property cover")
    void dashboardCover() {
        String photo = url("a.png");
        makeApplication(tenant, db.get("SELECT * FROM units WHERE property_id = ?", apt.id()));
        client.login(tenant);
        assertThat(client.get("/dashboard/").str("applications.0.cover")).isEqualTo(photo);
    }
}
