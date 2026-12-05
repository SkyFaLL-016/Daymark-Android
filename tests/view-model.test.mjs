import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

import { changeSummary, dashboard, dateKey, formattedDate, monthGrid, taskView, workspaceDate } from "../www/view-model.mjs";

function task(title, values = {}) {
    return { kind: "task", fields: { title, priority: "Medium", completed: false, ...values } };
}

test("dashboard uses only pending tasks for focus and counts local completions", () => {
    const tasks = [
        task("A"), task("B", { due_date: "2026-12-10", priority: "High" }),
        task("C", { due_date: "2026-12-10" }), task("D", { completed: true, due_date: "2026-12-09" }),
    ];
    const summary = dashboard(tasks);
    assert.deepEqual([summary.total, summary.completed, summary.pending, summary.progress], [4, 1, 3, 25]);
    assert.deepEqual(summary.focus.map((task) => task.fields.title), ["B", "C", "A"]);
    assert.equal(dashboard([]).progress, 0);
});

test("task filtering searches projects and can show completed tasks", () => {
    const tasks = [task("Send invoice", { project_id: "a" }), task("Meet finance", { completed: true })];
    const matches = taskView(tasks, { search: "oper", projectNames: new Map([["a", "Operations"]]) });
    assert.equal(matches[0].fields.title, "Send invoice");
    assert.deepEqual(taskView(tasks, { filter: "completed" }).map((task) => task.fields.title), ["Meet finance"]);
});

test("date-only due dates and week starts are stable across time zones", () => {
    const date = new Date("2026-12-04T21:00:00Z");
    assert.equal(dateKey(date, "Asia/Kolkata"), "2026-12-05");
    assert.equal(dateKey(date, "America/Los_Angeles"), "2026-12-04");
    assert.equal(formattedDate("2026-12-05", "dmy"), "05/12/2026");
    assert.equal(monthGrid(2026, 11, "monday")[0].key, "2026-11-30");
    assert.equal(monthGrid(2026, 11, "sunday")[0].key, "2026-11-29");
    assert.equal(monthGrid(2024, 1, "saturday").filter((day) => day.inMonth).length, 29);
    const auto = { timezone: "UTC", timezone_mode: "auto", date_format: "iso" };
    assert.equal(workspaceDate("2026-12-04T21:00:00Z", auto, "Asia/Kolkata"), "2026-12-05");
    assert.equal(workspaceDate("2026-12-04", auto, "Asia/Kolkata"), "2026-12-04");
    assert.equal(workspaceDate("2026-12-04T21:00:00Z", { ...auto, timezone_mode: "manual" }, "Asia/Kolkata"), "2026-12-04");
});

test("synchronization indicators distinguish connectivity and unresolved work", () => {
    assert.equal(changeSummary({ online: false }), "Offline");
    assert.equal(changeSummary({ online: true }), "Online");
    assert.equal(changeSummary({ online: true, sync: { status: "syncing" } }), "Syncing");
    assert.equal(changeSummary({ online: true, sync: { status: "synchronized" }, pending: 0 }), "Synchronized");
    assert.equal(changeSummary({ online: true, sync: { status: "synchronized" }, pending: 1 }), "Pending sync");
    assert.equal(changeSummary({ online: true, conflicts: [{}] }), "Synchronization error");
});

test("the workspace boots from packaged assets with a network-denying CSP", async () => {
    const root = new URL("../www/", import.meta.url);
    const html = await readFile(new URL("index.html", root), "utf8");
    assert.match(html, /connect-src 'none'/);
    assert.match(html, /frame-src 'none'/);
    assert.doesNotMatch(html, /(?:src|href)="https?:/);
    for (const path of ["daymark.css", "daymark.svg", "offline-workspace.css", "workspace.mjs", "view-model.mjs"]) {
        assert.ok((await readFile(new URL(path, root))).length > 0);
    }
    const config = JSON.parse(await readFile(new URL("../capacitor.config.json", root), "utf8"));
    assert.equal(config.server.url, undefined);
    assert.equal(config.appId, "dev.runsat.daymark");
    assert.equal(config.android.webContentsDebuggingEnabled, false);
});

test("creation dates sort chronologically in both directions", () => {
    const tasks = [task("new", {created_at:"2026-12-05T12:00:00.123Z"}), task("old", {created_at:"2026-12-04T12:00:00Z"}), task("middle", {created_at:"2026-12-05T12:00:00Z"})];
    assert.deepEqual(taskView(tasks,{sort:"recent"}).map(t=>t.fields.title),["new","middle","old"]);
    assert.deepEqual(taskView(tasks,{sort:"oldest"}).map(t=>t.fields.title),["old","middle","new"]);
});
