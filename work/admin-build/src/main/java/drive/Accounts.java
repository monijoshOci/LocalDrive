package drive;

import java.util.List;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class Accounts implements UserDetailsService {
    private final Database db;
    private final PasswordEncoder encoder;

    Accounts(Database db, PasswordEncoder encoder) {
        this.db = db;
        this.encoder = encoder;
    }

    public static final class Identity extends User {
        private final long version;
        private final boolean admin;

        Identity(String name, String hash, boolean active, boolean admin, long version) {
            super(name, hash, active, true, true, true, AuthorityUtils.createAuthorityList(
                    admin ? List.of("ROLE_USER", "ROLE_ADMIN") : List.of("ROLE_USER")));
            this.version = version;
            this.admin = admin;
        }

        public boolean isAdmin() { return admin; }
    }

    @Override
    public Identity loadUserByUsername(String username) {
        return db.sql.query("""
                SELECT username, password_hash, active, is_admin, session_version FROM users WHERE username = ?
                """, (rs, row) -> new Identity(rs.getString("username"), rs.getString("password_hash"),
                        rs.getBoolean("active"), rs.getBoolean("is_admin"), rs.getLong("session_version")), username)
                .stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("Unknown account"));
    }

    boolean current(Identity user) {
        return db.sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM users WHERE username = ? AND active = 1
                    AND session_version = ? AND is_admin = ?)
                """, Boolean.class, user.getUsername(), user.version, user.isAdmin());
    }

    static void validateName(String name) {
        if (!name.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}")) {
            throw new IllegalArgumentException("Use 1–64 letters, digits, dots, underscores or hyphens. Start with a letter or digit.");
        }
    }

    private String hash(CharSequence password) {
        if (password.length() < 12 || password.length() > 256) {
            throw new IllegalArgumentException("Use a password between 12 and 256 characters.");
        }
        return encoder.encode(password);
    }

    void createLocal(String name, CharSequence password) {
        validateName(name);
        db.createUser(name, hash(password), null);
    }

    // Only the local launcher can grant this role. Web-created accounts always start as users.
    void grantAdmin(String name) {
        validateName(name);
        int changed = db.sql.update("""
                UPDATE users SET is_admin = 1, session_version = session_version + 1
                WHERE username = ? AND active = 1 AND is_admin = 0
                """, name);
        if (changed == 0 && !db.sql.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM users WHERE username = ? AND is_admin = 1 AND active = 1)",
                Boolean.class, name)) {
            throw new IllegalArgumentException("Enter the username of an existing active account.");
        }
    }

    public record Account(String username, boolean admin, boolean active, long used, Long quota) {
        public String usedLabel() { return sizeLabel(used); }
        public String limitLabel() { return quota == null ? "Unlimited" : sizeLabel(quota); }
        public Long limitMiB() { return quota == null ? null : quota / 1_048_576; }
        public boolean full() { return quota != null && used >= quota; }
    }

    static String sizeLabel(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1_048_576) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        if (bytes < 1_073_741_824) return String.format(Locale.ROOT, "%.1f MiB", bytes / 1_048_576.0);
        return String.format(Locale.ROOT, "%.2f GiB", bytes / 1_073_741_824.0);
    }

    private static final String SUMMARY = """
            SELECT username, active, is_admin, quota_bytes,
              (SELECT COALESCE(SUM(bytes),0) FROM entries WHERE owner = username AND kind = 'file') AS used
            FROM users
            """;
    private static final RowMapper<Account> ACCOUNT = (rs, row) -> {
        long limit = rs.getLong("quota_bytes");
        Long quota = rs.wasNull() ? null : limit;
        return new Account(rs.getString("username"), rs.getBoolean("is_admin"),
                rs.getBoolean("active"), rs.getLong("used"), quota);
    };

    List<Account> all() {
        return db.sql.query(SUMMARY + " ORDER BY username COLLATE NOCASE, username", ACCOUNT);
    }

    Account find(String name) {
        return db.sql.query(SUMMARY + " WHERE username = ?", ACCOUNT, name).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found."));
    }

    private static Long quotaBytes(String input) {
        if (input.isBlank()) return null;
        if (!input.matches("[0-9]{1,13}")) throw invalidLimit();
        long mib = Long.parseLong(input);
        if (mib > Long.MAX_VALUE / 1_048_576) throw invalidLimit();
        return mib * 1_048_576;
    }

    private static IllegalArgumentException invalidLimit() {
        return new IllegalArgumentException("Enter a whole number of MiB from 0 to 8796093022207, or leave the limit blank.");
    }

    private void asAdmin(Identity actor, Runnable change) {
        db.transaction.executeWithoutResult(status -> {
            if (!actor.isAdmin() || !current(actor)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            change.run();
        });
    }

    void create(Identity actor, String name, String password, String limit) {
        validateName(name);
        Long quota = quotaBytes(limit);
        String encoded = hash(password);
        asAdmin(actor, () -> db.createUser(name, encoded, quota));
    }

    void setLimit(Identity actor, String name, String limit) {
        Long quota = quotaBytes(limit);
        asAdmin(actor, () -> {
            find(name);
            db.sql.update("UPDATE users SET quota_bytes = ? WHERE username = ?", quota, name);
        });
    }

    void setActive(Identity actor, String name, boolean active) {
        if (actor.getUsername().equals(name)) {
            throw new IllegalArgumentException("You can’t deactivate your own account.");
        }
        asAdmin(actor, () -> {
            find(name);
            db.sql.update("""
                    UPDATE users SET active = ?, session_version = session_version + 1
                    WHERE username = ? AND active <> ?
                    """, active, name, active);
        });
    }

    void resetPassword(Identity actor, String name, String password, String confirmation, String currentPassword) {
        if (!password.equals(confirmation)) throw new IllegalArgumentException("The two new passwords must match.");
        if (name.equals(actor.getUsername()) && !encoder.matches(currentPassword, loadUserByUsername(name).getPassword())) {
            throw new IllegalArgumentException("Check your current password.");
        }
        String encoded = hash(password);
        asAdmin(actor, () -> {
            find(name);
            db.sql.update("""
                    UPDATE users SET password_hash = ?, session_version = session_version + 1 WHERE username = ?
                    """, encoded, name);
        });
    }

    // Called inside the same immediate SQLite transaction that publishes the upload.
    void checkUpload(Identity user, long incoming) {
        if (!current(user)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Sign in again to upload files.");
        Account account = find(user.getUsername());
        if (account.quota() != null && (account.full() || incoming > account.quota() - account.used())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This upload would exceed your storage limit. Choose a smaller file or ask the administrator for more space.");
        }
    }
}
