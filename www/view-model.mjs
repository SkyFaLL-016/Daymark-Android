const priorities = { High: 3, Medium: 2, Low: 1 };
const weekStart = { sunday: 0, monday: 1, saturday: 6 };

export function dateKey(value = new Date(), zone = "UTC") {
    const parts = new Intl.DateTimeFormat("en", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit" }).formatToParts(value);
    const unit = (name) => parts.find((part) => part.type === name).value;
    return [unit("year"), unit("month"), unit("day")].join("-");
}

export function formattedDate(value, format = "long") {
    if (!value) return "";
    const [year, month, day] = value.slice(0, 10).split("-");
    if (format === "dmy") return day + "/" + month + "/" + year;
    if (format === "mdy") return month + "/" + day + "/" + year;
    if (format === "iso") return [year, month, day].join("-");
    return new Intl.DateTimeFormat("en-GB", { timeZone: "UTC", day: "numeric", month: "long", year: "numeric" })
        .format(new Date(value.slice(0, 10) + "T12:00:00Z"));
}

export function workspaceZone(preferences, deviceZone = Intl.DateTimeFormat().resolvedOptions().timeZone) {
    return (preferences.timezone_mode === "auto" ? deviceZone : preferences.timezone) || "UTC";
}

export function workspaceDate(value, preferences, deviceZone) {
    const date = value?.includes("T") ? dateKey(new Date(value), workspaceZone(preferences, deviceZone)) : value;
    return formattedDate(date, preferences.date_format);
}

export function taskView(tasks, { filter = "all", search = "", sort = "recent", projectNames = new Map() } = {}) {
    const query = search.trim().toLocaleLowerCase();
    const due = (a, b) => (a.fields.due_date || "9999-12-31").localeCompare(b.fields.due_date || "9999-12-31");
    const priority = (a, b) => (priorities[b.fields.priority] || 0) - (priorities[a.fields.priority] || 0);
    const added = (a, b) => (a.fields.created_at || "").localeCompare(b.fields.created_at || "");
    const recent = (a, b) => added(b, a);
    const orders = {
        oldest: added, recent, "due-date": (a, b) => due(a, b) || priority(a, b) || recent(a, b),
        priority: (a, b) => priority(a, b) || due(a, b) || recent(a, b),
    };
    return tasks.filter(({ fields }) => {
        if (filter !== "all" && (filter === "completed") !== Boolean(fields.completed)) return false;
        const haystack = [fields.title, fields.description, fields.priority, projectNames.get(fields.project_id)].join(" ");
        return haystack.toLocaleLowerCase().includes(query);
    }).sort((a, b) => Number(Boolean(a.fields.completed)) - Number(Boolean(b.fields.completed)) || orders[sort](a, b));
}

export function dashboard(tasks) {
    const completed = tasks.filter((task) => task.fields.completed).length;
    return { total: tasks.length, completed, pending: tasks.length - completed,
        progress: tasks.length ? Math.round(100 * completed / tasks.length) : 0,
        focus: taskView(tasks, { filter: "pending", sort: "due-date" }).slice(0, 3) };
}

export function monthGrid(year, month, starts = "sunday") {
    const first = new Date(Date.UTC(year, month, 1));
    const days = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();
    const lead = (7 + first.getUTCDay() - weekStart[starts]) % 7;
    const count = Math.ceil((lead + days) / 7) * 7;
    return Array.from({ length: count }, (_, index) => {
        const date = new Date(Date.UTC(year, month, index - lead + 1));
        return { key: date.toISOString().slice(0, 10), day: date.getUTCDate(), inMonth: date.getUTCMonth() === month };
    });
}

export function changeSummary(snapshot) {
    if (!snapshot.online) return "Offline";
    const status = snapshot.sync?.status;
    if (status === "syncing") return "Syncing";
    if (status === "error" || snapshot.conflicts?.length) return "Synchronization error";
    if (status === "synchronized" && snapshot.pending === 0) return "Synchronized";
    return "Online";
}
