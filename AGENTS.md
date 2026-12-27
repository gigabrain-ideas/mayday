Respect [PRODUCT](PRODUCT.md) and implement everything as guided by it.

On design matters that are not defined, first consult PRODUCT, then [Ztyle](https://izzardry.github.io/ztyle/#layout).

- Prefer standard libraries and pure implementations.
- Prefer Spring Boot definitions before any hand-rolled code.
- The software must be plug and play easily in a cloud environment, provisioned via terraform or helm charts or manually.
- Avoid comment bloat.
- User must be able to start and run the software on their machine.
- Performance is key. Optimize for speed.
- Use conventional commits. Full commit messages explain WHY something was done and use up to 10 bullet points to explain what was done. Linear history on main ONLY. Do not ever use the dreadful "ci(docker):" format. Instead, use "ci: something something docker"
- MAX 100 words in the PR descriptions, no bloat. Straight to the point and concise why + how.
- Omit lines that repeat what CI/CD or the development tools already show (test counts, passing builds, check results). They carry no information gain. Example to omit: "Tests: all 597 pass, and the Acme tests pass."
- ASD-STE100 for technical texts of any kind.
- DO NOT modify top level Markdown files without prior approval. Exception: README.md
- Keep the README.md on the top level short, up to date and start with the WHY of the product with its benefits, followed by an example workflow involving incident management with an agent, screenshots from the interface, and then installation / deployment instructions.
- Mermaid for diagrams.
- hexagonal architecture so the domain can be reconfigured and/or extended.
- Each section / domain must be fully documented in a concise manner as a sort of product brief (including positive and negative use-cases), so that the section can be completely deleted (as code) and regenerated / written anew with all the gained knowledge only using the product brief.
- Keep documentation up to date. If some 2 sources disagree, complete all the work you can complete before raising it; never forget to raise the question so disagreement is curbed early on.

## Tests

- Write contract tests. Always.
- A bug needs hard evidence: a test that fails. No failing test, no bug.
- Test the use cases: the business rules that a person or an agent uses. Do not test the code structure. Exception: `ArchitectureTest` checks the dependency rules of `docs/architecture.md`.
- The test suite is the manual of the product. A person who reads only the tests must learn what Mayday does and what it can do. Write each test so that you can show it to that person.
- Give each test a name that tells the use case: who does what, and what happens. Example: "a team lead revokes the runbook while the agent works and the agent cannot resolve the alert".
- Test each rule once, at the right level. The domain test checks the rule. The gRPC, HTTP, MCP and SCIM tests check mapping, status codes and access, and nothing more.
- A test must fail when its rule breaks. Before you keep a new test, break the line that it protects (flip a condition, move a limit, remove a call). Make sure that the test fails. Then undo the change.
- Test both sides of a limit: the last value that passes and the first value that fails. Check the result value. "No exception", "not null" or a count alone is not enough.
- Each guard has a test: access, scope, limit, validation, escaping. A guard with no test is a bug.
- Do not test configuration values, the framework, constants, test doubles or fixtures.
- Test each production adapter against a real server or a local fake server. A recording test double does not test the adapter.
- Do not use `@DirtiesContext`. The test context resets its state before each test. When you add state, add it to the reset.
- Do not add a context configuration for one test class. Put pure logic in a plain test class with no Spring.
- Do not use `Thread.sleep`. Use `eventually`.
- Test classes run in parallel processes. Do not change shared state that another test class reads, for example the Keycloak realm.
- Before you remove a test, show that other tests cover the same lines.

## Customer-facing pages (landing page in `site/`)

Consider Mayday a product offering. The landing page sells a guided evaluation.

- NEVER show internal names on customer-facing pages: decision record names or numbers (for example "ADR 0003"), "decision records", "product brief", repository files and paths (`PRODUCT.md`, `AGENTS.md`, `docs/…`), test class names, source file names, repository links. Name the capability in customer words; documents go to customers with the evaluation.
- Positive statements only. Never pair a statement with its negative ("X, not Y", "without X", with/without comparisons).
- No invented customers, testimonials, certifications, prices or SLAs.
- Calls to action is "Request a demo".
- `make site-check` enforces rules runs before every deploy. Do not weaken, bypass or shorten its list without prior approval.
