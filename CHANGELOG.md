# Changelog

What changed in each version of Talaxia Data Quality. Versions follow semantic versioning: the middle number grows with
new features, the last with fixes only. Each version is a Git tag (`v0.1.0`); `scripts/update.sh 0.1.0` installs it.

## 0.1.1 (2026-11-25)

- `scripts/update.sh` refuses to run outside a checkout of Data Quality (its `docker-compose.yml` and Git origin are
  checked), so it can no longer start another repository's stack a second time. It also checks that the studio folder
  really holds the studio.
- When it gives the studio the drivers token the first time, `scripts/update.sh` restarts only the studio's server
  (`--no-deps`), leaving its database and other services running.
- The tdq-studio-se assessment and the stage 1 spec are in `docs/`.

## 0.1.0 (2026-11-24)

The first version: the application and its connections. Profiling comes in 0.2.0.

- **A separate application** beside the studio and the Ops Center, on port 8090, standing alone while it is a
  prototype: its own users, projects and storage. Everything is kept in one SQLite file (`dq.db`).
- **Sign-in** with Data Quality's own accounts; the first administrator is made at first start.
- **Administration** (administrators): users, projects and their members as **Data Steward** or **Viewer**, settings,
  backups of `dq.db` (daily, at start, and Back up now) and the audit log.
- **Connections** per project, managed by its Data Stewards: a **known database** (PostgreSQL, MySQL, MariaDB, Oracle,
  SQL Server, Db2) or **generic JDBC** with a **SQL flavour** (the 17 flavours of the indicator library), with *Start
  from* for 13 more databases. **Test connection** shows the database and version, and warns when the user can change
  tables. A connection's page lists its schemas, tables and columns. Passwords are stored encrypted.
- **Drivers from the studio**: fetched once through the studio's `/api/dq/drivers` (studio 0.44.0) with the shared
  `TALAXIA_DQ_TOKEN`, checked (SHA-256) and kept; vendor drivers are uploaded once, in the Ops Center.
- `scripts/update.sh` installs and updates, and the first time sets up the token in both `.env` files;
  `scripts/backup.sh` copies the newest backup and the password key out.
