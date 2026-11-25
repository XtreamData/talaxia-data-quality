> Kept from the session of 2026-11-24, before the decisions in [spec-stage1.md](spec-stage1.md). Where they differ,
> the spec wins: Data Quality is a separate app that stands alone while it is a prototype (own users, projects, SQLite
> storage, runs from the DQ server), not a new item type in the studio.

# Talaxie Open Studio for Data Quality (DeiLinkEtl/tdq-studio-se): assessment for Talaxia

Read 2026-11-24 from a shallow clone of https://github.com/DeiLinkEtl/tdq-studio-se (master 38c7d24, 28 May 2024).

## What it is
- The source of **Talend Open Studio for Data Quality** ("Data Profiler", product code TOP), rebranded Talaxie. It is the
  same commit as Talaxie/tdq-studio-se `master`; Talaxie's `develop` branch is newer (17 Mar 2026, wording changes, 112 files).
  DeiLinkEtl's copy has had no commits since May 2024.
- A desktop **Eclipse RCP** application: 24 plugins, about 1,800 Java files (≈490,000 lines with generated EMF code). It
  does not run alone: it needs tcommon-studio-se (Eclipse platform, repository, metadata) like the DI studio.
- Licences: Talend code Apache 2.0 (product licence file); SQL Explorer plugin LGPL; Nebula grid EPL. The algorithm
  libraries (org.talend.dataquality:dataquality-common, -statistics, -record-linkage, -semantic ...) are Apache 2.0 jars on
  Talend's repository (talend-update.talend.com, still updated: dataquality-common 9.2.18, Nov 2026), not on Maven Central.

## What it does
Data profiling and data quality analysis of databases and delimited files, results stored as items of a Talend project:
- **Overview analyses**: connection, catalog, schema (tables, rows, keys, indexes).
- **Column analysis** with indicators: simple statistics (rows, nulls, blanks, distinct, unique, duplicates), text
  statistics (lengths), summary statistics (min, max, mean, median, quartiles), value and pattern frequency, Benford,
  phone numbers, Soundex, regular-expression and SQL patterns matching, semantic type discovery.
- **Table / column-set analysis** with business rules (SQL WHERE rules), **redundancy** (column content in another
  table), **correlation** and **functional dependency** analyses.
- **Match analysis** (record linkage: blocking keys, Jaro-Winkler, Levenshtein, survivorship) to find duplicates.
- **Libraries**: 84 system indicators, 96 patterns (address, date, phone, internet, number ...), DQ rules; editable copies.
- Execution: most indicators are **SQL pushed to the database**, one SQL per database flavour (Oracle, PostgreSQL, DB2,
  MySQL, SQL Server, Teradata, Snowflake, Hive, Netezza, Informix, Sybase, SAP HANA, SQLite, Vertica, BigQuery ...), or
  Java in memory on samples; charts (JFreeChart), drill-down to rows, a SQL editor (SQL Explorer).

## Feasibility for Talaxia
- **Porting the desktop application: not feasible.** The UI is SWT/JFace (≈800 files in the core plugin), the engine is
  tied to Eclipse jobs, EMF/CWM models and the Eclipse workspace; it would mean running Eclipse headless on the server,
  as the code generator does, but for an interactive product. No other open project keeps it alive (Talend archived
  it; Talaxie keeps it building).
- **Building a Talaxia Data Quality module that reuses its knowledge: feasible**, in stages, on what Talaxia already has
  (database connections and metadata browsing, the build service, Job Engines, items with versions, the Ops Center):
  1. **Column profiling** of a database table: choose a connection and columns, pick indicators, run, see results and
     charts. Reuse the 84 indicator definitions (their SQL per database flavour, the same template style as the SQL
     templates of 0.42.0) and the 96 patterns. Analyses saved as a new item type.
  2. **Table analysis with business rules**, pattern and rule libraries editable in the Explorer (as SQL Templates),
     scheduled profiling in the Ops Center with history (quality trends) and alerts.
  3. **Match analysis** with Talend's record-linkage library (Apache 2.0), and redundancy / functional dependency.
- Risks: the DQ libraries live only on Talend's repository (bundle them in a package, as GeoTools); the semantic
  library needs its dictionaries; result storage and charts are new work; the commercial Talend DQ features (Data Prep,
  Stewardship, Dictionary service) are not in this code.
