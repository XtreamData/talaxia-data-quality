# Indicator definitions

The `.definition` files in this folder are copied unchanged from Talaxie Open Studio for Data Quality
(https://github.com/Talaxie/tdq-studio-se, `main/plugins/org.talend.dataprofiler.core/indicators/`, commit
38c7d24a7e769d3da4267542f29dcbc75d32a9d9, 28 May 2024). They were written by Talend and are licensed under the Apache
License, Version 2.0 (https://www.apache.org/licenses/LICENSE-2.0).

Data Quality reads each file's SQL templates (`sqlGenericExpression`, one per database `language`, `SQL` being the
generic one) and fills them in as tdq-studio-se does: `__TABLE_NAME__`, `__COLUMN_NAMES__`, `__WHERE_CLAUSE__`,
`__AND_WHERE_CLAUSE__`, `__GROUP_BY_ALIAS__`, `__LIMIT_ROW__`, `__LIMIT_OFFSET__`, `__LIMIT_ROW_PLUS_OFFSET__`. See
`org.talaxia.dq.analyses.Indicators`.

From Data Quality 0.3.0 also the pattern and date frequency and the pattern matching definitions, and the pattern
library: `../patterns/regex/` (from `main/plugins/org.talend.dataprofiler.core/patterns/`) and `../patterns/sql/` (from
`.../sql_like/`), copied unchanged from the same commit, under the same licence.
