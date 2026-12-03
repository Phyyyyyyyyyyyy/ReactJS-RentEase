package com.rentease.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Password hashing and password rules.
 *
 * Hashes use PBKDF2-SHA256 in Django's text format ("pbkdf2_sha256$<iterations>$<salt>$<hash>"),
 * exactly like the Node backend, so every existing account keeps its password.
 */
public final class Passwords {
    private Passwords() {}

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String SALT_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";

    /** Tests set PASSWORD_ITERATIONS low so they run fast. */
    static int iterations() {
        try {
            String value = System.getenv("PASSWORD_ITERATIONS");
            int n = value == null ? 0 : Integer.parseInt(value.strip());
            return n > 0 ? n : 600_000;
        } catch (NumberFormatException e) {
            return 600_000;
        }
    }

    private static String derive(String password, String salt, int rounds) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt.getBytes(StandardCharsets.UTF_8), rounds, 256);
            byte[] key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return Base64.getEncoder().encodeToString(key);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is not available", e);
        }
    }

    public static String hash(String password) {
        StringBuilder salt = new StringBuilder();
        for (int i = 0; i < 22; i++) salt.append(SALT_CHARS.charAt(RANDOM.nextInt(SALT_CHARS.length())));
        int rounds = iterations();
        return "pbkdf2_sha256$" + rounds + "$" + salt + "$" + derive(password, salt.toString(), rounds);
    }

    public static boolean check(String password, String encoded) {
        if (password == null || password.isEmpty() || encoded == null) return false;
        String[] parts = encoded.split("\\$", -1);
        if (parts.length < 4 || !"pbkdf2_sha256".equals(parts[0]) || parts[3].isEmpty()) return false;
        int rounds;
        try {
            rounds = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return false;
        }
        if (rounds <= 0) return false;
        byte[] actual = derive(password, parts[2], rounds).getBytes(StandardCharsets.UTF_8);
        byte[] expected = parts[3].getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(actual, expected);
    }

    // A short list of the most common passwords (Django's own list is much longer).
    private static final Set<String> COMMON = Set.of("""
        123456 password 12345678 qwerty 123456789 12345 1234 111111 1234567 dragon 123123 baseball abc123 football
        monkey letmein shadow master 696969 mustang michael pussy superman 1234567890 password1 password123
        iloveyou trustno1 sunshine princess welcome admin admin123 qwerty123 qwertyuiop passw0rd starwars
        whatever freedom hello charlie donald login solo jordan23 batman access flower 654321 555555 7777777
        888888 000000 121212 aa123456 1q2w3e4r 1qaz2wsx zaq12wsx asdfghjk asdfgh zxcvbnm computer internet
        michelle jessica ashley daniel hunter killer ranger thomas tigger soccer hockey cheese summer
        secret secret123 changeme default guest test test123 testing root toor pass pass123 qwe123 abcd1234
        abcdef abcdefg lovely loveme iloveu angel angels babygirl blessed jesus pokemon naruto minecraft
        manila philippines pilipinas mahalkita iloveyou1 rentease rentease123 welcome1 welcome123 letmein1
        """.strip().split("\\s+"));

    /** Share of characters the two strings have in common (Python difflib's quick_ratio). */
    static double quickRatio(String a, String b) {
        Map<Integer, Integer> counts = new HashMap<>();
        b.codePoints().forEach(ch -> counts.merge(ch, 1, Integer::sum));
        int matches = 0;
        for (int ch : a.codePoints().toArray()) {
            int n = counts.getOrDefault(ch, 0);
            if (n > 0) {
                matches++;
                counts.put(ch, n - 1);
            }
        }
        int total = a.length() + b.length();
        return total > 0 ? 2.0 * matches / total : 1;
    }

    private static final String[][] SIMILAR = {
        {"username", "username"}, {"first_name", "first name"}, {"last_name", "last name"}, {"email", "email address"}};

    /** The reasons `password` is too weak (empty means it is fine). `user` holds username, first_name, last_name, email. */
    public static List<String> problems(String password, Map<String, String> user) {
        List<String> problems = new ArrayList<>();
        String lower = password.toLowerCase(Locale.ROOT);
        for (String[] attribute : SIMILAR) {
            String value = user == null ? "" : String.valueOf(user.getOrDefault(attribute[0], "") == null ? "" : user.getOrDefault(attribute[0], "")).toLowerCase(Locale.ROOT);
            if (value.isEmpty()) continue;
            List<String> parts = new ArrayList<>();
            parts.add(value);
            parts.addAll(List.of(value.split("\\W+")));
            boolean similar = parts.stream().anyMatch(part -> {
                if (part.isEmpty()) return false;
                // Very short parts of a long password don't count.
                if (lower.length() >= 10 * part.length() && part.length() < 0.35 * lower.length()) return false;
                return quickRatio(lower, part) >= 0.7;
            });
            if (similar) {
                problems.add("The password is too similar to the " + attribute[1] + ".");
                break;
            }
        }
        if (password.length() < 8) problems.add("This password is too short. It must contain at least 8 characters.");
        if (COMMON.contains(lower.strip())) problems.add("This password is too common.");
        if (password.matches("^\\d+$")) problems.add("This password is entirely numeric.");
        return problems;
    }
}
