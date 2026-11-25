# Talaxia Data Quality

Profiling the tables of databases: which values are missing, duplicated, out of range or badly formed. A separate web
application beside [Talaxia Web Studio](https://github.com/XtreamData/talaxia-web-studio) and the
[Talaxia Ops Center](https://github.com/XtreamData/talaxia-ops-center).

Version **0.1.1** (see [CHANGELOG.md](CHANGELOG.md)). Status: **prototype, stage 1 in progress**. While it is a
prototype, Data Quality stands alone: its own users, roles, projects and storage (one SQLite file). It borrows one thing
from Talaxia: the JDBC drivers, which the studio keeps and administrators upload in the Ops Center. Joining the Ops
Center (one sign-in, users, projects, settings, audit trail) comes after the prototype.

Spec: [docs/spec-stage1.md](docs/spec-stage1.md) (copy of the Claude Doc *Talaxia Data Quality — column profiling
(DQ stage 1): functional spec*); mockup: Design canvas *Talaxia Data Quality stage 1 mockup* (approved 2026-11-24). The
indicators and patterns come from Talaxie Open Studio for Data Quality
([tdq-studio-se](https://github.com/Talaxie/tdq-studio-se)); its desktop code is not ported, see
[docs/assessment.md](docs/assessment.md).

| Release | Contents | Status |
|---|---|---|
| 0.1.0 | App, SQLite storage, sign-in, Administration (users, projects and roles, settings, backups, audit log), Explorer, connections (known databases and generic JDBC with a SQL flavour, Test connection, tables and columns), drivers from the studio | done |
| 0.2.0 | Column analysis: editor, run, results; simple, text and summary statistics, value frequency; test kit on PostgreSQL and MySQL | in progress |
| 0.3.0 | Pattern and date frequency, pattern matching and the pattern library; drill-down to rows; history and compare; CSV export; test kit on Oracle, SQL Server, Snowflake | later |

## Install with Docker Compose

Data Quality fetches its JDBC drivers from the studio (version 0.44.0 or later), so the studio runs first, on the same
server. Then:

```sh
git clone https://github.com/XtreamData/talaxia-data-quality ~/talaxia-data-quality
cd ~/talaxia-data-quality
scripts/update.sh
```

The script finds the studio at `~/talaxia-web-studio` (or `TALAXIA_STUDIO_DIR` in `.env`). The first time, it makes the
token both use (`TALAXIA_DQ_TOKEN`), writes it into both `.env` files and restarts the studio's server so it takes it.

Open http://localhost:8090 and sign in as `admin`. The password: `TALAXIA_DQ_ADMIN_PASSWORD` from `.env`, or the one the
server prints once at first start: `docker compose logs dq-server | grep "initial admin"`. Change it (user menu >
Change password), then in **Administration**: make the users, a project, and give them their role in it.

`scripts/update.sh 0.1.0` installs a released version, also to go back to one.

## Users and roles

| Role | What they do |
|---|---|
| Administrator (whole app) | Users, projects and who has which role in them, settings, backups, audit log; everything in every project |
| Data Steward (per project) | The project's connections; creating, changing, running and stopping analyses; the rows behind a figure (from 0.3.0) |
| Viewer (per project) | The project's analyses, results and history; no connections, no runs |

A disabled account is signed out at its next request; a changed role takes effect at once.

## Connections

Each project has its own connections, made by its Data Stewards (Explorer > Connections > New connection…), in two
forms:

- **Known database**: PostgreSQL, MySQL, MariaDB, Oracle, Microsoft SQL Server, IBM Db2. Host, port and database make
  the URL; the driver and the SQL flavour are set.
- **Generic JDBC**: a JDBC URL, a driver (its Maven coordinate, group:artifact:version), its class and a **SQL flavour**.
  *Start from* fills them in for Snowflake, Amazon Redshift, Teradata, Vertica, SAP HANA, Exasol, Informix, Netezza,
  SAP ASE, SQLite, DuckDB and H2.

The **SQL flavour** picks the SQL each indicator runs (from 0.2.0): the flavour's own, else the generic SQL. Flavours
with regular expressions (PostgreSQL, MySQL, Oracle, Snowflake, Teradata, Vertica, SAP HANA, Hive, BigQuery, Exasol)
also match patterns in the database; for the others Data Quality checks a column's distinct values itself.

**Test connection** says which database and version answered, and warns when the user can change tables: profiling only
reads, so a read-only user is safer. Data Quality opens every connection read-only, and every call has a 30-second time
limit. A connection's page lists its schemas, tables and columns.

Passwords are stored encrypted (AES-GCM) and never sent back to the browser, nor written to the audit log.

## Column analyses

A column analysis profiles the columns of one table (Explorer > **New analysis…**, three steps: source, columns,
indicators). Each column gets indicators by its type, in four groups, all read from the tdq-studio-se indicator library
(`server/src/main/resources/indicators`, Apache 2.0):

| Group | Indicators | Columns |
|---|---|---|
| Simple statistics | Null, blank, default value, distinct, unique and duplicate count; the row count, once per run | all (blanks: text) |
| Text statistics | Minimal, maximal and average length, each also with blanks, with nulls, with both | text |
| Summary statistics | Minimum, maximum, mean, median, lower and upper quartile, inter-quartile range, range, sum | numbers (minimum and maximum also dates) |
| Value frequency | The most and the least frequent values, with their counts | all |

The connection's SQL flavour picks each indicator's SQL: the flavour's own template, else the generic SQL. An indicator a
flavour can't run is greyed in the grid, the reason on hover. Median and quartiles interpolate as `PERCENTILE_CONT`;
where the template reads the value at a position of the sorted column (PostgreSQL, MySQL), Data Quality counts the
values and reads the one or two around it.

**Options:** a row filter (one SQL condition), how many values frequency tables keep (default 20, Administration >
Settings), and per column *Counts only*: frequency tables keep counts and no values, for personal data. Analyses can sit
in folders (`CRM/Weekly`), be duplicated, and every save is a new version; a run names the version it ran.

**Running:** **Run** queues the run; the server runs the queries itself (the *runner*, which DQ-only Job Engines can
take over later), a few at a time over read-only connections (*Queries at a time per analysis*, default 4), each within
the query timeout (default 5 minutes), the run within its time limit (default 30 minutes), at most *Runs at once* on the
server (default 4; more wait their turn), one run per analysis at a time. Figures are saved as each query ends, so the
results fill in while the run goes on; **Stop** cancels the queries under way. A run ends *Succeeded*, *Failed* (with
the database's message for each failed indicator; the other figures are kept) or *Stopped*.

**Results:** the table's score, rows, queries, run time and weakest column, then a card per column: the simple
statistics as tiles, text lengths, a box plot of the summary statistics, the top and least frequent values; each figure
with the SQL that gave it. The **score** is the share of checked values that pass: a column is checked when its null
count ran, and its values pass when not null and not blank. **History** lists every run, kept for *Keep runs for*
(default 365 days).

Data Quality keeps figures, not data: one value per column and indicator, and the values of frequency tables.

## Test kit

`tools/dq-test-kit` holds a sample table, `customers` (10,000 rows with planted faults: nulls, blanks, duplicate and
badly formed e-mails, odd phone numbers, placeholder and future dates, numbers kept as text), on PostgreSQL and MySQL,
and `run.py`, which profiles it through Data Quality's API and checks every figure against the expected ones. See
[its README](tools/dq-test-kit/README.md).

## Drivers

Data Quality uses the studio's drivers, so an administrator uploads a vendor driver once, in the Ops Center
(Configuration > JDBC Drivers). Data Quality asks the studio for a driver the first time a connection needs it
(`/api/dq/drivers`, with `TALAXIA_DQ_TOKEN`), checks its SHA-256, keeps it in its data volume (`drivers/`) and loads
each driver in its own class loader. The driver list in the connection dialog shows the drivers of the database lists,
the ones uploaded in the Ops Center and the ones already here.

## Backups

Everything is in `dq.db` (SQLite) in the volume `dq-data`. Data Quality copies it each day at 02:30 UTC, at start when
there is no copy from that day, and on request (Administration > Settings > **Back up now**), into the volume's
`backups/`, keeping the newest 7 (a setting). `scripts/backup.sh [folder]` copies the newest one out, with `secret.key`.

Keep the key with the backups: without it (`secret.key` in the volume, or `TALAXIA_DQ_SECRET_KEY`) the connections'
passwords cannot be read. To restore, stop Data Quality, copy the backup into the volume as `dq.db`, start it again.

## Configuration (server)

| Variable | Default | Meaning |
|---|---|---|
| `TALAXIA_DQ_PORT` | `8090` | Port of the web app |
| `TALAXIA_DQ_ADMIN_USERNAME` | `admin` | First administrator, made at first start when there are no users |
| `TALAXIA_DQ_ADMIN_PASSWORD` | generated | Its password; generated and logged once if empty |
| `TALAXIA_DQ_TOKEN` | empty (set by `scripts/update.sh`) | Token for the studio's drivers; the same value as the studio's |
| `TALAXIA_DQ_SECRET_KEY` | key file in the volume | Key for stored passwords: 32 bytes, base64 (`openssl rand -base64 32`) |
| `TALAXIA_STUDIO_URL` | `http://server:8080` | The studio's server, as Data Quality's server reaches it |
| `TALAXIA_STUDIO_LINK` | empty | Where users open the studio: a link in the user menu |
| `TALAXIA_DQ_DATA` | `./data` (`/var/lib/talaxia-dq` in Docker) | dq.db, secret.key, drivers/, backups/ |

Administration > Settings holds the rest: the installation name, the limits of runs (queries at a time, query timeout,
runs at once, time limit), values kept per frequency table, how long runs and the audit log are kept, backups kept.

## Develop

```sh
cd server && mvn spring-boot:run          # :8082, data in server/data
cd web && npm install && npm run dev      # :5175, /api goes to :8082
```

Without a studio, drivers can be put by hand in `data/drivers/<group>/<artifact>/<version>/<artifact>-<version>.jar`.
Tests: `mvn verify` (server: SQLite and an H2 source database, the driver served by a stand-in studio) and
`npm test` (web).

## Layout

```
server/   Spring Boot on Java 21: auth, admin, projects, connections (Catalog, DriverStore, Jdbc), settings, audit
web/      React and TypeScript (Vite): sign-in, Explorer, connections, Administration
scripts/  update.sh, backup.sh, version-info.sh
```
