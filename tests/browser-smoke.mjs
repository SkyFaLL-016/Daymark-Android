import assert from "node:assert/strict";
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { chromium } from "playwright-core";

const root = process.env.DAYMARK_WEB_ROOT || fileURLToPath(new URL("../www/", import.meta.url));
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
    page.on("console", (message) => {
        if (message.type() === "error" && !message.text().startsWith("Failed to load resource:")) errors.push(message.text());
    });
    page.on("request", (request) => {
        if (!request.url().startsWith(origin)) external.push(request.url());
    });
    await page.addInitScript(() => {
        let generation = 1;
        let change = 1;
        let signedIn = true;
        let pending = 0;
        let signInPending = false;
        let status = "";
        let online = false;
        let ready = true;
        const resumeCallbacks = [];
        let rows = [
            { id: "preferences", kind: "preferences", fields: { full_name: "Test Owner", theme: "stone",
                density: "default", timezone: "UTC", timezone_mode: "manual", week_start: "monday", date_format: "iso" } },
            { id: "p1", kind: "project", fields: { name: "Fixture project" } },
            { id: "t1", kind: "task", fields: { title: "First task", priority: "High", project_id: "p1", completed: false } },
        ];
        const fixtureRows = structuredClone(rows);
        let releaseSnapshot;
        let activeSnapshot = false;
        let failRead = false;
        window.testWorkspace = {
            holdSnapshot: () => { releaseSnapshot = { promise: null }; releaseSnapshot.promise = new Promise(resolve => { releaseSnapshot.resolve = resolve; }); },
            releaseSnapshot: () => { releaseSnapshot.resolve(); releaseSnapshot = null; },
            activeSnapshot: () => activeSnapshot,
            resume: () => resumeCallbacks.forEach(callback => callback()),
            failRead: () => { failRead = true; },
            interruptBootstrap: () => { ready = false; online = false; change++; },
        };
        window.Capacitor = { Plugins: {
            DaymarkWorkspace: {
                snapshot: async () => {
                    if (failRead) { failRead = false; throw new Error("fixture storage read failure"); }
                    const response = structuredClone({ signed_in: signedIn, sign_in_pending: signInPending, generation, change,
                        online, records: rows, pending, conflicts: [], sync: { ready: signedIn && ready, status } });
                    if (releaseSnapshot) {
                        activeSnapshot = true;
                        await releaseSnapshot.promise;
                        activeSnapshot = false;
                    }
                    return response;
                },
                heartbeat: async () => ({ change, online }),
                edit: async (intent) => {
                    if (intent.generation !== generation) throw new Error("stale fixture account");
                    const record = rows.find((row) => row.id === intent.id);
                    if (intent.action === "create") rows.push({ id: "local-" + change, kind: intent.kind, fields: intent.fields });
                    else if (intent.action === "delete") rows = rows.filter((row) => row !== record);
                    else Object.assign(record.fields, intent.fields);
                    change++;
                    pending++;
                },
                signOut: async () => { generation++; change++; signedIn = false; signInPending = false; rows = []; pending = 0; },
                beginSignIn: async () => { signInPending = true; online = true; change++; },
                completeSignIn: async () => {
                    signedIn = true; signInPending = false; generation++; change++; status = ""; rows = structuredClone(fixtureRows);
                    rows[0].fields.full_name = "Fixture Owner " + generation;
                },
                sync: async () => { if (online) { status = "synchronized"; change++; } },
            },
            App: { addListener: async (event, handler) => { if (event === "resume") resumeCallbacks.push(handler); } },
            DaymarkBars: { setColors: async () => {} },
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

test("repeated sign-out and sign-in preserve the dashboard shell, navigation and sync", async () => {
    const browser = await chromium.launch({ executablePath: process.env.DAYMARK_BROWSER_BINARY, headless: true });
    try {
        const desk = await fixture(browser, 1200);
        try {
            const { page } = desk;
            for (let cycle = 0; cycle < 3; cycle++) {
                await page.getByRole("link", { name: "My Tasks", exact: true }).click();
                await page.getByRole("heading", { name: "My Tasks." }).waitFor();
                await page.getByRole("link", { name: "Overview", exact: true }).click();
                await page.getByRole("heading", { name: "A little progress goes a long way." }).waitFor();
                await page.getByRole("button", { name: "Log out" }).click();
                await page.evaluate(() => { window.testWorkspace.holdSnapshot(); window.testWorkspace.resume(); });
                await page.waitForFunction(() => window.testWorkspace.activeSnapshot());
                await page.getByRole("dialog").getByRole("button", { name: "Log out" }).click();
                await page.getByRole("heading", { name: "Sign in to Daymark" }).waitFor();
                assert.equal(await page.locator("#view").textContent(), "");
                await page.evaluate(() => window.testWorkspace.releaseSnapshot());
                await page.locator("#login").click();
                await page.locator("#approval-code").fill("test-approval-code");
                await page.locator("#approval-form button[type=submit]").click();
                try {
                    await page.getByRole("heading", { name: "A little progress goes a long way." }).waitFor();
                } catch (error) {
                    if (process.env.DAYMARK_WEB_ROOT) {
                        for (const route of ["tasks", "projects", "notes", "overview"]) {
                            await page.evaluate(async route => {
                                location.hash = route;
                                await new Promise(resolve => setTimeout(resolve, 50));
                            }, route);
                        }
                    }
                    assert.fail(JSON.stringify({ errors: desk.errors, syncControls: await page.locator("#sync-status").count(),
                        toolbar: await page.locator(".topbar").textContent(),
                        notice: await page.locator("#notice").textContent(), cause: error.message }));
                }
                assert.equal(await page.locator("#dashboard-sync-row > #sync-status").count(), 1);
                await page.locator("#sync-status").click();
                await page.getByRole("dialog").getByRole("button", { name: "Retry sync" }).click();
                await page.getByRole("button", { name: "Synchronized", exact: true }).waitFor();
                assert.doesNotMatch(await page.locator(".topbar").textContent(), /null/);
                assert.deepEqual(desk.errors, []);
            }
        } finally {
            await desk.close();
        }
    } finally {
        await browser.close();
    }
});

test("a signed-in user can log out offline before the first sync completes", async () => {
    const browser = await chromium.launch({ executablePath: process.env.DAYMARK_BROWSER_BINARY, headless: true });
    try {
        const device = await fixture(browser, 390);
        try {
            await device.page.evaluate(() => window.testWorkspace.interruptBootstrap());
            await device.page.locator("#entry-logout").click();
            await device.page.getByRole("dialog").getByRole("button", { name: "Log out" }).click();
            await device.page.locator("#login").waitFor({ state: "visible" });
            assert.deepEqual(device.errors, []);
        } finally {
            await device.close();
        }
    } finally {
        await browser.close();
    }
});

test("native read failures and rendering failures use separate recovery messages", async () => {
    const browser = await chromium.launch({ executablePath: process.env.DAYMARK_BROWSER_BINARY, headless: true });
    try {
        const desk = await fixture(browser, 1200);
        try {
            const { page } = desk;
            await page.evaluate(() => {
                const view = document.querySelector("#view");
                const replace = view.replaceChildren;
                view.replaceChildren = () => { view.replaceChildren = replace; throw new Error("fixture render failure"); };
                window.testWorkspace.resume();
            });
            await page.getByText("Could not display this page. Try navigating again.").waitFor();
            await page.evaluate(() => window.testWorkspace.resume());
            await page.locator("#notice").waitFor({state:"hidden"});
            await page.evaluate(() => { window.testWorkspace.failRead(); window.testWorkspace.resume(); });
            await page.getByText("Local storage could not be read.", {exact:false}).waitFor();
            await page.evaluate(() => window.testWorkspace.resume());
            await page.locator("#notice").waitFor({state:"hidden"});
            assert.equal(desk.errors.length, 2);
            assert.match(desk.errors[0], /rendering failed/);
            assert.match(desk.errors[1], /native workspace read failed/);
        } finally {
            await desk.close();
        }
    } finally {
        await browser.close();
    }
});
