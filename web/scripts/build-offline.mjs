import { bundleMetrics, checkBundle } from "./bundle-metrics.mjs";
import { createHash } from "node:crypto";
import { relative } from "node:path";
import { fileURLToPath } from "node:url";
import { readFile, readdir, writeFile } from "node:fs/promises";

const dist = new URL("../dist/", import.meta.url);
const distPath = fileURLToPath(dist);
const files = (await readdir(dist, { recursive: true, withFileTypes: true }))
  .filter((entry) => entry.isFile())
  .map((entry) => relative(distPath, `${entry.parentPath}/${entry.name}`))
  .filter((file) => file.startsWith("assets/") || ["index.html", "manifest.webmanifest", "icon-192.png", "icon-512.png"].includes(file))
  .sort();

await writeFile(new URL("version.json", dist), JSON.stringify({ version: process.env.QUINIO_VERSION ?? process.env.QUIRE_VERSION ?? "dev" }));
files.push("version.json");

const publicFiles = new Map(await Promise.all(files.map(async file => [file, await readFile(new URL(file, dist))])));
const metrics = bundleMetrics(publicFiles);
const budgets = JSON.parse(await readFile(new URL("../bundle-budgets.json", import.meta.url), "utf8"));
checkBundle(metrics, budgets);
await writeFile(new URL("bundle-metrics.json", dist), JSON.stringify(metrics, null, 2));
console.log(`Web budget: startup gzip ${metrics.startupJsGzipBytes} B; offline ${metrics.offlineBytes} B; fonts ${metrics.fontsBytes} B`);

const worker = await readFile(new URL("./service-worker.js", import.meta.url), "utf8");
const hash = createHash("sha256").update(worker);
for (const [file, bytes] of publicFiles) hash.update(file).update(bytes);
await writeFile(new URL("sw.js", dist), worker
  .replace("__BUILD_HASH__", hash.digest("hex"))
  .replace("__PUBLIC_PATHS__", JSON.stringify(files.map((file) => `/quire/${file}`))));
