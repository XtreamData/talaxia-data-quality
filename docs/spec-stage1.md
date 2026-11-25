# Talaxia Data Quality — column profiling (DQ stage 1): functional spec

Nov 24, 2026 · @James

## Summary

Talaxia Data Quality (DQ) is a **third web app**, beside the studio and the Ops Center. Stage 1 delivers **column profiling of database tables**: pick a connection, a table and its columns, choose indicators, run, and read the results as figures, charts and the rows behind them. It reuses the knowledge in Talaxie Open Studio for Data Quality (tdq-studio-se): its indicator definitions with their SQL per database, and its pattern library. Its desktop code is not ported (see [assessment.md](assessment.md)).

- **Decided (2026-11-24):** a separate DQ app, which **stands alone while it is a prototype**: its own users, roles, projects and storage, not linked to the studio's or the Ops Center's. Integration with the Ops Center comes after the prototype.
- **Connections:** managed in DQ only, as known databases or **generic JDBC** with a chosen **SQL flavour** that picks the indicator SQL templates. **Drivers** are the studio's, managed in the Ops Center.
- **Roles:** Data Steward and Viewer per project, given in DQ. **Storage:** everything DQ keeps in one SQLite file until the app moves out of prototype. An Administrator manages the whole app.
- **Running:** from the DQ server for the prototype, behind a runner that can later move to DQ-only Job Engines. Frequency tables keep their top values, with *Counts only* per column.
- **Asked of the user:** approve this spec and the mockup [Talaxia Data Quality stage 1 mockup](https://claude.ai/artifact/Fqw5zw947RZNt9xnVV8Hpo) (eight screens). No questions are open.
- Stage 2 (business rules, scheduled profiling with quality trends and alerts) and stage 3 (match analysis, redundancy, functional dependency) get their own specs later.

## Where Data Quality lives

For the prototype DQ stands alone: its own repository (talaxia-data-quality), server, web app, users, projects and storage. It borrows one thing from Talaxia, the JDBC drivers. Joining the Ops Center (one sign-in, users, projects, settings, audit trail) waits until DQ is past the prototype.

- **Server and web app:** Spring Boot on Java 21 and React, like the studio and the Ops Center, in their own container. It joins the `talaxia` network only to reach the studio for drivers.
- **Storage:** one SQLite file, `dq.db`, on a Docker volume: users, projects, connections, analyses, runs and results, until the app moves out of prototype. The shared PostgreSQL is not used. A backup is a copy of the file (`scripts/backup.sh`).
- **Sign-in, users, projects:** DQ's own local accounts and projects, created in DQ (*Administration*). A first administrator account is made at first start, as in the studio. DQ projects are not linked to studio or Ops Center projects.
- **Connections:** per project, managed by its Data Stewards, in two forms:
  - *Known database* (PostgreSQL, MySQL / MariaDB, Oracle, SQL Server ...): host, port, database; flavour and driver set for you.
  - *Generic JDBC*: a JDBC URL, a driver, its class, and a **SQL flavour**.
- **SQL flavour:** picks each indicator's SQL template: the flavour's own, else the generic SQL. The flavours are those of the tdq-studio-se library: PostgreSQL, MySQL, Oracle, SQL Server, DB2, Teradata, Snowflake, Vertica, Netezza, Informix, Sybase, SAP HANA, Hive, BigQuery, Exasol, SQLite, generic SQL.
- **Drivers:** the studio's, as Job Engines use them: the public drivers its build service fetches, and the vendor jars administrators upload in Ops Center > Configuration > Drivers. DQ lists and downloads them through a new read-only studio endpoint, signed with a service token (a secret set in both servers' configuration). DQ caches each jar, checks its SHA-256 and loads it in its own class loader.
- **Passwords:** encrypted in `dq.db` with a key from the DQ server's configuration; never sent back to the browser (shown as ••••; *Change* replaces it), never in exports or the audit log.
- **Running the SQL:** the DQ server opens a read-only JDBC connection and sends the indicator SELECTs to the database (pushdown). The code goes through a **runner** interface, so a later release can send the same work to DQ-only Job Engines (for databases on networks the DQ server can't reach) without changing analyses or results.
- **Settings and audit:** in DQ's *Administration*: limits and retention, and an audit log of sign-ins, connection changes, runs and exports.
- **Moving between apps:** a link to the studio in DQ's user menu; nothing else until the Ops Center integration.

&#91;embedded content: Talaxia with Data Quality · 3 apps, stage 1\]

DQ writes only to its own data; towards the source databases it only reads.

## Users and roles

DQ keeps its own users and roles, managed in DQ only. A user has one of two roles per project; administrators manage the whole app.

| Role | In DQ |
| --- | --- |
| Administrator (whole app) | Users, projects and who has which role in them; settings; audit log. Everything in every project |
| Data Steward (per project) | Manage the project's connections; create, edit, run and delete analyses; see and export the rows behind a figure; edit the project's patterns |
| Viewer (per project) | Open analyses, results and history; no run, no rows, no connections |

A studio Designer has no DQ access unless an administrator gives them a DQ account. Doing both jobs means two accounts for now, which the Ops Center integration will join.

The rows behind a figure are real source data, so only Data Stewards and administrators see them.

## Screens

DQ looks like the studio: a project picker and Explorer on the left, tabs on the right, one blue button per page, large screens only. The mockup shows each screen.

1. **Home** (per project): recent analyses, one line each: name, connection and table, last run, status, a data quality score (share of checked values that pass), last-14-runs squares as in the Ops Center.
2. **Explorer**: folders *Connections*, *Analyses* (with subfolders) and *Libraries > Patterns* (system patterns read-only, the project's copies editable). Move, New folder, Duplicate as in the studio.
3. **Connections** (a tab): the project's connections, one line each: name, form (known or generic JDBC), SQL flavour, host or URL, label, used by, last test. **New connection…** and the edit dialog:
   1. *Known database*: type, host, port, database, schema, user, password, label.
   2. *Generic JDBC*: JDBC URL, driver (from the studio's list), driver class, SQL flavour, user, password, label. Under the flavour: how many stage 1 indicators it covers, and which run in DQ instead.
   3. **Test connection** shows the database's product and version, and whether the user can write (a warning: profiling only needs to read).
4. **New column analysis** (a dialog, three steps):
   1. *Source*: connection, schema, table. The table list shows row counts where the database gives them.
   2. *Columns*: tick columns; each shows its type and nullability.
   3. *Indicators*: a grid, columns down, indicator groups across. Defaults by type. An indicator the connection's flavour can't run is greyed, with the reason on hover. Patterns are added per column from the library.
5. **Analysis editor** (a tab): the same three parts as panels, plus *Options*: a row filter (SQL WHERE), how many values frequency tables keep (default 20), and *Counts only* for sensitive columns (no values kept). **Run** is the blue button.
6. **Run**: progress per column and indicator, elapsed time, **Stop**. The SQL of each indicator can be opened and copied.
7. **Results** (in the same tab): a summary line (rows, columns, score, run time), then a card per column: the simple statistics as tiles with percentages; text lengths; min, quartiles, median and max as a box plot; top values and top patterns as bars; each pattern's match share with its non-matching count.
8. **Drill-down**: clicking a count (nulls, duplicates, a value, a pattern, non-matching rows) opens the first 100 rows behind it, fetched live, with the SQL used.
9. **History**: past runs of the analysis, newest first; picking one shows its results; *Compare with previous run* marks each figure that changed.
10. **Pattern library**: a pattern's regular expression per database, a description, and a tester (type values, see match or not).
11. **Administration** (administrators): *Users* (local accounts, enable, reset password), *Projects* (create, rename, archive; members and their role, Data Steward or Viewer), *Settings* (limits, retention), *Audit log*.

## Indicators and patterns

Stage 1 offers about 45 of tdq-studio-se's 84 system indicators, in six groups. Each comes from its `.definition` file: the SQL template per database (`__TABLE_NAME__`, `__COLUMN_NAMES__`, `__WHERE_CLAUSE__` filled in), with the generic SQL where no flavour exists. All of them have PostgreSQL and MySQL SQL (or generic SQL that both accept).

| Group | Indicators | Column types |
| --- | --- | --- |
| Simple statistics | Row count, Null count, Blank count, Default value count, Distinct count, Unique count, Duplicate count | All |
| Text statistics | Minimal, Maximal and Average length, each also with blanks, with nulls, and with both | Text |
| Summary statistics | Minimum, Maximum, Mean, Median, Lower quartile, Upper quartile, Inter-quartile range, Range, Sum | Numbers (Min and Max also dates) |
| Value frequency | Frequency table, Low frequency table | All |
| Pattern frequency | Pattern frequency, Pattern low frequency (letters as A/a, digits as 9) | Text |
| Date frequency | By year, quarter, month, week, with their low-frequency tables | Dates |
| Pattern matching | Regular expression matching, SQL pattern matching, against the pattern library | Text |

**Pattern library:** the 96 system patterns, in the folders tdq-studio-se uses: number 20, date 15, phone 14, address 10, text 18, internet 11, customer 5, currency 2, colour 1. Each keeps its regular expression per database. Projects can copy and edit them, or add their own.

Two gaps found while drawing the mockup: the library has no ISO country code pattern (the mockup shows it as a project pattern), and its Email Address pattern rejects top-level domains longer than 4 letters, such as .travel. System patterns stay as Talend wrote them; fixes go in project copies.

**Left for later:** Benford's law, phone number checks (Google's libphonenumber, in Java), Soundex, word patterns, East Asian patterns, semantic type discovery, and the multi-column, rule and match indicators (stages 2 and 3).

## How an analysis runs

Every indicator is a SELECT sent to the source database; DQ reads no table into memory except the few values that median and quartiles need where SQL can't give them.

1. The runner (in stage 1, inside the DQ server) reads the analysis's DQ connection, decrypts its password, loads its driver from the cache (fetching it from the studio the first time) and opens a **read-only** JDBC connection.
2. It fills each indicator's SQL template for the connection's flavour (or the generic SQL) and the column, adding the row filter. Pattern matching on a flavour with no regular expressions (SQL Server, DB2, generic SQL ...) reads the column's distinct values and checks them in Java.
3. It runs the queries, a few at a time (Administration > Settings, *Queries at a time per analysis*, default 4), each with a query timeout (default 5 minutes).
4. Results are saved as each query finishes, so the results page fills while the run goes on.
5. The run ends **Succeeded**, **Failed** (with the database's message per failed indicator; the others are kept) or **Stopped**.

**Limits:** one run per analysis at a time; at most a set number of runs on the DQ server at once (default 4; more wait their turn, as test runs do); a time limit per run (default 30 minutes). Drill-down and frequency queries add a row limit (`LIMIT` / `FETCH FIRST`).

## Results, history and export

DQ keeps figures, not data: each run stores its aggregates and the top values of frequency tables; rows behind a figure are fetched live on drill-down and never stored.

- **Analyses** are versioned items in `dq.db` (name, folder, project, connection, table, columns, indicators, options), with who changed them and when.
- **Runs** keep who, when, the analysis version, connection, row count, duration, status and the SQL used; **results** keep one value per column and indicator, and up to N values per frequency table (default 20).
- **Counts only** on a column keeps its frequency tables as counts with no values: for personal data.
- **History** keeps every run; Administration > Settings, *Keep runs for*, default 365 days.
- **Score:** the share of checked values that pass (not null, not blank, matching their patterns), per column and for the table. It is a first, simple measure; stage 2's rules refine it.
- **Export:** results as CSV (one line per column and indicator), and the drill-down rows as CSV (Designer and above).

## Databases and testing

Any database with a JDBC driver in the studio's list and a SQL flavour works, from DQ 0.2.0. How much of stage 1 a flavour runs in the database:

| Flavour | Stage 1 indicators | Pattern matching |
| --- | --- | --- |
| PostgreSQL, MySQL / MariaDB, Oracle | All, in the database | In the database |
| Snowflake, Teradata, Vertica, SAP HANA, Hive, BigQuery, Exasol | Most; the rest from the generic SQL | In the database |
| SQL Server, DB2, Informix, Sybase, Netezza, generic SQL | Most; the rest from the generic SQL | In DQ, on the distinct values |

Where a flavour's own SQL and the generic SQL both fail for an indicator, the test kit records it and the grid greys it for that flavour.

**Test kit** `tools/dq-test-kit` in the DQ repository:

- Uses `samples-postgres` and `samples-mysql` from the Talaxia Samples compose file; Oracle and SQL Server under its profile `commercial`; Snowflake with your trial account, as the Snowflake test kit does.
- Loads a `customers` table of 10,000 rows with planted faults: nulls, blanks, duplicate e-mails, badly formed e-mails and phone numbers, impossible dates, numbers stored as text.
- Creates a DQ project, connections (known and generic JDBC) and one analysis per database through the DQ API, runs them, and compares every figure with the expected values in a file (the planted counts).
- A short check by hand: the same table profiled in Talaxie Open Studio for Data Quality gives the same figures.

## Releases, later stages and open questions

**Releases** (DQ starts at 0.1.0):

| Release | Contents |
| --- | --- |
| DQ 0.1.0 | App and container, `dq.db` (SQLite), sign-in, Administration (users, projects and roles, settings, audit log), Explorer, connections (known and generic JDBC, flavours, Test connection, tables and columns browsed). Studio: the read-only drivers endpoint with the service token |
| DQ 0.2.0 | Column analysis: editor, run (runner in the DQ server), results, simple, text and summary statistics, value frequency; greyed indicators per flavour; test kit on PostgreSQL and MySQL |
| DQ 0.3.0 | Pattern frequency, date frequency, pattern matching (in the database, or in DQ for flavours without regular expressions) and the pattern library; drill-down; history and compare; CSV export; test kit on Oracle, SQL Server and Snowflake |

**Not in stage 1:** scheduled profiling, quality trends and alerts, business rules, table analyses (stage 2); match analysis, redundancy, correlation and functional dependency (stage 3); profiling files; the indicators left for later above; Talend's commercial DQ features (Data Prep, Stewardship, dictionary service).

**Open questions for you:**

None.

Answered 2026-11-24: DQ stands alone while it is a prototype (own users, Data Steward and Viewer roles, projects, all managed in DQ, not linked to the Ops Center); connections only in DQ, known or generic JDBC with a SQL flavour; drivers from the studio, managed in the Ops Center; everything DQ keeps in one SQLite file, dq.db, until the app moves out of prototype; an Administrator for the whole app, the first account made at start-up; the DQ server runs the SQL for now, behind a runner ready for DQ-only Job Engines; top values kept, with *Counts only*; the talaxia-data-quality repository is empty, so stage 1 starts there from scratch.
