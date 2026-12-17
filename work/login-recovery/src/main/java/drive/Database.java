package drive;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

final class Database {
    final Path directory;
    final JdbcTemplate sql;
    final TransactionTemplate transaction;

    Database(Path directory) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        Files.createDirectories(this.directory, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
        var config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(10000);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        var source = new SQLiteDataSource(config);
        source.setUrl("jdbc:sqlite:" + this.directory.resolve("drive.sqlite"));
        sql = new JdbcTemplate(source);
        transaction = new TransactionTemplate(new DataSourceTransactionManager(source));
        sql.queryForObject("PRAGMA journal_mode=WAL", String.class);
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
    }

    static Path dataDirectory() {
        String location = System.getenv("DRIVE_DATA_DIR");
        if (location != null && !location.isBlank()) return Path.of(location);
        return Path.of(System.getProperty("user.home"), "Library", "Application Support", "Local Drive");
    }

    void createUser(String username, String hash) {
        transaction.executeWithoutResult(status -> {
            int inserted = sql.update("""
                    INSERT INTO users(username, password_hash) VALUES (?, ?)
                    ON CONFLICT(username) DO NOTHING
                    """, username, hash);
            if (inserted == 0) throw new IllegalArgumentException("That username already exists.");
            sql.update("""
                    INSERT INTO entries(id, owner, parent, name, kind, bytes, created)
                    VALUES (?, ?, NULL, '', 'folder', 0, ?)
                    """, UUID.randomUUID().toString(), username, Instant.now().toEpochMilli());
        });
    }
}
