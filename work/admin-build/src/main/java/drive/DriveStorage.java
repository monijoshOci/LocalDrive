package drive;

import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DriveStorage {
    private final Database db;
    private final Accounts accounts;
    private final Path objects;
    private final FileChannel lockChannel;
    private final FileLock serverLock;

    DriveStorage(Database db, Accounts accounts) throws IOException {
        this.db = db;
        this.accounts = accounts;
        objects = Files.createDirectories(db.directory.resolve("objects"));
        lockChannel = FileChannel.open(db.directory.resolve("server.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            serverLock = lockChannel.tryLock();
            if (serverLock == null) throw new IOException("A drive server is already using " + db.directory);
            // Only the server writes objects. After a crash, unpublished uploads can be discarded.
            try (var files = Files.newDirectoryStream(objects, "*.blob")) {
                for (Path path : files) {
                    String name = path.getFileName().toString();
                    String id = name.substring(0, name.length() - ".blob".length());
                    if (id.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}") && !isPublished(id)) {
                        Files.delete(path);
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            lockChannel.close();
            throw e;
        }
    }

    @PreDestroy
    void close() throws IOException {
        lockChannel.close();
    }

    public record Entry(String id, String parent, String name, String kind, long bytes, long created) {
        private static final DateTimeFormatter DATE = DateTimeFormatter
                .ofPattern("d MMM uuuu, HH:mm", Locale.ENGLISH).withZone(ZoneId.systemDefault());

        public boolean isFolder() { return kind.equals("folder"); }
        public String label() { return parent == null ? "My drive" : name; }
        public String dateLabel() { return DATE.format(Instant.ofEpochMilli(created)); }

        public String sizeLabel() {
            return Accounts.sizeLabel(bytes);
        }
    }

    private static final RowMapper<Entry> ENTRY = (rs, row) -> new Entry(
            rs.getString("id"), rs.getString("parent"), rs.getString("name"), rs.getString("kind"),
            rs.getLong("bytes"), rs.getLong("created"));

    Entry root(String owner) {
        return db.sql.queryForObject("SELECT * FROM entries WHERE owner = ? AND parent IS NULL", ENTRY, owner);
    }

    Entry ownedEntry(String owner, String id, String kind) {
        return db.sql.query("SELECT * FROM entries WHERE owner = ? AND id = ? AND kind = ?", ENTRY, owner, id, kind)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    List<Entry> children(String owner, Entry folder) {
        return db.sql.query("""
                SELECT * FROM entries WHERE owner = ? AND parent = ?
                ORDER BY kind DESC, name COLLATE NOCASE, name
                """, ENTRY, owner, folder.id());
    }

    Deque<Entry> breadcrumbs(String owner, Entry current) {
        var trail = new ArrayDeque<Entry>();
        while (true) {
            trail.addFirst(current);
            if (current.parent() == null) return trail;
            current = ownedEntry(owner, current.parent(), "folder");
        }
    }

    Path content(Entry file) {
        return objects.resolve(file.id() + ".blob");
    }

    String upload(Accounts.Identity user, String currentId, String subfolder, MultipartFile file) throws IOException {
        String owner = user.getUsername();
        ownedEntry(owner, currentId, "folder");
        String filename = validName(file.getOriginalFilename());
        List<String> segments = subfolder.isEmpty() ? List.of() : List.of(subfolder.split("/", -1));
        if (segments.size() > 32) throw invalidName();
        List<String> folders = segments.stream().map(DriveStorage::validName).toList();

        String id = UUID.randomUUID().toString();
        Path object = Files.createFile(objects.resolve(id + ".blob"));
        try {
            // Browser requests resolve metadata only. This object is invisible until the transaction commits.
            long bytes;
            try (var input = file.getInputStream(); var output = FileChannel.open(object, StandardOpenOption.WRITE)) {
                bytes = input.transferTo(java.nio.channels.Channels.newOutputStream(output));
                output.force(true);
            }
            return db.transaction.execute(status -> {
                accounts.checkUpload(user, bytes);
                String parent = currentId;
                for (String segment : folders) parent = enterOrCreate(owner, parent, segment);
                if (!insertEntry(id, owner, parent, filename, "file", bytes)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "That name is already in use in this folder.");
                }
                return parent;
            });
        } catch (IOException | RuntimeException e) {
            // If the commit outcome is uncertain, preserve the object until SQLite confirms its state.
            if (!isPublished(id)) Files.deleteIfExists(object);
            throw e;
        }
    }

    private boolean isPublished(String id) {
        return db.sql.queryForObject("SELECT EXISTS(SELECT 1 FROM entries WHERE id = ? AND kind = 'file')",
                Integer.class, id) == 1;
    }

    private String enterOrCreate(String owner, String parent, String name) {
        String id = UUID.randomUUID().toString();
        if (insertEntry(id, owner, parent, name, "folder", 0)) return id;
        return db.sql.query("SELECT id FROM entries WHERE owner = ? AND parent = ? AND name = ? AND kind = 'folder'",
                        (rs, row) -> rs.getString(1), owner, parent, name)
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.CONFLICT, "A file already uses one of those folder names."));
    }

    private boolean insertEntry(String id, String owner, String parent, String name, String kind, long bytes) {
        return db.sql.update("""
                INSERT INTO entries(id, owner, parent, name, kind, bytes, created)
                VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT(owner, parent, name) DO NOTHING
                """, id, owner, parent, name, kind, bytes, Instant.now().toEpochMilli()) == 1;
    }

    private static String validName(String name) {
        if (name == null || name.isBlank() || name.length() > 255 || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw invalidName();
        }
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }

    private static ResponseStatusException invalidName() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a filename and valid folder names separated by /.");
    }
}
