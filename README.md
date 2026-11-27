# Talaxia Data Quality

Profiling the tables of databases: which values are missing, duplicated, out of range or badly formed. A separate web
application beside [Talaxia Web Studio](https://github.com/XtreamData/talaxia-web-studio) and the
[Talaxia Ops Center](https://github.com/XtreamData/talaxia-ops-center).

Version **0.6.0** (see [CHANGELOG.md](CHANGELOG.md)). Status: **prototype; stages 1 and 3 done, stage 2 in progress**. While it is a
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
| 0.2.0 | Column analysis: editor, run, results; simple, text and summary statistics, value frequency; test kit on PostgreSQL and MySQL | done |
| 0.3.0 | Pattern and date frequency, pattern matching and the pattern library; drill-down to rows; history and compare; test kit with patterns and drill-down | done |
| 0.4.0 | Redundancy (also across two connections) and functional dependency analyses, with their rows | done |
| 0.5.0 | Match analysis: blocking, rules, Try it, groups to review | done |
| 0.6.0 | Correlation analysis: numeric, date and nominal | done |
| 0.7.0 | Business rules: installation and project libraries, joins, Try it; table analysis with failing rows | in progress |
| 0.8.0 | Schedules and trends | planned |
| 0.9.0 | Thresholds and in-app alerts | planned |
| later | CSV export; test kit on Oracle, SQL Server, Snowflake | not planned yet |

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
| Pattern frequency | The most and the least frequent shapes of the values: letters as `a` and `A`, digits as `9` (`aaaa.aaaa999@aaaaa.aa`) | text |
| Date frequency | Values per year, quarter (`2026-Q1`), month (`2026-03`) and ISO week (`2026-W09`), most and least frequent | dates |
| Pattern matching | How many values (not null, not blank) match each pattern chosen for the column, and how many don't | text |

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

**Results:** the table's score, rows, queries, run time and weakest column; the table's columns on the left (name, type,
score) and the column picked on the right: the simple statistics as tiles, text lengths, a box plot of the summary
statistics, the patterns to match, the top and least frequent values, patterns and dates; each figure with the SQL that
gave it. The **score** is the share of checked values that pass: a column is checked when its null count ran, and its
values pass when not null, not blank and matching one of the column's patterns (they are alternatives).

**Rows behind a figure** (Data Stewards and administrators): a click on a count (nulls, blanks, the default value,
duplicates, unique values, a value, a pattern, a year, the values that don't match a pattern) shows the first 100 rows
behind it, fetched live from the source with the run's analysis version and row filter, never stored, with the SQL used.
The audit log records which rows were looked at, not their values.

**History** lists every run, kept for *Keep runs for* (default 365 days); two runs picked are compared figure by
figure, red where quality got worse, green where it got better.

## Pattern library

Explorer > Libraries > Patterns: the **85 system patterns** of tdq-studio-se (83 regular expressions and 2 SQL LIKE
patterns, in the folders address, color, currency, customer, date, internet, number, phone and text), read-only, and
each project's **own patterns**: new ones, or copies of system ones to fix (the Email Address pattern, for example,
rejects top-level domains longer than 4 letters such as `.travel`). A pattern has a generic expression and may have one
per database; *Try it* checks values as Data Quality does.

Regular expressions run in the database for the flavours that have them (PostgreSQL with `~`, MySQL 8 with
`REGEXP_LIKE`, Oracle, Snowflake ...): the library's template for the database's version. For the others (SQL Server,
Db2, generic SQL ...) Data Quality reads the column's distinct values with their counts and checks them itself, with the
Java expression (POSIX classes such as `[[:digit:]]` translated). SQL LIKE patterns always run in the database.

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
