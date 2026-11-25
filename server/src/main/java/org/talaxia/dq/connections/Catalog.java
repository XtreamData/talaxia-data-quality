package org.talaxia.dq.connections;

import java.util.List;
import java.util.Optional;

/**
 * The databases a connection can be made for, and the SQL flavours. A flavour picks each indicator's SQL template (the
 * flavour's own, else the generic SQL); flavours are named as in the tdq-studio-se indicator library ("language").
 * Drivers are the studio's: the same Maven coordinates as its "Start from a database" list.
 */
public final class Catalog {
    private Catalog() {}

    /**
     * A flavour: its library name (id), what users read, and whether the database matches regular expressions (else
     * Data Quality checks a column's distinct values itself, from DQ 0.3.0).
     */
    public record Flavour(String id, String label, boolean regex) {
    }

    /** A known database: host, port and database make the URL; driver and flavour are set. */
    public record Database(String id, String label, String flavour, int port, String urlTemplate, String driver, String driverClass,
            String databaseLabel) {
        public String url(String host, int port, String database) {
            return urlTemplate.replace("{host}", host).replace("{port}", String.valueOf(port)).replace("{database}", database);
        }
    }

    /** A generic JDBC connection to start from: the URL to fill in, the driver, its class, the flavour. */
    public record Preset(String id, String label, String url, String driver, String driverClass, String flavour) {
    }

    public static final List<Flavour> FLAVOURS = List.of(
            new Flavour("PostgreSQL", "PostgreSQL", true),
            new Flavour("MySQL", "MySQL / MariaDB", true),
            new Flavour("Oracle", "Oracle", true),
            new Flavour("Microsoft SQL Server", "Microsoft SQL Server", false),
            new Flavour("DB2", "IBM Db2", false),
            new Flavour("Snowflake", "Snowflake", true),
            new Flavour("Teradata", "Teradata", true),
            new Flavour("Vertica Database", "Vertica", true),
            new Flavour("HDB", "SAP HANA", true),
            new Flavour("Hive", "Hive", true),
            new Flavour("Google BigQuery", "Google BigQuery", true),
            new Flavour("EXASolution", "Exasol", true),
            new Flavour("Netezza", "Netezza", false),
            new Flavour("Informix", "Informix", false),
            new Flavour("Adaptive Server Enterprise | Sybase Adaptive Server IQ", "SAP ASE (Sybase)", false),
            new Flavour("SQLite", "SQLite", false),
            new Flavour("SQL", "Generic SQL", false));

    static final String PG = "org.postgresql:postgresql:42.7.11";
    static final String MYSQL = "com.mysql:mysql-connector-j:8.0.33";
    static final String MARIADB = "org.mariadb.jdbc:mariadb-java-client:3.4.1";
    static final String MSSQL = "com.microsoft.sqlserver:mssql-jdbc:12.6.1.jre11";
    static final String JTDS = "net.sourceforge.jtds:jtds:1.3.1";

    public static final List<Database> DATABASES = List.of(
            new Database("postgresql", "PostgreSQL", "PostgreSQL", 5432, "jdbc:postgresql://{host}:{port}/{database}", PG, "org.postgresql.Driver", "Database"),
            new Database("mysql", "MySQL", "MySQL", 3306, "jdbc:mysql://{host}:{port}/{database}", MYSQL, "com.mysql.cj.jdbc.Driver", "Database"),
            new Database("mariadb", "MariaDB", "MySQL", 3306, "jdbc:mariadb://{host}:{port}/{database}", MARIADB, "org.mariadb.jdbc.Driver", "Database"),
            new Database("oracle", "Oracle", "Oracle", 1521, "jdbc:oracle:thin:@//{host}:{port}/{database}", "com.oracle.database.jdbc:ojdbc8:19.3.0.0",
                    "oracle.jdbc.OracleDriver", "Service name"),
            new Database("mssql", "Microsoft SQL Server", "Microsoft SQL Server", 1433, "jdbc:sqlserver://{host}:{port};databaseName={database};encrypt=false",
                    MSSQL, "com.microsoft.sqlserver.jdbc.SQLServerDriver", "Database"),
            new Database("db2", "IBM Db2", "DB2", 50000, "jdbc:db2://{host}:{port}/{database}", "com.ibm.db2:jcc:11.5.9.0", "com.ibm.db2.jcc.DB2Driver", "Database"));

    public static final List<Preset> PRESETS = List.of(
            new Preset("snowflake", "Snowflake", "jdbc:snowflake://<account>.snowflakecomputing.com/?db=<database>&warehouse=<warehouse>",
                    "net.snowflake:snowflake-jdbc:3.13.30", "net.snowflake.client.jdbc.SnowflakeDriver", "Snowflake"),
            new Preset("redshift", "Amazon Redshift", "jdbc:redshift://<host>:5439/<database>", "com.amazon.redshift:redshift-jdbc42:2.1.0.29",
                    "com.amazon.redshift.jdbc.Driver", "PostgreSQL"),
            new Preset("teradata", "Teradata", "jdbc:teradata://<host>/DATABASE=<database>", "com.teradata.jdbc:terajdbc:20.00.00.24",
                    "com.teradata.jdbc.TeraDriver", "Teradata"),
            new Preset("vertica", "Vertica", "jdbc:vertica://<host>:5433/<database>", "com.vertica.jdbc:vertica-jdbc:24.1.0-0", "com.vertica.jdbc.Driver",
                    "Vertica Database"),
            new Preset("saphana", "SAP HANA", "jdbc:sap://<host>:30015", "com.sap.cloud.db.jdbc:ngdbc:2.20.11", "com.sap.db.jdbc.Driver", "HDB"),
            new Preset("exasol", "Exasol", "jdbc:exa:<host>:8563", "com.exasol:exasol-jdbc:7.1.20", "com.exasol.jdbc.EXADriver", "EXASolution"),
            new Preset("informix", "Informix", "jdbc:informix-sqli://<host>:9088/<database>:INFORMIXSERVER=<server>", "com.ibm.informix:jdbc:4.50.10",
                    "com.informix.jdbc.IfxDriver", "Informix"),
            new Preset("netezza", "Netezza", "jdbc:netezza://<host>:5480/<database>", "org.talend.libraries:nzjdbc:6.0.0", "org.netezza.Driver", "Netezza"),
            new Preset("sybase", "SAP ASE (Sybase)", "jdbc:jtds:sybase://<host>:5000/<database>", JTDS, "net.sourceforge.jtds.jdbc.Driver",
                    "Adaptive Server Enterprise | Sybase Adaptive Server IQ"),
            new Preset("jtds", "Microsoft SQL Server (jTDS)", "jdbc:jtds:sqlserver://<host>:1433/<database>", JTDS, "net.sourceforge.jtds.jdbc.Driver",
                    "Microsoft SQL Server"),
            new Preset("sqlite", "SQLite", "jdbc:sqlite:<file>", "org.xerial:sqlite-jdbc:3.46.1.3", "org.sqlite.JDBC", "SQLite"),
            new Preset("duckdb", "DuckDB", "jdbc:duckdb:<file>", "org.duckdb:duckdb_jdbc:2.0.0.1", "org.duckdb.DuckDBDriver", "SQL"),
            new Preset("h2", "H2", "jdbc:h2:<file or mem:name>", "com.h2database:h2:2.2.224", "org.h2.Driver", "SQL"));

    public static Optional<Database> database(String id) {
        return DATABASES.stream().filter(d -> d.id().equals(id)).findFirst();
    }

    public static Optional<Flavour> flavour(String id) {
        return FLAVOURS.stream().filter(f -> f.id().equals(id)).findFirst();
    }

    /** Every driver coordinate the lists name, once. */
    public static List<String> knownDrivers() {
        return java.util.stream.Stream.concat(DATABASES.stream().map(Database::driver), PRESETS.stream().map(Preset::driver)).distinct().sorted().toList();
    }
}
