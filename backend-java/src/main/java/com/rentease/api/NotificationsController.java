package com.rentease.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rentease.db.Db;
import com.rentease.db.Row;
import com.rentease.domain.Notifications;
import com.rentease.http.ApiException;
import com.rentease.http.CurrentUser;
import com.rentease.http.Endpoint;

/** Notifications API: the signed-in user's own notifications only. */
@RestController
@Endpoint
public class NotificationsController {
    private final Db db;
    private final Notifications notifications;

    public NotificationsController(Db db, Notifications notifications) {
        this.db = db;
        this.notifications = notifications;
    }

    @GetMapping("/api/notifications/")
    public Map<String, Object> list(@CurrentUser Row user) {
        if ("tenant".equals(user.str("role"))) notifications.remindTenant(user.id());
        List<Row> rows = db.all("SELECT * FROM notifications WHERE user_id = ? ORDER BY created_at DESC, id DESC LIMIT 50", user.id());
        Row unread = db.get("SELECT COUNT(*) AS n FROM notifications WHERE user_id = ? AND is_read = 0", user.id());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("notifications", rows.stream().map(Notifications::notificationJson).toList());
        result.put("unread", unread.num("n"));
        return result;
    }

    @PostMapping("/api/notifications/read-all/")
    public Map<String, Object> readAll(@CurrentUser Row user) {
        db.run("UPDATE notifications SET is_read = 1 WHERE user_id = ? AND is_read = 0", user.id());
        return Map.of("message", "All notifications marked as read.");
    }

    @PostMapping("/api/notifications/{id}/read/")
    public Map<String, Object> read(@PathVariable String id, @CurrentUser Row user) {
        int changes = db.run("UPDATE notifications SET is_read = 1 WHERE id = ? AND user_id = ?", Ids.parse(id), user.id());
        if (changes == 0) throw ApiException.notFound();
        return Map.of("message", "Marked as read.");
    }
}
