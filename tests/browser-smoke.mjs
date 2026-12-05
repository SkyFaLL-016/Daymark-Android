import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { chromium } from "playwright-core";

const root = fileURLToPath(new URL("../www/", import.meta.url));
const mime = { ".html": "text/html", ".mjs": "text/javascript", ".js": "text/javascript",
    ".css": "text/css", ".svg": "image/svg+xml", ".woff2": "font/woff2" };

async function fixture(browser, width) {
    const server = createServer(async (req, res) => {
        const path = new URL(req.url, "http://localhost").pathname;
        const file = resolve(root, "." + (path === "/" ? "/index.html" : path));
        if (!file.startsWith(resolve(root) + sep)) {
            res.writeHead(400).end();
            return;
        }
        try {
            res.writeHead(200, { "Content-Type": mime[extname(file)] || "application/octet-stream" });
            res.end(await readFile(file));
        } catch {
            res.end();
        }
    });
    await new Promise((resolve, reject) => {
        server.once("error", reject);
        server.listen(0, "127.0.0.1", resolve);
    });
    const origin = "http://127.0.0.1:" + server.address().port;
    const page = await browser.newPage({ viewport: { width, height: 900 } });
    page.setDefaultTimeout(8000);
    const errors = [];
    const external = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("request", (request) => {
        if (!request.url().startsWith(origin)) external.push(request.url());
    });
    await page.addInitScript(() => {
        let generation = 1;
        let change = 1;
        let signedIn = true;
        let pending = 0;
        let rows = [
            { id: "preferences", kind: "preferences", fields: { full_name: "Test Owner", theme: "stone",
                density: "default", timezone: "UTC", timezone_mode: "manual", week_start: "monday", date_format: "iso" } },
            { id: "p1", kind: "project", fields: { name: "Fixture project" } },
            { id: "t1", kind: "task", fields: { title: "First task", priority: "High", project_id: "p1", completed: false } },
        ];
        window.Capacitor = { Plugins: {
            DaymarkWorkspace: {
                snapshot: async () => ({ signed_in: signedIn, generation, change, online: false, records: rows,
                    pending, conflicts: [], sync: { ready: true, status: "" } }),
                heartbeat: async () => ({ change, online: false }),
                edit: async (intent) => {
                    if (intent.generation !== generation) throw new Error("stale fixture account");
                    const record = rows.find((row) => row.id === intent.id);
                    if (intent.action === "create") rows.push({ id: "local-" + change, kind: intent.kind, fields: intent.fields });
                    else if (intent.action === "delete") rows = rows.filter((row) => row !== record);
                    else Object.assign(record.fields, intent.fields);
                    change++;
                    pending++;
                },
                signOut: async () => { generation++; change++; signedIn = false; rows = []; },
                sync: async () => {},
            },
            App: { addListener: async () => {} }, DaymarkBars: { setColors: async () => {} },
        } };
    });
    await page.goto(origin);
    await page.getByRole("heading", { name: "A little progress goes a long way." }).waitFor();
    return { page, errors, external, close: async () => {
        await page.context().close();
        await new Promise((resolve) => server.close(resolve));
    } };
}

test("bundled Android workspace renders all views and performs offline edits", async () => {
    const browser = await chromium.launch({ executablePath: process.env.DAYMARK_BROWSER_BINARY, headless: true });
    try {
        const desk = await fixture(browser, 1200);
        try {
            const { page } = desk;
            await page.context().setOffline(true);
            await page.getByRole("button", { name: "Offline", exact: true }).waitFor();
            await page.getByRole("link", { name: "My Tasks", exact: true }).click();
            await page.getByRole("heading", { name: "My Tasks." }).waitFor();
            await page.getByRole("button", { name: "Add task", exact: true }).click();
            await page.getByLabel("Task title", { exact: true }).fill("Offline task");
            await page.getByRole("button", { name: "Create task" }).click();
            const task = page.locator(".task-item").filter({ hasText: "Offline task" });
            await task.waitFor();
            await task.getByRole("button", { name: "Mark complete" }).click();
            await task.getByRole("button", { name: "Mark pending" }).waitFor();
            await page.getByRole("link", { name: "Calendar", exact: true }).click();
            await page.getByRole("heading", { name: "Calendar." }).waitFor();
            await page.locator(".calendar-day").first().waitFor();
            await page.getByRole("link", { name: "Projects", exact: true }).click();
            await page.locator("#view").getByText("Fixture project", { exact: true }).waitFor();
            await page.getByRole("link", { name: "Notes", exact: true }).click();
            await page.getByRole("button", { name: "New Note" }).click();
            await page.getByLabel("Title", { exact: true }).fill("Safe text");
            await page.getByLabel("Content").fill("<img src=x onerror=alert(1)> " + "long text ".repeat(150));
            await page.getByRole("button", { name: "Save Note" }).click();
            await page.getByRole("button", { name: "Read note" }).click();
            await page.getByRole("dialog").getByText("<img src=x onerror=alert(1)>", { exact: false }).waitFor();
            await page.getByRole("dialog").getByRole("button", { name: "Close" }).click();
            await page.getByRole("link", { name: "Settings", exact: true }).click();
            await page.getByLabel("Color theme", { exact: true }).selectOption("forest");
            await page.getByRole("button", { name: "Apply theme" }).click();
            await page.locator('body[data-theme="forest"]').waitFor();
            await page.getByRole("button", { name: "Log out" }).click();
            await page.getByRole("dialog").getByRole("button", { name: "Log out" }).click();
            await page.getByRole("heading", { name: "Sign in to Daymark" }).waitFor();
            assert.equal(await page.locator("#view").textContent(), "");
            assert.deepEqual(desk.errors, []);
            assert.deepEqual(desk.external, []);
        } finally {
            await desk.close();
        }
        const mobile = await fixture(browser, 390);
        try {
            await mobile.page.getByRole("button", { name: "Open navigation" }).click();
            await mobile.page.getByRole("link", { name: "My Tasks", exact: true }).click();
            await mobile.page.getByRole("heading", { name: "My Tasks." }).waitFor();
            assert.equal(await mobile.page.getByRole("button", { name: "Open navigation" }).getAttribute("aria-expanded"), "false");
            assert.deepEqual(mobile.errors, []);
            assert.deepEqual(mobile.external, []);
        } finally {
            await mobile.close();
        }
    } finally {
        await browser.close();
    }
});
