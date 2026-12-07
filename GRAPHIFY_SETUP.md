# Graphify Configuration & Operations Guide — Kanishk Services HRM

Graphify is configured strictly as a **development-only codebase intelligence tool** for `D:\kanuishk\Backend`. It is **not** a runtime or Maven dependency (`pom.xml` has zero Graphify references) and operates completely independently of Spring Boot, Clerk, and Supabase.

---

## 1. Verified Environment Setup (Windows + Google Antigravity)

- **CLI Binary (pre-installed, verified without reinstalling):** `C:\Users\sampa\.local\bin\graphify.exe`
- **Project-Scoped Antigravity Integration (`.agents/`):**
  - Installed via official commands:
    ```powershell
    graphify install --platform antigravity --project
    graphify install --platform antigravity-windows --project
    ```
  - Files created in-repo:
    - `.agents/skills/graphify/SKILL.md` (Windows-native Antigravity skill + `references/`)
    - `.agents/rules/graphify.md` (always-on Antigravity graph-first rule)
    - `.agents/workflows/graphify.md` (`/graphify` workflow)
- **Git Hygiene:** `graphify-out/` is ignored in `.gitignore` so generated HTML/JSON artifacts never pollute commits.

---

## 2. Confidentiality & Indexing Exclusions (`.graphifyignore`)

All confidential, runtime-secret, export, and build files are excluded in [`.graphifyignore`](.graphifyignore):
- **Environment & confidential config:** `.env`, `.env.*` (except `.env.example`), `application-local.*`, `application-secret*.yml`, `*confidential*`
- **Credentials & keys:** `*.pem`, `*.key`, `*.crt`, `*.p12`, `*.jks`, `*.keystore`, `*secret*`, `*credential*`, `*password*`
- **Auth tokens & cloud credentials:** `*token*`, `*jwt*`, `*clerk*key*`, `*supabase*key*`, `*service_role*`
- **HR/payroll records & dumps:** `data/`, `exports/`, `dumps/`, `backups/`, `*.csv`, `*.tsv`, `*.xlsx`, `*.xls`, `*.parquet`, `*.sqlite`, `*.db`, `*.dump`, `*employee*record*`, `*employee*export*`, `*payroll*export*`
- **Build, temp & recursive artifacts:** `target/`, `build/`, `dist/`, `.mvn/`, `*.class`, `*.jar`, `*.log`, `*.tmp`, `graphify-out/`, `.agents/`

---

## 3. Knowledge Graph Outputs (`graphify-out/`)

Generated cleanly via `graphify update . --force` with **1,416 nodes**, **4,595 edges**, **77 communities**, **0 circular import dependencies**, and **0 secret/credential/PII leaks** (covering all analytics controllers, services, repositories, `MetricRegistry`, `DynamicGraphGenerationEngine`, DTOs, `ChartResponseBuilder`, Clerk authentication, `AnalyticsAccessGuard`, monitoring/cache components, and documentation):

| Artifact | Purpose |
| --- | --- |
| `graphify-out/graph.json` | Queryable GraphRAG knowledge graph (controllers, services, repositories, engine, registry, DTOs, security, cache, tests, docs) |
| `graphify-out/graph.html` | Interactive force-directed architecture graph (open in browser) |
| `graphify-out/GRAPH_TREE.html` | D3 v7 collapsible directory & symbol hierarchy tree |
| `graphify-out/callflow.html` | Mermaid-based architecture & call-flow diagrams (13 sections, 12 Mermaid diagrams, 11 call tables) |
| `graphify-out/GRAPH_REPORT.md` | Architectural summary, god nodes, community hubs, and surprising connections |

---

## 4. Commands to Regenerate, Update & Query the Graph

Run all commands from `D:\kanuishk\Backend`:

### Incremental Code Update (Zero LLM / Zero API Cost)
```powershell
graphify update .
```

### Full Clean Rebuild (After Major Refactors or Deletions)
```powershell
graphify update . --force
```

### Regenerate Architecture Tree & Call-Flow Visualizations
```powershell
graphify tree --graph graphify-out/graph.json --output graphify-out/GRAPH_TREE.html --label "Kanishk HRM Backend"
graphify export callflow-html --graph graphify-out/graph.json --output graphify-out/callflow.html
```

### Live Architecture Queries (Read-Only on `graphify-out/graph.json`)
```powershell
graphify god-nodes --top 15 --graph graphify-out/graph.json
graphify cycles --graph graphify-out/graph.json
graphify query "How does Clerk JWT authentication connect to EmployeeAnalyticsController?" --graph graphify-out/graph.json
graphify explain Security --graph graphify-out/graph.json
graphify affected Store --graph graphify-out/graph.json
```

### Optional: Watch Mode & Git Auto-Update Hooks
```powershell
# Auto-rebuild graph on file edits during active development
graphify watch .

# Optional: auto-update graph on git commit/checkout/merge
graphify hook install
graphify hook status
```

### Optional: Static SQL AST & Live PostgreSQL Schema Extraction
- **Static `.sql` AST indexing** (currently skipped because `tree_sitter_sql` is not installed in the `uv` tool environment):
  ```powershell
  uv tool install --with "graphifyy[sql]" graphifyy
  graphify update . --force
  ```
- **Live PostgreSQL schema graph** (maps tables, views, functions & FK relationships; pass DSN via environment variable only — never commit DSNs or passwords):
  ```powershell
  # Set $env:GRAPHIFY_PG_DSN in your local terminal session only (never in files)
  graphify extract . --code-only --postgres "$env:GRAPHIFY_PG_DSN"
  ```

### Optional: Antigravity MCP Server Entry (`~/.gemini/antigravity/mcp_config.json`)
```json
{
  "graphify": {
    "command": "uv",
    "args": ["run", "--with", "graphifyy", "--with", "mcp", "-m", "graphify.serve", "${workspace.path}/graphify-out/graph.json"]
  }
}
```
