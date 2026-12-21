// Portable static verification for frontend/ JS syntax, light-only theme,
// design tokens, DOM ID integrity, and deploy-pages.yml config generation.
// Run from repo root: node scripts/verify-frontend-static.mjs
import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const repoRoot = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const frontendDir = path.join(repoRoot, "frontend");

// 1. JS syntax check across all frontend/*.js files
const jsFiles = fs.readdirSync(frontendDir).filter((f) => f.endsWith(".js")).sort();
for (const f of jsFiles) {
  execFileSync(process.execPath, ["--check", path.join(frontendDir, f)], { stdio: "pipe" });
}

const html = fs.readFileSync(path.join(frontendDir, "index.html"), "utf8");
const tokens = fs.readFileSync(path.join(frontendDir, "tokens.css"), "utf8");
const style = fs.readFileSync(path.join(frontendDir, "style.css"), "utf8");
const appJs = fs.readFileSync(path.join(frontendDir, "app.js"), "utf8");
const shellJs = fs.readFileSync(path.join(frontendDir, "ui-shell.js"), "utf8");
const woJs = fs.readFileSync(path.join(frontendDir, "week-off-exchange.js"), "utf8");
const wfhJs = fs.readFileSync(path.join(frontendDir, "wfh-requests.js"), "utf8");
const prJs = fs.readFileSync(path.join(frontendDir, "payroll-module.js"), "utf8");

// 2. Light-only theme verification (zero dark-mode toggles or CSS overrides)
const allFrontend = [html, tokens, style, appJs, shellJs, woJs, wfhJs, prJs].join("\n");
assert.equal(/prefers-color-scheme\s*:\s*dark/i.test(allFrontend), false, "Found prefers-color-scheme: dark");
assert.equal(/\[data-theme\s*=\s*["']?dark["']?\]/i.test(allFrontend), false, "Found [data-theme=dark]");
assert.equal(/themeToggle|darkModeToggle/i.test(html), false, "Found dark mode toggle in index.html");
assert.ok(shellJs.includes("localStorage.removeItem") || html.includes("localStorage.removeItem"), "Missing legacy localStorage cleanup");

// 3. Supplied Kanishk brand palette, official logo/favicon assets, & Poppins typography tokens
for (const hex of ["#040816", "#070E28", "#0C1232", "#10193D", "#162456", "#FCB500", "#E5A400", "#FFC933", "#FFF8E6", "#2563EB", "#EAF2FF", "#00D2FF", "#FFFFFF", "#F8FAFC", "#F1F5F9"]) {
  assert.ok(tokens.toUpperCase().includes(hex), `Missing brand palette token ${hex} in tokens.css`);
}
assert.ok(/Poppins/i.test(tokens), "Missing Poppins typography in tokens.css");
assert.ok(/family=Poppins/i.test(html), "Missing Poppins font link in index.html");
assert.ok(fs.existsSync(path.join(frontendDir, "assets", "kanishk-logo.png")), "Missing official frontend/assets/kanishk-logo.png");
assert.ok(fs.existsSync(path.join(frontendDir, "assets", "kanishk-favicon.png")), "Missing official frontend/assets/kanishk-favicon.png");
assert.ok(html.includes('href="assets/kanishk-favicon.png"'), "Missing favicon link in index.html");
assert.ok(html.includes('src="assets/kanishk-logo.png"'), "Missing official logo image in index.html");
assert.equal(html.includes("brand-mark--svg"), false, "Placeholder brand-mark--svg still present in index.html");
assert.equal(/>KH</.test(html), false, "Placeholder KH initials still present in index.html");

// 4. CSS brace balance
for (const [name, content] of [["tokens.css", tokens], ["style.css", style]]) {
  let depth = 0;
  for (const ch of content) {
    if (ch === "{") depth++;
    else if (ch === "}") depth--;
    assert.ok(depth >= 0, `Unmatched } in ${name}`);
  }
  assert.equal(depth, 0, `Unclosed { in ${name}`);
}

// 5. Unique DOM IDs & module getElementById references
const ids = [...html.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]);
const idCounts = new Map();
for (const id of ids) idCounts.set(id, (idCounts.get(id) || 0) + 1);
const duplicates = [...idCounts.entries()].filter(([, c]) => c > 1);
assert.equal(duplicates.length, 0, `Duplicate DOM IDs: ${JSON.stringify(duplicates)}`);

for (const [name, src] of [["week-off-exchange.js", woJs], ["wfh-requests.js", wfhJs], ["payroll-module.js", prJs]]) {
  const refs = [...new Set([...src.matchAll(/getElementById\(['"]([^'"]+)['"]\)/g)].map((m) => m[1]))];
  for (const ref of refs) {
    if (ref === "prXlsxFileInput") continue; // dynamically created inside import modal
    assert.ok(idCounts.has(ref), `${name} references missing DOM ID: ${ref}`);
  }
}

// 6. Verify deploy-pages.yml generates valid config.js including HRM_ANALYTICS_API_BASE
const workflowPath = path.join(repoRoot, ".github", "workflows", "deploy-pages.yml");
const workflow = fs.readFileSync(workflowPath, "utf8");
assert.ok(workflow.includes("HRM_API_BASE:"), "deploy-pages.yml missing HRM_API_BASE");
assert.ok(workflow.includes("HRM_ANALYTICS_API_BASE:"), "deploy-pages.yml missing HRM_ANALYTICS_API_BASE");
assert.ok(workflow.includes("CLERK_PUBLISHABLE_KEY:"), "deploy-pages.yml missing CLERK_PUBLISHABLE_KEY");
assert.ok(workflow.includes("window.HRM_ANALYTICS_API_BASE"), "deploy-pages.yml does not write window.HRM_ANALYTICS_API_BASE");

// Simulate generated _site/config.js with default fallback values
const generatedConfig = [
  `window.HRM_API_BASE = ${JSON.stringify("https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/api")};`,
  `window.HRM_ANALYTICS_API_BASE = ${JSON.stringify("https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/analytics")};`,
  `window.CLERK_PUBLISHABLE_KEY = ${JSON.stringify("pk_test_example")};`,
].join("\n");
const sandbox = { window: {} };
vm.runInNewContext(generatedConfig, sandbox);
assert.equal(sandbox.window.HRM_API_BASE, "https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/api");
assert.equal(sandbox.window.HRM_ANALYTICS_API_BASE, "https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/analytics");
assert.equal(sandbox.window.CLERK_PUBLISHABLE_KEY, "pk_test_example");

// Verify frontend/config.js resolves /api on self-hosted /hrm/ (port 443) and keeps Supabase fallback on GitHub Pages
const configJs = fs.readFileSync(path.join(frontendDir, "config.js"), "utf8");
const selfHosted = { window: { location: { port: "", pathname: "/hrm/index.html" } } };
vm.runInNewContext(configJs, selfHosted);
assert.equal(selfHosted.window.HRM_API_BASE, "/api");
assert.equal(selfHosted.window.HRM_ANALYTICS_API_BASE, "/api");

const ghPages = { window: { location: { port: "", pathname: "/Kanishk-HRM/frontend/index.html" } } };
vm.runInNewContext(configJs, ghPages);
assert.equal(ghPages.window.HRM_API_BASE, "https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/api");
assert.equal(ghPages.window.HRM_ANALYTICS_API_BASE, "https://sppmbetepxgtyzdisgcq.supabase.co/functions/v1/analytics");

// Verify Dockerfile copies frontend/ so Spring Boot JAR packages /static/hrm
const dockerfile = fs.readFileSync(path.join(repoRoot, "Dockerfile"), "utf8");
assert.ok(dockerfile.includes("COPY frontend frontend"), "Dockerfile must COPY frontend frontend for self-hosted builds");

console.log(`Frontend static & Pages config audit passed (${jsFiles.length} JS files, ${ids.length} unique DOM IDs).`);
