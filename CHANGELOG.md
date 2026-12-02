# Changelog

What changed in each version of Talaxia Data Quality. Versions follow semantic versioning: the middle number grows with
new features, the last with fixes only. Each version is a Git tag (`v0.1.0`); `scripts/update.sh 0.1.0` installs it.

## 0.7.0 (2026-12-02)

Business rules and table analysis: the first release of stage 2.

- **Libraries › Business rules**: two libraries. The **installation's rules** are shared by every project and changed
  by Administrators (also through `/api/admin/rules`); each **project's rules** by its Data Stewards. A project rule
  can start as a copy of an installation rule. A rule has a name, a folder, a description, a **criticality** from 1 to
  5, and a **condition**: one SQL condition in the database's own SQL, with the table's column names (no `;`, no
  comments).
- **Joins**: a rule can join a second table of the same connection on paired columns, and its condition can use its
  columns as `b.…`: orders whose customer is active. One query, in the database. A project rule can also join a table
  on **another connection**: there it checks only that a matching row exists, as redundancy does (both tables' keys
  read, at most 200,000).
- **Try it** counts the rows of a table that meet a rule, saved or not, with a row filter, and shows the first five
  that fail it.
- **New analysis › Business rules**: a table, a row filter (Options) and rules from both libraries. Per rule its rows,
  the rows that meet it and the rows that **fail** it; a row fails when the condition is false or unknown (a null in
  it). The **score** is the share of rows that meet all the rules; each rule has its own. The rows failing a rule, or
  any rule, open as for any figure, fetched live (Data Stewards). A rule used by an analysis can't be deleted.
- Database: the analyses table is rebuilt once (migration V8) so new kinds need no further migration; the server does
  it on its first start, keeping every analysis and run.
- Test kit: `expected/rules.json` holds five rules on `customers` and `orders` (one an installation rule, two joining
  `customers`). `run.py` makes them in the libraries, runs *Customer rules* and *Order rules* on each database and a
  rule across connections, and checks every figure and the failing rows.

## 0.6.0 (2026-11-26)

Correlation analysis: how columns vary together. The last kind of stage 3.

- **New analysis › Correlation**: the table, then its correlations, from tdq-studio-se's column set correlations:
  - **Numeric**: per group of one or more columns, its rows and the minimum, average and maximum of a number.
  - **Date**: per group, its rows and its first and last date.
  - **Nominal**: the combinations of two or more columns and their rows; for two columns also a grid of the 10 most
    frequent values of each, as a share of each row.
- One GROUP BY per correlation, in the database. Each keeps the groups with the most rows (Options › *Groups kept*,
  default 20); *Counts only* per correlation keeps their figures, not their values.
- **Results**: the correlations on the left; on the right the groups, with the whole table's figures above them.
  Numeric groups show a bar from minimum to maximum with the average marked; date groups a span from first to last;
  nominal groups their share of the rows, and the grid. Each group opens its rows, fetched live (Data Stewards). No
  score: a correlation describes, and finds the groups that sit oddly.
- Test kit: `orders` gets `country` (its customer's), with US orders spending six times as much and returned orders
  stopping in June 2025. `run.py` checks amount by country, order date by status and status × country with its grid on
  each database. Load the sample databases again: `docker compose down -v && docker compose up -d`.

## 0.5.0 (2026-11-25)

Match analysis: rows of one table that describe the same thing.

- **New analysis › Match analysis**: the table, its key columns (the primary key is suggested; they fetch a group's rows
  again), the columns to compare and a date of change. Data Quality proposes a blocking key and a first rule; the
  **Matching** tab sets them:
  - **Blocking key**: only rows with the same key are compared. Parts of a column and a function (exact, lower case
    trimmed, first or last n characters, or a phonetic code), joined. A chart of block sizes on the first 10,000 rows.
  - **Match rules**: columns, each with a function, a weight and how nulls compare (match nothing, nulls, anything); a
    match threshold and a confident threshold. A pair matches when any rule does; below confident it is to review.
  - **Try it**: the rules, saved or not, on the first 1,000 rows: the pairs near the threshold, matched or not, with their
    values and each column's similarity.
- **Matching functions**: every similarity of Apache Commons Text (Levenshtein, Jaro-Winkler, Jaccard, cosine on words,
  Hamming, longest common subsequence, fuzzy score) and every phonetic encoder of Apache Commons Codec (Soundex,
  Refined Soundex, Metaphone, Double Metaphone, Caverphone 1 and 2, Cologne, NYSIIS, match rating approach,
  Daitch-Mokotoff, Beider-Morse), with Data Quality's exact, Jaro and q-grams. Each says its library.
- **The run** reads the key, blocking, compared and date columns of at most 200,000 rows (Settings › *Rows matched at
  most* can set fewer; a sample of every nth row, or a row filter, for larger tables), compares each block of at most
  *Rows per block at most* rows (1,000; larger blocks are reported, not compared) and joins matched pairs into groups.
  It keeps the figures and each group's key values and pairs, never the other values. 198,000 rows: about a minute in
  the server's 512 MB.
- **Results**: score (rows not in a group), rows read, rows in groups, groups, groups to review, a chart of group sizes;
  the groups, largest first or to review, found by key; a group's rows fetched live by key (Data Stewards), its
  suggested master (the most complete row, the most recent by the date of change) and its pairs to review with the
  columns that differ. Data Quality only reads: it never merges or deletes.
- Columns show which are the table's primary key.
- Test kit: a third table `contacts` (3,000 rows: 300 near-duplicates, 60 exact copies, 40 near-misses). `run.py`
  checks the match analysis on each database: at least 95 % of the planted duplicate pairs found (97.8 %), at most 2 %
  of rows in a wrong group (0.37 %). Load the sample databases again: `docker compose down -v && docker compose up -d`.

## 0.4.0 (2026-11-25)

Kinds of analysis: redundancy and functional dependency.

- **New analysis starts with the kind**: column analysis, redundancy, functional dependency (match analysis comes in
  0.5.0, correlation in 0.6.0). The Explorer shows each analysis's kind by its icon.
- **Redundancy**: the key values of table A looked for in table B (orphans), and back (B in A), as tdq-studio-se's Row
  Comparison. Key columns of A are paired with columns of B, in order; rows with a null in the key are counted apart.
  The score is the share of A's rows found in B (B in A only when that is the one direction run). Both tables on one
  connection: one query per direction, in the database. Table B on another connection: Data Quality reads both tables'
  keys (at most 200,000 distinct keys each) and compares them itself; numbers compare by value (`10` and `10.00`).
  Results: both directions with found, not found and null key, and the rows behind not found and null key.
- **Functional dependency**: does a column decide another (each postal code one city)? Strength = distinct determinant
  values ÷ distinct pairs; the score is the mean strength. Results per dependency: strength, values in conflict, rows in
  conflict, rows skipped (a null in either column, unless nulls count as values), the largest conflicts (as many as
  *Conflicts kept*) with their dependent values and rows, and the rows of one conflict or of all.
- Test kit: a second table `orders` (30,000 rows: 150 orders of customers that don't exist, 20 without a customer, 400
  customers without an order) and a planted dependency in `customers` (postal code → city, 40 postal codes with a
  second city). `run.py` checks both kinds on each database and redundancy across them (orders on PostgreSQL, customers
  on MySQL). The sample databases must be loaded again: `docker compose down -v && docker compose up -d`.
- CI builds both Docker images as an install does (`docker compose build`), starts them together and checks that the
  server answers through the web app and that both report the version in `VERSION`.

## 0.3.0 (2026-11-25)

Patterns, dates, the rows behind a figure, and comparing runs.

- **Pattern frequency** (text): the most and least frequent shapes of the values, letters as `a` / `A` and digits as
  `9`, with tdq-studio-se's character mapping (TRANSLATE, or REPLACE on MySQL).
- **Date frequency** (dates): values per year, quarter, month and ISO week, most and least frequent.
- **Pattern library** (Explorer > Libraries > Patterns): the 85 system patterns of tdq-studio-se, read-only, by folder,
  with their expression per database and a tester (*Try it*); each project's own patterns: new, or copied from a system
  one and changed (*Copy to … patterns*), changed and deleted (not while an analysis uses them).
- **Pattern matching**: patterns chosen per text column (Indicators › Pattern matching). Regular expressions run in the
  database where its flavour has them, with the template for the database's version (MySQL 8: `REGEXP_LIKE`); otherwise
  Data Quality checks the column's distinct values itself. SQL LIKE patterns run in the database. The results show each
  pattern's match share and the values that don't match; they count in the score.
- **The rows behind a figure** (Data Stewards): a click on a count opens the first 100 rows behind it, fetched live
  with the run's analysis version and row filter, never stored, with the SQL used; profiled columns or all, a filter,
  leading and trailing spaces marked. The audit log records the look (`rows.viewed`), not the values.
- **History: compare two runs**, figure by figure, only the changed ones or all, red for worse and green for better.
- Indicator templates are chosen by the database's version where the library has several (MySQL 8, Oracle 10).
- Score: a column's values pass when not null, not blank and matching one of its patterns.
- Test kit: pattern and date frequency, five patterns (four system, one made in the project) and five drill-downs
  checked; 278 figures per database, all matching on PostgreSQL 16 and MySQL 8.0.

## 0.2.1 (2026-11-25)

- **Results**: the table's columns are listed on the left, in the table's order, each with its data type and score;
  the results of the column picked show on the right, one column at a time (the first when the page opens). The
  weakest column in the summary row opens that column.
- **Home**: the last 14 runs fit the analyses table (names, connections and tables wrap).
- Result tiles are a little wider, so large numbers stay on one line.

## 0.2.0 (2026-11-25)

Column analysis: profiling the columns of a table.

- **New analysis…** (Data Stewards): a connection, a schema and a table, the columns, and their indicators in a grid,
  columns down and indicator groups across, defaults by type. *Create*, or *Create and run*.
- **Indicators** from the tdq-studio-se library, each with its SQL per database flavour (the generic SQL where a flavour
  has none): simple statistics (row, null, blank, default value, distinct, unique, duplicate count), text statistics
  (minimal, maximal and average length, with and without blanks and nulls), summary statistics (minimum, maximum, mean,
  median, quartiles, inter-quartile range, range, sum), value frequency (top and least frequent values). An indicator a
  flavour can't run is greyed, with the reason.
- **The analysis** in a page with tabs: *Results*, *Source and columns*, *Indicators*, *Options* (name, folder, row
  filter, values kept, Duplicate, Delete) and *History*. Every save is a new version; runs name the version they ran.
  *Counts only* per column keeps frequency tables without values, for personal data.
- **Runs** from the Data Quality server through a runner interface (DQ-only Job Engines can take over later): read-only
  connections, a few queries at a time, query timeout, run time limit, runs at once, one run per analysis at a time,
  **Stop**. Results fill in while the run goes on; a failed indicator keeps the database's message and the run its
  other figures.
- **Results**: table score, rows, queries, run time, weakest column; a card per column with tiles, text lengths, a box
  plot, top and least frequent values, and the SQL of each figure. **Score**: the share of checked values that are not
  null and not blank.
- **Home** lists the project's analyses with their last run, status, run time, score and last 14 runs; the Explorer
  shows them in their folders.
- A connection used by analyses can't be deleted; the connections list says how many use it.
- **Test kit** (`tools/dq-test-kit`): the sample table `customers`, 10,000 rows with planted faults, for PostgreSQL and
  MySQL (Docker Compose, on the `talaxia` network), and `run.py`, which profiles it through the API and compares all 234
  figures with the expected ones. Checked on PostgreSQL 16 and MySQL 8.0.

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
