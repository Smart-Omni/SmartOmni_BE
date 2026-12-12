@AGENTS.md

## Terminology: never write "staff"

The tenant operator role is **Manager** (`MANAGER` in Java, API and JWT; `manager` in PostgreSQL). Flyway V29 renamed the role and V40 renamed the matching `order_change_source` label.

- Do not use the word "staff" (any case: `staff`, `Staff`, `STAFF`, `staffs`) in new code, identifiers, enum values, API fields, migrations, comments, log or error messages, tests, specs, docs or commit messages. Write "Manager" for that role. When you mean every role that runs a shop (tenant admin and manager), write "tenant operator".
- Vietnamese text follows the same rule: write "Manager", not "nhân viên".
- Leave the old word only where it must match a legacy value: applied Flyway migrations (never edit them), the legacy-role rejection in `JwtAuthenticationFilter`, and the tests that prove an old `STAFF` role or token is rejected.
- When you touch a file that still says "staff" outside those cases, rename it to Manager in the same change.
