package org.talaxia.dq.admin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.talaxia.dq.DqProperties;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.settings.Settings;

/**
 * Backups of dq.db (SQLite's VACUUM INTO: a consistent copy while the app runs), in the data folder's backups/: daily at
 * 02:30 UTC, at start when there is none from today, and on request (Administration > Settings). Settings' "Backups
 * kept" newest stay. scripts/backup.sh copies the newest one out of the container.
 */
@Service
public class Backups {
    private static final Logger log = LoggerFactory.getLogger(Backups.class);
    private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("'dq-'yyyyMMdd-HHmmss'.db'");

    public record Backup(String file, long size, String madeAt) {
    }

    private final JdbcClient db;
    private final Path dir;
    private final Settings settings;
    private final Audit audit;

    public Backups(JdbcClient db, DqProperties props, Settings settings, Audit audit) {
        this.db = db;
        this.dir = props.dataDir().resolve("backups");
        this.settings = settings;
        this.audit = audit;
    }

    public synchronized Backup make() {
        try {
            Files.createDirectories(dir);
            Path f = dir.resolve(LocalDateTime.now(ZoneOffset.UTC).format(NAME));
            if (Files.exists(f)) Files.delete(f);
            db.sql("VACUUM INTO '" + f.toAbsolutePath().toString().replace("'", "''") + "'").update();
            prune();
            return new Backup(f.getFileName().toString(), Files.size(f), Files.getLastModifiedTime(f).toInstant().toString());
        } catch (IOException e) {
            throw new IllegalStateException("The backup could not be written to " + dir + ": " + e.getMessage());
        }
    }

    public List<Backup> list() {
        List<Backup> out = new ArrayList<>();
        if (!Files.isDirectory(dir)) return out;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path f : s.filter(p -> p.getFileName().toString().matches("dq-\\d{8}-\\d{6}\\.db")).sorted(Comparator.reverseOrder()).toList()) {
                out.add(new Backup(f.getFileName().toString(), Files.size(f), Files.getLastModifiedTime(f).toInstant().toString()));
            }
        } catch (IOException e) {
            // what was read
        }
        return out;
    }

    @Scheduled(cron = "0 30 2 * * *", zone = "UTC")
    public void daily() {
        try {
            Backup b = make();
            audit.record(null, "backup.made", true, org.talaxia.dq.audit.Audit.Target.of("backup", b.file(), b.file()), Map.of("size", b.size(), "daily", true));
        } catch (RuntimeException e) {
            log.error("The daily backup failed: {}", e.getMessage());
            audit.record(null, "backup.made", false, org.talaxia.dq.audit.Audit.Target.none(), Map.of("reason", String.valueOf(e.getMessage())));
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    public void atStart() {
        String today = LocalDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd"));
        if (list().stream().noneMatch(b -> b.file().startsWith("dq-" + today))) daily();
    }

    private void prune() throws IOException {
        int keep = Math.max(1, settings.number("backupsKept"));
        List<Backup> all = list();
        for (int i = keep; i < all.size(); i++) Files.deleteIfExists(dir.resolve(all.get(i).file()));
    }
}
