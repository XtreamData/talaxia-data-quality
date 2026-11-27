# Data Quality test kit

Three sample tables, on PostgreSQL and MySQL, and a script that analyses them through Data Quality and checks every
figure. Use it to try Data Quality, and to check a release: the figures must not change.

## The sample table: `customers`

10,000 customers in 14 columns, made by `generate.py` from a fixed seed (the same rows every time), with faults planted
on purpose:

| Column | Type | Planted |
|---|---|---|
| `customer_id` | integer, key | none: every value unique |
| `first_name` | text | 50 nulls; names with å, ö, ø, ü |
| `last_name` | text, not null | 40 values with leading or trailing spaces |
| `email` | text | 212 nulls, 38 blanks (`''`, `' '`, `'   '`), 300 rows reusing another row's address, 120 badly formed (`name(at)x.com`, `name@x`, `@x.com`, `a@@x.com`, a space before `@`, all capitals); one domain is `.travel` |
| `phone` | text | 1,020 nulls, 64 blanks, five formats (`+46 70 123 45 67`, `070-123 45 67`, `(070) 123-4567` ...), 80 that are no phone number (`n/a`, `123`, `070-ABC 12 34`) |
| `birth_date` | date | 540 nulls, 96 at the placeholder `1900-01-01`, 24 in the future (2027, `2031-05-14`) |
| `country` | char(2) | 330 nulls; `UK` (not an ISO code) 40, `se` in lower case 25, `XX` 10 |
| `city` | text | 578 nulls; decided by `postal_code`, except 40 postal codes with a second city on one row (`HELSINKI`, `Stavanger ` with a trailing space, or another city) |
| `postal_code` | text | 300 nulls, 90 odd ones (`ABC`, `N/A`, `114 55 Stockholm`) |
| `annual_spend` | decimal(12,2) | 124 nulls, 30 zeros, one negative (`-120.00`), one far above the rest (`48,900.00`) |
| `loyalty_points` | integer, default 0 | 1,800 at the default 0 |
| `credit_limit` | text | numbers kept as text: 400 nulls, 25 blanks, 210 not numbers (`5,000`, `10 000`, `5000 SEK`, `n/a`, `1e4`) |
| `status` | text, default `active` | values that differ by case (`Active`, `ACTIVE`: 70) or a trailing space (`active `: 18) |
| `created_at` | timestamp | none |

`expected/customers.json` holds every figure Data Quality's indicators must give for every column: counts, lengths,
minimum, maximum, mean, median, quartiles, the top and bottom 20 values, shapes (pattern frequency) and dates (year,
quarter, month, ISO week), and the matches of five patterns: Email Address and Email Gmail from Google (SQL LIKE) on
`email`, Phone Number on `phone`, DE Postleitzahl on `postal_code` (system patterns), and *ISO country code*
(`^[A-Z]{2}$`) on `country`, which `run.py` makes as a project pattern. They are computed by `generate.py` from the
rows, following the SQL of the indicator library: for example `NULL` counts as one value for distinct, unique and
duplicate counts, as `SELECT DISTINCT` and `GROUP BY` do.

The MySQL table uses the collation `utf8mb4_0900_bin`, so MySQL compares text as PostgreSQL does and both give the same
figures. With MySQL's default collation, `Active`, `ACTIVE` and `active` would count as one value.

## The second table: `orders` (0.4.0)

30,000 orders (`order_id`, `customer_id`, `order_date`, `status`, `amount`, `country`) for redundancy and correlation
analyses, without a foreign key: 150 orders name a customer that doesn't exist (10001 and up), 20 have no customer, and
400 customers have no order. `country` is the customer's (none for an unknown customer); orders from the US spend six
times as much as the others, and returned orders stop at the end of June 2025. `expected/correlations.json` holds the
figures of amount by country, order date by status, and status × country with its grid. `expected/relations.json` holds the figures of the redundancy analysis orders → customers (both ways) and of the
dependency analysis of `customers` (postal_code → city, customer_id → email), with its 20 largest conflicts.

## The third table: `contacts` (0.5.0)

3,000 contacts of a CRM import (`contact_id`, `first_name`, `last_name`, `email`, `phone`, `street`, `postal_code`,
`city`, `birth_date`, `updated_at`) for match analyses: 2,640 people, of whom 300 have a near-duplicate (a typo in a
name, another e-mail domain, first and last name swapped, names in capitals with the phone written another way, a
missing e-mail, a shortened street), 60 an exact copy, and 40 rows are near-misses: another person who looks alike (a
relative at the same address, a namesake in the same postal code). `expected/contacts.json` says which person each row
is. The kit's match analysis blocks on `postal_code` with two rules (*person*: names, birth date, e-mail; *contact*:
e-mail, birth date, phone) and must find at least 95 % of the pairs of one person's rows, with at most 2 % of the rows
in a group with another person.

## Business rules (0.7.0)

`expected/rules.json` holds five rules and what they find. On `customers`: *Known status* (an installation rule,
`status IN ('active', 'inactive', 'blocked')`, 88 rows fail), *Born before 2027* (564 fail) and *E-mail has an @*
(295 fail); 9,069 of the 10,000 customers meet all three. On `orders`, joined to `customers` on `customer_id`:
*Customer exists* (170 fail: the 150 unknown customers and the 20 orders without one) and *Customer is active*
(`b.status = 'active'`, 3,452 fail); 26,548 of the 30,000 orders meet both.

## Start the sample databases

They join the studio's Docker network, so the studio must be installed:

```
cd ~/talaxia-data-quality/tools/dq-test-kit
docker compose up -d
```

- PostgreSQL 16: `dq-samples-postgres:5432` on the `talaxia` network (from the server: `127.0.0.1:55432`)
- MySQL 8.4: `dq-samples-mysql:3306` (from the server: `127.0.0.1:53306`)
- database `samples`, read-only user `dq_reader`, password `dq_reader`

In Data Quality, a connection to either is a *Known database* with host `dq-samples-postgres` (or `dq-samples-mysql`),
database `samples`, user `dq_reader`. `docker compose down -v` removes them and their data.

## Run the kit

```
python3 run.py --password '<the Data Quality admin password>'
```

It signs in to Data Quality (`--url`, default `http://localhost:8090`), makes the project *DQ test kit* (or reuses it),
a connection to each database, the project pattern *ISO country code*, an analysis *Customers on postgres* /
*Customers on mysql* of all 14 columns with every indicator that applies and the five patterns, runs them, compares the
figures, and checks the rows behind five of them (nulls, blanks, the default value, the e-mails that don't match, a
country value). Then, on each database, the redundancy analysis *Orders to customers* and the dependency analysis
*Customer dependencies*, with the rows behind them; and, with both databases, *Orders on postgres to customers on
mysql* (table B on another connection). The kit's rules are made in the libraries (the installation rule through the
admin path) and checked by the table analyses *Customer rules on …* and *Order rules on …*, with the rows failing the
first rule; *Order rules across connections* checks a rule whose joined table is on the other database:

```
Project DQ test kit (1) on http://localhost:8090
  postgres: PostgreSQL 16.15
  postgres: run 8 SUCCEEDED in 1.0 s, 268 queries, score 93.8 %
  postgres: all 278 figures match
  Orders to customers on postgres: run 9 SUCCEEDED in 0.0 s, score 99.43 %
  Customer dependencies on postgres: run 10 SUCCEEDED in 0.1 s, score 99.7745 %
  postgres redundancy and dependency: all 50 figures match
  mysql: MySQL 8.0.46
  mysql: run 11 SUCCEEDED in 1.5 s, 268 queries, score 93.8 %
  mysql: all 278 figures match
  Orders to customers on mysql: run 12 SUCCEEDED in 0.1 s, score 99.43 %
  Customer dependencies on mysql: run 13 SUCCEEDED in 0.2 s, score 99.7745 %
  mysql redundancy and dependency: all 50 figures match
  Orders on postgres to customers on mysql: run 14 SUCCEEDED in 0.1 s, score 99.43 %
  Contacts duplicates on postgres: run 22 SUCCEEDED in 0.1 s, 350 groups, 707 rows in groups, 31 to review
  Contacts duplicates on postgres: recall 97.8% (358 of 366 pairs), rows in a wrong group 11 (0.37%)
  postgres matching: all 4 figures match
  Orders correlations on postgres: run 34 SUCCEEDED in 0.1 s, 13 queries
  postgres correlations: all 56 figures match
  Customer rules on postgres: run 46 SUCCEEDED in 0.0 s, score 90.69 %
  Order rules on postgres: run 47 SUCCEEDED in 1.8 s, score 88.49 %
  postgres business rules: all 21 figures match
  ...
  across connections: all 13 figures match
  Order rules across connections: run 56 SUCCEEDED in 0.1 s, score 99.43 %
  rules across connections: all 6 figures match
```

The databases load `sql/` only when their volume is empty: after an update of the kit, load them again with
`docker compose down -v && docker compose up -d`.

It exits with 1 when a figure differs and lists them. `--databases postgres` runs one only; `--pg-host`, `--pg-port`,
`--mysql-host`, `--mysql-port` point to other copies of the table.

## Change the table

Edit `generate.py`, run it (`python3 generate.py`), and commit the files it writes (`sql/` and `expected/`). Then load
the databases again (`docker compose down -v && docker compose up -d`).
