import { changeSummary, dashboard, dateKey, monthGrid, taskView, workspaceDate, workspaceZone } from "./view-model.mjs";

const native = window.Capacitor?.Plugins?.DaymarkWorkspace;
const app = window.Capacitor?.Plugins?.App;
const bars = window.Capacitor?.Plugins?.DaymarkBars;
const byId = (id) => document.getElementById(id);
const routes = { overview: "Overview", tasks: "My Tasks", calendar: "Calendar", projects: "Projects", notes: "Notes", settings: "Settings" };
const kinds = { task: "Task", project: "Project", note: "Note" };
const themeNames = { stone: "Dark Stone", ivory: "Warm Ivory", forest: "Deep Forest", midnight: "Midnight" };
const filterNames = { all: "All", pending: "Pending", completed: "Completed" };
const weekdays = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const dialog = byId("dialog");
const content = byId("dialog-content");
const view = byId("view");
// The shell owns these controls for the lifetime of this document. Only #view
// contains route-owned nodes and is cleared during navigation or sign-out.
const syncRow = byId("dashboard-sync-row");
const syncButton = byId("sync-status");
const toolbarAction = byId("overview-new-task");
const toolbarLabel = toolbarAction.querySelector("span");
const toolbarActions = {
    overview: ["New task", "task", "top-button"],
    tasks: ["Add task", "task", "primary-button"],
    projects: ["New project", "project", "primary-button"],
};
let taskOptions = { filter: "all", search: "", sort: "recent" };
let snapshot;
let calendarKey;
let selectedDay;
let refreshPromise;
let queuedForce = false;
let refreshIssue;
let uiEpoch = 0;
let lastPage;
let settingsDirty = false;

function node(tag, classes = "", text) {
    const element = document.createElement(tag);
    if (classes) element.className = classes;
    if (text !== undefined && text !== null) element.textContent = String(text);
    return element;
}

function button(label, action, classes = "secondary-button", iconName) {
    const control = node("button", classes, label);
    control.type = "button";
    if (iconName) {
        const icon = node("i");
        icon.dataset.lucide = iconName;
        control.prepend(icon);
    }
    control.addEventListener("click", action);
    return control;
}

function link(label, route) {
    const anchor = node("a", "secondary-button", label);
    anchor.href = "#" + route;
    return anchor;
}

function records(kind) {
    return (snapshot?.records || []).filter((record) => record.kind === kind);
}

function preferences() {
    return records("preferences")[0]?.fields || {};
}

function projectNames() {
    return new Map(records("project").map(({ id, fields }) => [id, fields.name]));
}

function today() {
    try {
        return dateKey(new Date(), workspaceZone(preferences()));
    } catch {
        return dateKey();
    }
}

function preferencesDate(value) {
    return workspaceDate(value, preferences());
}

function notice(message, inDialog = false) {
    const output = byId(inDialog ? "dialog-error" : "notice");
    output.textContent = message || "";
    output.hidden = !message;
}

function errorMessage(error) {
    if (error?.code === "workspace_unavailable") return error.message;
    return "Daymark could not complete the request. Check your connection and try again.";
}

async function run(action, inDialog = false) {
    try {
        notice("", inDialog);
        return await action();
    } catch (error) {
        notice(errorMessage(error), inDialog);
        return false;
    }
}

function currentRoute() {
    const route = location.hash.slice(1);
    return Object.hasOwn(routes, route) ? route : "overview";
}

function panel(title, description) {
    const section = node("section", "panel");
    const header = node("div", "panel-heading");
    const titleGroup = node("div");
    titleGroup.append(node("h2", "", title));
    if (description) titleGroup.append(node("p", "", description));
    header.append(titleGroup);
    section.append(header);
    return { section, header };
}

function pageHeading(title, detail, action) {
    const header = node("section", "welcome-section");
    const heading = node("div");
    heading.append(node("p", "eyebrow", ({tasks:"YOUR TASK LIST", projects:"YOUR WORKSPACE", notes:"YOUR NOTES", calendar:"YOUR SCHEDULE", settings:"YOUR PREFERENCES"})[currentRoute()] || "YOUR WORKSPACE"), node("h1", "", title), node("p", "welcome-subtitle", detail));
    header.append(heading);
    if (action) header.append(action);
    view.append(header);
}

function empty(text) {
    const state = node("div", "empty-state");
    state.append(node("p", "", text));
    return state;
}

function openDialog(title, body, eyebrow = "YOUR WORKSPACE", subtitle = "") {
    if (dialog.open) dialog.close();
    byId("dialog-title").textContent = title;
    byId("dialog-eyebrow").textContent = eyebrow;
    byId("dialog-subtitle").textContent = subtitle;
    byId("dialog-subtitle").hidden = !subtitle;
    content.replaceChildren(body);
    notice("", true);
    dialog.showModal();
    window.lucide?.createIcons();
}

function select(options, current) {
    const input = node("select");
    for (const [value, name] of Object.entries(options)) {
        const option = node("option", "", name);
        option.value = value;
        input.append(option);
    }
    input.value = String(current ?? "");
    return input;
}

function field(form, name, label, input) {
    const wrapper = node("div", "form-group daymark-form-field");
    const title = node("label", "", label);
    input.name = name;
    input.id = "daymark-field-" + name;
    title.htmlFor = input.id;
    wrapper.append(title, input);
    form.append(wrapper);
    return input;
}

function textField(form, name, label, value, maxLength, type = "text") {
    const input = node(type === "textarea" ? "textarea" : "input");
    if (type !== "textarea") input.type = type;
    input.value = value ?? "";
    if (maxLength) input.maxLength = maxLength;
    return field(form, name, label, input);
}

function datePicker(form, value) {
    const input = node("input");
    input.type = "hidden";
    input.value = value || "";
    field(form, "due_date", "Due date (Optional)", input);
    const wrapper = input.parentElement;
    const popup = node("div", "daymark-date-picker");
    popup.hidden = true;
    const trigger = button(value ? preferencesDate(value) : "Choose date", () => {
        popup.hidden = !popup.hidden;
        trigger.setAttribute("aria-expanded", String(!popup.hidden));
        if (!popup.hidden) draw();
    }, "secondary-button daymark-date-trigger");
    trigger.setAttribute("aria-expanded", "false");
    let cursor = new Date((value || today()) + "T12:00:00Z");
    function choose(key) {
        input.value = key;
        trigger.textContent = key ? preferencesDate(key) : "Choose date";
        popup.hidden = true;
        trigger.setAttribute("aria-expanded", "false");
        trigger.focus();
    }
    function draw() {
        const year = cursor.getUTCFullYear(), month = cursor.getUTCMonth();
        const header = node("div", "daymark-picker-header");
        const shift = n => { cursor = new Date(Date.UTC(year, month + n, 1)); draw(); };
        const prev = button("‹", () => shift(-1)); prev.setAttribute("aria-label", "Previous month");
        const next = button("›", () => shift(1)); next.setAttribute("aria-label", "Next month");
        const months = select(Object.fromEntries(Array.from({length:12}, (_,i)=>[i,new Intl.DateTimeFormat("en",{month:"long",timeZone:"UTC"}).format(new Date(Date.UTC(2020,i,1)))])), month);
        months.setAttribute("aria-label", "Month");
        const years = node("input"); years.type = "number"; years.min = "1900"; years.max = "9999"; years.value = year; years.setAttribute("aria-label", "Year");
        months.addEventListener("change",()=>{cursor=new Date(Date.UTC(year,Number(months.value),1));draw();});
        years.addEventListener("change",()=>{const y=Number(years.value);if(y>=1900&&y<=9999){cursor=new Date(Date.UTC(y,month,1));draw();}});
        header.append(prev,months,years,next);
        const grid = node("div", "daymark-picker-grid");
        const start = preferences().week_start || "sunday";
        const offset = {sunday:0,monday:1,saturday:6}[start] ?? 0;
        for(let i=0;i<7;i++) grid.append(node("span","",weekdays[(offset+i)%7]));
        for(const day of monthGrid(year,month,start)) {
            const b=button(String(day.day),()=>choose(day.key),"daymark-picker-day"+(day.inMonth?"":" outside-month"));
            b.setAttribute("aria-label",preferencesDate(day.key)); b.setAttribute("aria-pressed",String(day.key===input.value));
            if(day.key===today()) b.classList.add("is-today"); grid.append(b);
        }
        const actions=node("div","daymark-actions"); actions.append(button("Today",()=>choose(today())),button("Clear",()=>choose("")));
        popup.replaceChildren(header,grid,actions);
    }
    wrapper.append(trigger,popup);
}

async function save(kind, id, action, fields, basis, generation = snapshot.generation) {
    await native.edit({ generation, kind, id, action, fields, basis });
    await refresh(true);
}

function editor(kind, record, defaults = {}) {
    const form = node("form", "task-form");
    const values = { ...defaults, ...record?.fields };
    const generation = snapshot.generation;
    const title = kind === "project" ? "name" : "title";
    const nameInput = textField(form, title, kind === "project" ? "Project name" : kind === "task" ? "Task title" : "Title", values[title], kind === "project" ? 100 : 150);
    nameInput.required = true;
    nameInput.placeholder = {task:"What needs to get done?",project:"What are you working towards?",note:"Give your note a title"}[kind];
    const body = kind === "note" ? "content" : "description";
    const description = textField(form, body, kind === "note" ? "Content" : "Description (Optional)", values[body], null, "textarea");
    description.rows = kind === "note" ? 7 : 3;
    description.placeholder = {task:"Add a little more detail...",project:"Describe what this project is about...",note:"Write your thoughts here..."}[kind];
    if (kind === "task") {
        field(form, "project_id", "Project (Optional)", select({ "": "No project", ...Object.fromEntries(projectNames()) }, values.project_id || ""));
        const row = node("div", "form-row");
        field(row, "priority", "Priority", select({ Low: "Low", Medium: "Medium", High: "High" }, values.priority || "Medium"));
        datePicker(row, values.due_date);
        form.append(row);
    }
    const submit = node("button", "primary-button", record ? "Save changes" : kind === "note" ? "Save Note" : "Create " + kind);
    if (!record && kind !== "note") { const icon = node("i"); icon.dataset.lucide = "plus"; submit.prepend(icon); }
    submit.type = "submit";
    const modalActions = node("div", "modal-actions");
    modalActions.append(button("Cancel", () => dialog.close()), submit);
    form.append(modalActions);
    form.addEventListener("submit", async (event) => {
        event.preventDefault();
        submit.disabled = true;
        try {
            const values = Object.fromEntries(new FormData(form));
            if (!values[title].trim()) {
                notice("Enter a name or title to continue.", true);
                return;
            }
            const edited = Object.fromEntries(Object.entries(values)
                .map(([key, value]) => [key, value.trim() || null])
                .filter(([key, value]) => !record || value !== (record.fields[key] ?? null)));
            if (Object.keys(edited).length) await save(kind, record?.id, record ? "edit" : "create", edited, record?.fields, generation);
            dialog.close();
        } catch (error) {
            notice(errorMessage(error), true);
        } finally {
            submit.disabled = false;
        }
    });
    openDialog((record ? "Edit " : "New ") + (kind === "note" ? "Note" : kind), form, kind === "task" ? "MAKE IT HAPPEN" : "YOUR WORKSPACE", record ? "Update your saved information." : {task:"Add something meaningful to your day.",project:"Give your bigger goals a dedicated space.",note:"Capture an idea or save something important."}[kind]);
}

function remove(record) {
    const box = node("div", "daymark-delete-confirmation");
    const label = record.fields.title || record.fields.name;
    const generation = snapshot.generation;
    box.append(node("p", "", "Delete “" + label + "”?"));
    if (record.kind === "project") box.append(node("p", "", "Tasks in this project will remain in My Tasks."));
    box.append(button("Delete " + record.kind, () => run(async () => {
        await save(record.kind, record.id, "delete", {}, record.fields, generation);
        dialog.close();
    }, true), "danger-button danger-outline"));
    openDialog("Delete " + record.kind, box);
}

function actions(record) {
    const actions = node("div", "task-actions");
    actions.append(
        button("Edit", () => editor(record.kind, record), "edit-task-button", "pencil"),
        button("Delete", () => remove(record), "delete-task-button", "trash-2"),
    );
    return actions;
}

function taskRow(record) {
    const fields = record.fields;
    const row = node("div", "task-item" + (fields.completed ? " completed" : ""));
    const main = node("div", "task-main");
    const toggle = button("", () => run(() => save("task", record.id, "edit", { completed: !fields.completed }, fields)), "task-status" + (fields.completed ? " is-completed" : ""), fields.completed ? "circle-check" : "circle");
    toggle.setAttribute("aria-label", fields.completed ? "Mark pending" : "Mark complete");
    toggle.setAttribute("aria-pressed", String(Boolean(fields.completed)));
    const details = node("div", "task-details");
    details.append(node("strong", "", fields.title));
    const project = projectNames().get(fields.project_id);
    if (project) { const label = node("p", "task-project-name", project); const icon = node("i"); icon.dataset.lucide = "folder"; label.prepend(icon); details.append(label); }
    if (fields.description) details.append(node("p", "", fields.description));
    const meta = node("div", "task-meta");
    meta.append(node("span", "priority-badge priority-" + (fields.priority || "Medium").toLowerCase(), fields.priority || "Medium"));
    if (fields.due_date) {
        const due = node("span", "task-due-date", preferencesDate(fields.due_date));
        const icon = node("i"); icon.dataset.lucide = "calendar"; due.prepend(icon); meta.append(due);
        if (!fields.completed) {
            const days = (Date.parse(fields.due_date) - Date.parse(today())) / 86400000;
            if (days < 0) meta.append(node("span", "deadline-badge overdue", "Overdue"));
            else if (days === 0) meta.append(node("span", "deadline-badge due-today", "Due today"));
            else if (days <= 7) meta.append(node("span", "deadline-badge upcoming", "Upcoming"));
        }
    }
    meta.append(button("Edit", () => editor("task", record), "edit-task-button", "pencil"), button("Delete", () => remove(record), "delete-task-button", "trash-2"));
    details.append(meta); main.append(toggle, details); row.append(main); return row;
}

function taskList(tasks) {
    const list = node("div", "task-list");
    list.append(...tasks.map(taskRow));
    if (!tasks.length) list.append(empty("No tasks to display."));
    return list;
}

function overviewPage() {
    const stats = dashboard(records("task"));
    const hero = node("section", "welcome-section");
    const welcome = node("div");
    const title = node("h1");
    title.append("A little progress", node("br"), "goes a long way.");
    const hour = Number(new Intl.DateTimeFormat("en-GB", { timeZone: workspaceZone(preferences()), hour: "2-digit", hourCycle: "h23" }).format(new Date()));
    welcome.append(node("p", "welcome-greeting", hour >= 5 && hour < 12 ? "Good Morning." : hour >= 12 && hour < 17 ? "Good Afternoon." : hour >= 17 && hour < 21 ? "Good Evening." : "Good Night."), node("p", "eyebrow", "YOUR PERSONAL WORKSPACE"),
        title, node("p", "welcome-subtitle", "A clearer space for everything you want to accomplish."));
    const day = node("div", "date-card");
    day.append(node("span", "", "TODAY"), node("strong", "", (preferences().date_format && preferences().date_format !== "long" ? preferencesDate(today()) : new Intl.DateTimeFormat("en-GB", {weekday:"long",day:"numeric",month:"long",year:"numeric",timeZone:workspaceZone(preferences())}).format(new Date()))), node("small", "", "Make today count."));
    hero.append(welcome, day);
    const cards = node("section", "stats-grid");
    for (const [label, value, detail, iconName] of [
        ["Tasks completed", stats.completed, "Your overall progress", "circle-check"],
        ["Pending tasks", stats.pending, "Things left to accomplish", "list-todo"],
        ["Total tasks", stats.total, "Tasks in your workspace", "layers"],
    ]) {
        const card = node("article", "stat-card");
        const header = node("div", "stat-top");
        const icon = node("i");
        icon.dataset.lucide = iconName;
        const iconBox = node("span", "stat-icon");
        iconBox.append(icon);
        header.append(node("span", "", label), iconBox);
        const number = node("h2", "", value);
        const completion = iconName === "circle-check";
        if (completion && stats.total) number.append(node("span", "", " / " + stats.total));
        card.append(header, number, node("p", "", completion && !stats.total ? "No tasks yet" : detail));
        if (completion && stats.total) {
            const progress = node("div", "progress-track");
            progress.setAttribute("role", "progressbar");
            progress.setAttribute("aria-valuemin", "0");
            progress.setAttribute("aria-valuemax", "100");
            progress.setAttribute("aria-valuenow", String(stats.progress));
            const fill = node("div", "progress-fill");
            fill.classList.add("daymark-progress-" + Math.max(0, Math.min(100, stats.progress)));
            progress.append(fill);
            progress.setAttribute("aria-label", "Task completion");
            card.append(progress, node("p", "progress-percentage", stats.progress + "% completed"), node("p", "progress-message", stats.progress === 100 ? "Everything is accomplished. Beautiful work." : stats.progress >= 75 ? "You're almost there." : stats.progress >= 50 ? "You're halfway there. Keep going." : stats.progress >= 25 ? "You're getting into the rhythm." : "Every accomplishment starts somewhere."));
        }
        if (completion && !stats.total) card.append(node("p", "progress-message", "Create your first task to start tracking your progress."));
        cards.append(card);
    }
    const dated = records("task").filter(r => !r.fields.completed && r.fields.due_date && r.fields.due_date >= today()).sort((a,b) => a.fields.due_date.localeCompare(b.fields.due_date));
    const dueToday = dated.filter(r => r.fields.due_date === today());
    const focus = (dueToday.length ? dueToday : dated).slice(0,3);
    const { section, header } = panel("Today's focus");
    section.classList.add("tasks-panel");
    header.firstElementChild.prepend(node("p", "eyebrow", focus.length && !dueToday.length ? "COMING UP" : "STAY ON TRACK"));
    const see = node("a", "tasks-see-all", "See all"); see.href = "#tasks"; const arrow = node("i"); arrow.dataset.lucide = "arrow-right"; see.append(arrow); header.append(see);
    if (focus.length) { const list = taskList(focus); list.classList.add("dashboard-focus-list"); section.append(list); }
    else { const state = node("div", "empty-state dashboard-focus-empty"); const box = node("div", "empty-icon"); const icon = node("i"); icon.dataset.lucide = "calendar-check"; box.append(icon); const all = node("a", "primary-button", "View all tasks"); all.href = "#tasks"; state.append(box, node("h3", "", "You're all clear for now."), node("p", "", "No pending tasks are due today or coming up. You can review your full task list anytime."), all); section.append(state); }
    const quickPanel = panel("Quick access"); const quick = quickPanel.section; quick.classList.add("side-panel"); quickPanel.header.firstElementChild.prepend(node("p", "eyebrow", "YOUR SPACE"));
    const quickActions = node("div", "quick-links");
    for (const [text, detail, route, iconName] of [
        ["Plan your week", "See what's ahead", "calendar", "calendar-range"],
        ["Start a project", "Organize a bigger goal", "projects", "folder-plus"],
        ["Write a note", "Save an important thought", "notes", "notebook-pen"],
    ]) {
        const anchor = node("a", "quick-link");
        anchor.href = "#" + route;
        const iconBox = node("span", "quick-icon");
        const icon = node("i");
        icon.dataset.lucide = iconName;
        iconBox.append(icon);
        const copy = node("span");
        copy.append(node("strong", "", text), node("small", "", detail));
        const arrow = node("i", "arrow"); arrow.dataset.lucide = "arrow-right"; anchor.append(iconBox, copy, arrow);
        quickActions.append(anchor);
    }
    const quote = node("div", "quote-card"); quote.append(node("span", "", "A GENTLE REMINDER"), node("p", "", "You don't have to do everything. Just start with something."));
    quick.append(quickActions, quote);
    const grid = node("div", "content-grid");
    grid.append(section, quick);
    const footer = workspaceFooter();
    view.append(hero, cards, grid, footer);
}

function tasksPage() {
    pageHeading("My Tasks.", "All your tasks in one place.");
    const section = node("section", "panel tasks-panel my-tasks-page");
    const toolbar = node("div", "task-management-toolbar");
    const search = node("input");
    search.type = "search";
    search.id = "task-search-input";
    search.placeholder = "Search your tasks...";
    search.setAttribute("aria-label", "Search tasks");
    search.value = taskOptions.search;
    const filters = node("div", "task-filters");
    const sort = select({ recent: "Recently added", oldest: "Oldest", "due-date": "Due date", priority: "Priority" }, taskOptions.sort);
    sort.setAttribute("aria-label", "Sort tasks");
    const result = node("div");
    const refresh = () => {
        const list = node("div", "task-list");
        for (const record of taskView(records("task"), { ...taskOptions, projectNames: projectNames() })) {
            const f = record.fields;
            const row = node("div", "task-item" + (f.completed ? " completed" : ""));
            const toggle = button("", () => run(() => save("task", record.id, "edit", {completed: !f.completed}, f)), "task-checkbox", f.completed ? "check-circle" : "circle");
            toggle.setAttribute("aria-label", f.completed ? "Mark pending" : "Mark complete");
            toggle.setAttribute("aria-pressed", String(Boolean(f.completed)));
            const details = node("div", "task-details");
            details.append(node("h3", "", f.title));
            if (f.description) details.append(node("p", "", f.description));
            const meta = node("div", "task-meta");
            meta.append(node("span", "priority-badge priority-" + (f.priority || "Medium").toLowerCase(), f.priority || "Medium"));
            if (f.due_date) meta.append(node("span", "", "Due " + new Intl.DateTimeFormat("en-GB", {day:"2-digit",month:"short",year:"numeric",timeZone:"UTC"}).format(new Date(f.due_date + "T12:00:00Z"))));
            const project = projectNames().get(f.project_id);
            if (project) meta.append(node("span", "", project));
            details.append(meta); const controls = actions(record); for (const control of controls.querySelectorAll("button")) { control.setAttribute("aria-label",control.textContent); for (const child of [...control.childNodes]) if (child.nodeType === 3) child.remove(); } row.append(toggle, details, controls); list.append(row);
        }
        if (!list.children.length) list.append(empty("No tasks to display."));
        result.replaceChildren(list); window.lucide?.createIcons();
    };
    for (const [value, label] of Object.entries(filterNames)) {
        const control = button(label, () => {
            taskOptions.filter = value;
            for (const child of filters.children) {
                const active = child === control;
                child.classList.toggle("active", active);
                child.setAttribute("aria-pressed", String(active));
            }
            refresh();
        }, "task-filter");
        control.classList.toggle("active", taskOptions.filter === value);
        control.setAttribute("aria-pressed", String(taskOptions.filter === value));
        filters.append(control);
    }
    search.addEventListener("input", () => { taskOptions.search = search.value; refresh(); });
    sort.addEventListener("change", () => { taskOptions.sort = sort.value; refresh(); });
    const bottom = node("div", "task-toolbar-bottom");
    sort.id = "task-sort-select";
    const sortWrap = node("div", "task-sort");
    const sortLabel = node("label", "", "Sort by"); sortLabel.htmlFor = sort.id;
    sortWrap.append(sortLabel, sort);
    const searchWrap = node("div", "task-search");
    const searchIcon = node("i"); searchIcon.dataset.lucide = "search";
    searchWrap.append(searchIcon, search);
    bottom.append(filters, sortWrap);
    toolbar.append(searchWrap, bottom);
    section.append(toolbar, result);
    refresh();
    view.append(section);
}

function projectsPage() {
    pageHeading("Projects.", "Bring your bigger goals together in one place.");
    const { section, header } = panel("All projects");
    header.firstElementChild.prepend(node("p", "eyebrow", "YOUR BIGGER PICTURE"));
    const list = node("div", "project-list");
    const projects = records("project").sort((a, b) => (b.fields.created_at || "").localeCompare(a.fields.created_at || ""));
    header.append(node("span", "task-count", projects.length + " projects"));
    for (const project of projects) {
        const row = node("div", "task-item");
        const details = node("div", "task-details");
        details.append(node("strong", "", project.fields.name));
        if (project.fields.description) details.append(node("p", "", project.fields.description));
        row.append(details, actions(project));
        list.append(row);
    }
    const blank = empty("Give your bigger goals a dedicated space. Create your first project when you're ready.");
    const emptyIcon = node("div", "empty-icon"), folder = node("i"); folder.dataset.lucide = "folder-open"; emptyIcon.append(folder); blank.prepend(emptyIcon, node("h3", "", "Your projects start here."));
    section.append(projects.length ? list : blank);
    const layout = node("section", "content-grid projects-content-grid"); layout.append(section); view.append(layout);
}

function notesPage() {
    pageHeading("Notes.", "Capture your thoughts and keep important information close.");
    const { section, header } = panel("All Notes", "Keep track of your ideas and thoughts.");
    section.classList.add("notes-panel");
    header.append(button("New Note", () => editor("note"), "primary-button", "plus"));
    const grid = node("div", "notes-grid");
    for (const note of records("note").sort((a, b) => (b.fields.updated_at || "").localeCompare(a.fields.updated_at || ""))) {
        const card = node("article", "note-card");
        const heading = node("div", "note-card-header");
        const controls = actions(note); controls.className = "note-card-actions"; heading.append(node("h3", "", note.fields.title), controls);
        const footer = node("div", "note-card-footer");
        footer.append(node("span", "", note.fields.updated_at ? "Updated " + preferencesDate(note.fields.updated_at) : "Saved on this device"));
        const read = button("Read note", () => openDialog(note.fields.title, node("p", "daymark-note-body", note.fields.content || "No content yet.")), "note-read-button", "arrow-up-right"); read.dataset.readNote = ""; read.hidden = true; footer.append(read);
        card.append(heading, node("p", "note-preview", note.fields.content || "No content yet."), footer);
        grid.append(card);
    }
    const blank = empty("Create your first note to get started."); const icon = node("i"); icon.dataset.lucide = "notebook-pen"; blank.prepend(icon, node("h3", "", "No notes yet")); section.append(grid.childElementCount ? grid : blank);
    const layout = node("section", "content-grid notes-content-grid"); layout.append(section); view.append(layout);
}

function calendarPage() {
    pageHeading("Calendar.", "See what's ahead and stay on top of your plans.");
    const now = today();
    if (!calendarKey) calendarKey = now;
    if (!selectedDay) selectedDay = now;
    const [year, month] = calendarKey.split("-").map(Number);
    const monthIndex = month - 1;
    const date = new Date(Date.UTC(year, monthIndex, 1));
    const label = new Intl.DateTimeFormat("en", { timeZone: "UTC", month: "long", year: "numeric" }).format(date);
    const { section, header } = panel(label);
    section.classList.add("calendar-panel");
    header.firstElementChild.prepend(node("p", "eyebrow", "YOUR TIMELINE"));
    const controls = node("div", "calendar-controls");
    const move = (amount) => {
        calendarKey = new Date(Date.UTC(year, monthIndex + amount, 1)).toISOString().slice(0, 10);
        selectedDay = calendarKey;
        render();
    };
    controls.append(button("Today", () => { calendarKey = now; selectedDay = now; render(); }),
        button("←", () => move(-1)), button("→", () => move(1)));
    header.append(controls);
    const scroll = node("div", "calendar-scroll");
    const grid = node("div", "calendar-grid");
    const due = new Map();
    for (const task of records("task")) {
        if (!task.fields.due_date) continue;
        if (!due.has(task.fields.due_date)) due.set(task.fields.due_date, []);
        due.get(task.fields.due_date).push(task);
    }
    const start = { sunday: 0, monday: 1, saturday: 6 }[preferences().week_start] ?? 0;
    for (let i = 0; i < 7; i++) grid.append(node("div", "calendar-weekday", weekdays[(start + i) % 7]));
    for (const day of monthGrid(year, monthIndex, preferences().week_start || "sunday")) {
        const tasks = due.get(day.key) || [];
        const classes = "calendar-day" + (day.key === now ? " is-today" : "") + (day.inMonth ? "" : " outside-month");
        const cell = node("div", classes);
        cell.append(node("span", "calendar-day-number", day.day));
        const group = node("div", "calendar-day-tasks");
        for (const task of tasks) { const item = node("div", "calendar-task" + (task.fields.completed ? " completed" : ""), task.fields.title); item.title = task.fields.title; group.append(item); }
        cell.append(group);
        if (tasks.length) { const count = node("span", "calendar-mobile-count", tasks.length); count.setAttribute("aria-label", tasks.length + " tasks"); cell.append(count); }
        grid.append(cell);
    }
    scroll.append(grid);
    const agenda = node("section", "calendar-agenda");
    const heading = node("h3", "", "Tasks this month"); heading.id = "agenda-heading"; agenda.setAttribute("aria-labelledby", heading.id);
    const list = node("div"); list.id = "calendar-agenda-list";
    const monthly = records("task").filter(t => t.fields.due_date?.startsWith(calendarKey.slice(0,7) + "-")).sort((a,b) => a.fields.due_date.localeCompare(b.fields.due_date));
    if (!monthly.length) list.append(node("p", "", "No tasks due this month."));
    for (const task of monthly) { const row = node("div", "calendar-agenda-row"), date = node("time", "", Number(task.fields.due_date.slice(-2))), title = node("span", task.fields.completed ? "completed" : "", task.fields.title); date.dateTime = task.fields.due_date; row.append(date,title); list.append(row); }
    agenda.append(heading,list);
    section.append(scroll, agenda);
    const layout = node("section", "content-grid"); layout.append(section); view.append(layout);
}

function settingsPage() {
    pageHeading("Settings.", "Make Daymark feel more like your own.");
    const record = records("preferences")[0];
    if (!record) return;
    const fields = record.fields, generation = snapshot.generation;
    const layout = node("section", "settings-layout");
    function section(title, description, iconName) {
        const panel = node("div", "panel settings-panel"), heading = node("div", "settings-section-heading"), box = node("div", "settings-section-icon"), icon = node("i"), copy = node("div");
        icon.dataset.lucide = iconName; box.append(icon); copy.append(node("h2", "", title), node("p", "", description)); heading.append(box, copy); panel.append(heading); layout.append(panel); return panel;
    }
    function form(parent, classes, label, build, modal = false) {
        const f = node("form", classes); build(f);
        const submit = node("button", "primary-button", label); submit.type = "submit";
        if (modal) { const actions = node("div", "modal-actions"); actions.append(submit); f.append(actions); } else f.append(submit);
        f.addEventListener("input", () => { settingsDirty = true; });
        f.addEventListener("submit", async event => {
            event.preventDefault(); submit.disabled = true;
            try { await run(async () => {
                const values = Object.fromEntries(new FormData(f));
                if (values.timezone_mode === "auto") values.timezone = Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
                if (values.timezone) new Intl.DateTimeFormat("en", {timeZone: values.timezone});
                const patch = Object.fromEntries(Object.entries(values).filter(([key,value]) => fields[key] !== value));
                if (Object.keys(patch).length) await save("preferences", record.id, "edit", patch, fields, generation);
                settingsDirty = false; render();
            }); } finally { submit.disabled = false; }
        }); parent.append(f); return f;
    }
    function option(parent, title, description) {
        const row = node("div", "settings-option"), copy = node("div"); copy.append(node("strong", "", title), node("p", "", description)); row.append(copy); parent.append(row); return row;
    }
    const profile = section("Personal profile", "Manage your personal workspace identity.", "user-round");
    const card = node("div", "profile-settings-card"), info = node("div", "profile-settings-info");
    const account = snapshot.account_profile || {};
    const email = typeof account.email === "string" ? account.email : "";
    const masked = email ? "*".repeat(email.length) : "Email unavailable until sync";
    info.append(node("strong", "", fields.full_name));
    card.append(node("div", "avatar settings-avatar", fields.full_name?.slice(0,1).toUpperCase() || "D"), info);
    card.append(node("span", "settings-status", account.email_verified === true ? "Verified" : account.email_verified === false ? "Unverified" : "Status unavailable"));
    profile.append(card);
    form(profile, "task-form", "Save changes", f => {
        const name = textField(f,"full_name","Full name",fields.full_name,100); name.required = true; name.minLength = 2;
        const group = node("div", "form-group"), label = node("label", "", "Email address"), wrap = node("div", "profile-email-wrap"), input = node("input");
        input.id = "profile-email"; label.htmlFor = input.id; input.type = "text"; input.readOnly = true; input.autocomplete = "off"; input.value = masked;
        let revealed = false;
        const toggle = button("SHOW", () => { revealed = !revealed; input.value = revealed ? email : masked; toggle.textContent = revealed ? "HIDE" : "SHOW"; toggle.setAttribute("aria-pressed", String(revealed)); }, "profile-email-toggle");
        toggle.disabled = !email; toggle.setAttribute("aria-pressed", "false"); toggle.setAttribute("aria-label", "Show or hide email address");
        wrap.append(input,toggle); group.append(label,wrap); f.append(group);
    }, true);
    const prefs = section("Preferences", "Customize how information appears in Daymark.", "sliders-horizontal"), options = node("div", "settings-options"); prefs.append(options);
    form(options,"task-form timezone-form","Save date preferences", f => {
        field(f,"date_format","Date format",select({long:"27 November 2026",dmy:"27/11/2026",mdy:"11/27/2026",iso:"2026-11-27"},fields.date_format));
        field(f,"week_start","Week starts on",select({sunday:"Sunday",monday:"Monday",saturday:"Saturday"},fields.week_start));
    });
    option(options,"Time zone","Set the time zone used for your workspace.");
    form(options,"timezone-form task-form","Save time zone", f => {
        field(f,"timezone_mode","Time zone mode",select({auto:"Automatic (device)",manual:"Manual"},fields.timezone_mode));
        const zones = [...new Set([fields.timezone,"UTC",Intl.DateTimeFormat().resolvedOptions().timeZone,...(Intl.supportedValuesOf?.("timeZone") || [])].filter(Boolean))].sort();
        field(f,"timezone","Time zone",select(Object.fromEntries(zones.map(z=>[z,z.replaceAll("_"," ")])),fields.timezone)).required = true;
    });
    const appearance = section("Appearance","Personalize the look and feel of your workspace.","palette"), appearanceOptions = node("div","settings-options"); appearance.append(appearanceOptions);
    function appearanceForm(title, description, classes, key, choices, label) {
        const row = option(appearanceOptions,title,description); if (key === "density") row.classList.add("settings-density-option");
        form(row,classes,label,f=>{ const input=select(choices,fields[key]); input.name=key; input.setAttribute("aria-label",title); f.append(input); });
    }
    appearanceForm("Color theme","Choose the visual theme for Daymark.","theme-settings-form","theme",themeNames,"Apply theme");
    appearanceForm("Interface density","Customize the spacing throughout your workspace.","density-settings-form","density",{comfortable:"Comfortable",default:"Default",compact:"Compact"},"Apply");
    const security=section("Account & security","Manage your account and keep your workspace secure.","shield-check"), securityOptions=node("div","settings-options"); security.append(securityOptions);
    const hosted=()=>run(()=>native.openHostedPage({page:"settings"}));
    option(securityOptions,"Change password","Update your account password.").append(button("Change password",async()=>{ const box=node("div"); box.append(node("p","","Opening the secure password form…")); openDialog("Change password",box); try { await native.openHostedPage({page:"change-password"}); dialog.close(); } catch(error) { box.replaceChildren(node("p","","Could not open the password form. Check your connection and try again.")); } },"primary-button"));
    option(securityOptions,"Password recovery","Recover access to your account.").append(node("span", "settings-status", account.password_recovery_enabled === true ? "Enabled" : account.password_recovery_enabled === false ? "Unavailable" : "Unknown"));
    option(securityOptions,"Delete account","Permanently delete your account and workspace.").append(button("Delete account",hosted,"danger-button danger-outline"));
    view.append(layout);
}

const pages = { overview: overviewPage, tasks: tasksPage, projects: projectsPage, notes: notesPage, calendar: calendarPage, settings: settingsPage };

function workspaceFooter() {
    if (currentRoute() !== "settings") { const footer = node("footer", "footer", "Made for a more intentional life."); footer.append(node("span", "", "Daymark © 2026")); return footer; }
    const footer = node("footer", "footer global-footer"), brand = node("div", "global-footer-brand"), links = node("nav", "global-footer-links");
    brand.append(node("span", "", "Made for a more intentional life."), node("span", "", "Daymark © 2026"));
    links.setAttribute("aria-label", "Legal and support");
    for (const [label,page] of [["Privacy","privacy"],["Terms","terms"],["Contact & Feedback","contact"]]) { const a=node("a","",label); a.href="#"; a.addEventListener("click",e=>{e.preventDefault();run(()=>native.openHostedPage({page}));}); links.append(a); }
    const android = node("a", "", "Android App"); android.href = "#"; android.addEventListener("click", e => { e.preventDefault(); run(() => native.openHostedPage({page:"android-app"})); }); links.prepend(android);
    footer.append(brand,links); return footer;
}
function updateNoteReadButtons() {
    for (const card of view.querySelectorAll(".note-card")) { const preview = card.querySelector(".note-preview"), read = card.querySelector("[data-read-note]"); if (preview && read) read.hidden = preview.scrollHeight <= preview.clientHeight + 1; }
}
window.addEventListener("resize", updateNoteReadButtons);
document.fonts?.ready.then(updateNoteReadButtons);
function render() {
    const route = currentRoute();
    document.title = routes[route] + " — Daymark";
    byId("breadcrumb").textContent = routes[route];
    for (const nav of document.querySelectorAll("[data-route]")) {
        nav.classList.toggle("active", nav.dataset.route === route);
        if (nav.dataset.route === route) nav.setAttribute("aria-current", "page");
        else nav.removeAttribute("aria-current");
    }
    syncRow.hidden = route !== "overview";
    const action = toolbarActions[route];
    toolbarAction.hidden = !action;
    if (action) {
        toolbarLabel.textContent = action[0];
        toolbarAction.className = action[2];
    }
    view.replaceChildren();
    pages[route]();
    requestAnimationFrame(() => { updateNoteReadButtons(); requestAnimationFrame(updateNoteReadButtons); });
    if (route !== "overview") view.append(workspaceFooter());
    window.lucide?.createIcons();
}

function syncDialog() {
    const box = node("div", "daymark-sync-confirmation");
    const { pending, conflicts, sync } = snapshot;
    box.append(node("p", "daymark-sync-summary", changeSummary(snapshot) + " · " + pending + " pending"));
    if (sync?.last_sync) box.append(node("p", "", "Last synchronized " + new Date(sync.last_sync).toLocaleString()));
    for (const conflict of conflicts || []) {
        const section = node("section", "daymark-conflict");
        const current = conflict.current?.fields;
        const label = conflict.fields.title || conflict.fields.name || conflict.basis.title || conflict.basis.name || conflict.kind;
        section.append(node("h3", "", label));
        section.append(node("p", "", "Your change is saved on this device. Review the values before resolving it."));
        for (const [key, value] of Object.entries(conflict.fields)) {
            section.append(node("p", "daymark-note-body", "Your " + key.replaceAll("_", " ") + " · " + (value ?? "empty")));
            if (current) section.append(node("p", "daymark-note-body", "Server value · " + (current[key] ?? "empty")));
        }
        const resolve = (resolution) => run(async () => {
            await native.resolveConflict({ generation: snapshot.generation, operation_id: conflict.operation_id,
                resolution, shown_revision: conflict.current?.revision });
            await refresh(true);
            syncDialog();
        }, true);
        section.append(button("Keep server version", () => resolve("keep_server")));
        if (current && conflict.action !== "create") section.append(button("Apply my changes", () => resolve("apply_mine")));
        if (conflict.kind !== "preferences" && conflict.action !== "delete") {
            section.append(button("Recover as new " + conflict.kind, () => resolve("recover_new")));
        }
        box.append(section);
    }
    const retryButton = button("Retry sync", () => run(async () => { await native.sync({ manual: true }); dialog.close(); }, true), "primary-button");
    retryButton.classList.add("daymark-retry-sync");
    box.append(retryButton);
    const divider = node("div", "daymark-sync-divider");
    divider.setAttribute("aria-hidden", "true");
    box.prepend(divider);
    openDialog("Synchronization", box);
}

function drawer(open) {
    document.body.classList.toggle("mobile-nav-open", open);
    byId("mobile-menu-toggle").setAttribute("aria-expanded", String(open));
    byId("mobile-sidebar-backdrop").setAttribute("aria-hidden", String(!open));
    if (open) byId("mobile-sidebar-close").focus({ preventScroll: true });
    updateBarColors();
}

function displayWorkspace() {
    byId("entry").hidden = true;
    byId("workspace").hidden = false;
    const values = preferences();
    document.body.dataset.theme = values.theme || "stone";
    document.body.dataset.density = values.density || "default";
    byId("account-name").textContent = values.full_name || "";
    byId("account-initial").textContent = values.full_name?.slice(0, 1).toUpperCase() || "D";
    const syncLabel = changeSummary(snapshot);
    syncButton.textContent = (syncLabel === "Synchronization error" ? "Sync error" : syncLabel) + (snapshot.pending ? " · " + snapshot.pending : "");
    syncButton.setAttribute("aria-label", syncLabel + (snapshot.pending ? ", " + snapshot.pending + " pending" : ""));
    updateBarColors();
}

function updateBarColors() {
    const colors = getComputedStyle(document.body);
    bars?.setColors({ statusBar: colors.getPropertyValue(document.body.classList.contains("mobile-nav-open") ? "--sidebar" : "--background").trim() || "#242522",
        navigationBar: colors.getPropertyValue("--sidebar").trim() || "#1D1E1B" }).catch(() => {});
}

let showApprovalCode = false;
const approvalToggle = document.createElement("button");
approvalToggle.type = "button";
approvalToggle.className = "daymark-auth-link daymark-approval-toggle";
approvalToggle.textContent = "Already have a sign-in code?";
approvalToggle.hidden = true;
byId("approval-form").before(approvalToggle);
approvalToggle.addEventListener("click", () => {
    showApprovalCode = true;
    displayEntry();
    byId("approval-code").focus();
});

function displayEntry() {
    const signed = snapshot?.signed_in;
    const online = snapshot?.online;
    byId("workspace").hidden = true;
    syncRow.hidden = true;
    toolbarAction.hidden = true;
    view.replaceChildren();
    byId("account-name").textContent = "";
    byId("account-initial").textContent = "";
    byId("entry").hidden = false;
    document.body.dataset.theme = "stone";
    document.body.dataset.density = "default";
    bars?.setColors({ statusBar: "#242522", navigationBar: "#1D1E1B" }).catch(() => {});
    byId("entry-title").textContent = signed ? "Preparing your workspace" : "Sign in to Daymark";
    byId("entry-message").textContent = signed
        ? online ? "Daymark is downloading your workspace." : "Connect to finish downloading this workspace."
        : online ? "Continue through Daymark in your browser." : "Connect to the internet to sign in.";
    byId("entry-actions").hidden = Boolean(signed);
    const pending = !signed && Boolean(snapshot?.sign_in_pending);
    if (!pending) showApprovalCode = false;
    approvalToggle.hidden = !pending || showApprovalCode;
    byId("approval-form").hidden = !pending || !showApprovalCode;
    // Keep initial loading uncluttered while allowing account recovery if it stalls.
    const syncStatus = snapshot?.sync?.status;
    byId("entry-sync").hidden = !(signed && online && syncStatus === "error");
    byId("entry-logout").hidden = !(signed && (!online || syncStatus === "error"));
    window.lucide?.createIcons();
}

function reportRenderFailure(error) {
    refreshIssue = "render";
    console.error("Daymark workspace rendering failed", error);
    if (snapshot?.sync?.ready) notice("Could not display this page. Try navigating again.");
    else byId("entry-message").textContent = "Could not display the Daymark workspace.";
}

async function refreshOnce(force) {
    const epoch = uiEpoch;
    let next;
    try {
        const heartbeat = force ? null : await native.heartbeat();
        if (epoch !== uiEpoch) return;
        if (!refreshIssue && heartbeat && snapshot && snapshot.change === heartbeat.change && snapshot.online === heartbeat.online) return;
        next = await native.snapshot();
    } catch (error) {
        if (epoch !== uiEpoch) return;
        refreshIssue = "storage";
        console.error("Daymark native workspace read failed", error);
        if (snapshot?.sync?.ready) notice("Local storage could not be read. Your saved changes have been left on this device.");
        else byId("entry-message").textContent = "Daymark could not open its local storage.";
        return;
    }
    if (epoch !== uiEpoch) return;
    const reconnected = next.online && snapshot && !snapshot.online;
    try {
        const identityChanged = snapshot && snapshot.generation !== next.generation;
        const repaint = force || refreshIssue === "render" || !snapshot || identityChanged || next.sync?.ready !== snapshot.sync?.ready
            || JSON.stringify(next.records) !== JSON.stringify(snapshot.records)
            || JSON.stringify(next.account_profile) !== JSON.stringify(snapshot.account_profile);
        if (refreshIssue || identityChanged) notice("");
        refreshIssue = undefined;
        if (identityChanged) {
            if (dialog.open) dialog.close();
            content.replaceChildren();
            showApprovalCode = false;
            byId("approval-code").value = "";
            drawer(false);
            history.replaceState(null, "", "#overview");
            taskOptions = { filter: "all", search: "", sort: "recent" };
            selectedDay = undefined;
            calendarKey = undefined;
            settingsDirty = false;
            lastPage = "overview";
        }
        snapshot = next;
        if (!next.signed_in || !next.sync?.ready) {
            displayEntry();
        } else {
            displayWorkspace();
            if (repaint && !(currentRoute() === "settings" && settingsDirty)) render();
        }
    } catch (error) {
        reportRenderFailure(error);
    }
    if (next.signed_in && reconnected) requestSync();
}

function refresh(force = false) {
    if (!native) return Promise.resolve();
    queuedForce ||= force;
    if (!refreshPromise) {
        refreshPromise = (async () => {
            try {
                do {
                    const forceNext = queuedForce;
                    queuedForce = false;
                    await refreshOnce(forceNext);
                } while (queuedForce);
            } finally {
                refreshPromise = undefined;
            }
        })();
    }
    return refreshPromise;
}

function requestSync() {
    return native.sync().catch(error => console.error("Daymark could not schedule synchronization", error));
}

function signOut() {
    const generation = snapshot.generation;
    const box = node("div", "daymark-logout-confirmation");
    box.append(node("p", "", snapshot.pending
        ? "Your pending changes will stay encrypted on this device until you sign in again with this account."
        : "You can sign in again any time you’re online."));
    let discard;
    if (snapshot.pending) {
        discard = node("input");
        discard.type = "checkbox";
        const label = node("label", "daymark-logout-checkbox");
        label.append(discard, node("span", "", "Permanently discard pending changes from this device"));
        box.append(label);
    }
    box.append(button("Log out", () => run(async () => {
        if (discard?.checked && !window.confirm("Permanently discard these unsynchronized changes?")) return;
        await native.signOut({ generation, discard_pending: Boolean(discard?.checked) });
        uiEpoch++;
        content.replaceChildren();
        dialog.close();
        snapshot = undefined;
        history.replaceState(null, "", "#overview");
        drawer(false);
        taskOptions = { filter: "all", search: "", sort: "recent" };
        selectedDay = calendarKey = undefined;
        settingsDirty = false;
        lastPage = "overview";
        refreshIssue = undefined;
        displayEntry();
        await refresh(true);
    }, true), "primary-button"));
    openDialog("Log out of Daymark", box);
}

byId("login").addEventListener("click", async () => {
    try {
        await native.beginSignIn();
        showApprovalCode = true;
        await refresh(true);
    } catch {
        byId("entry-message").textContent = "Could not start sign-in. Connect to Daymark and retry.";
    }
});
byId("approval-form").addEventListener("submit", async (event) => {
    event.preventDefault();
    try {
        await native.completeSignIn({ code: byId("approval-code").value });
        showApprovalCode = false;
        byId("approval-code").value = "";
        await refresh(true);
    } catch {
        byId("entry-message").textContent = "The code could not be verified. Check your connection or start sign-in again.";
    }
});
for (const control of document.querySelectorAll("[data-hosted]")) {
    control.addEventListener("click", () => native?.openHostedPage({ page: control.dataset.hosted }));
}
byId("entry-sync").addEventListener("click", () => native?.sync());
byId("entry-logout").addEventListener("click", signOut);
byId("sign-out").addEventListener("click", signOut);
syncButton.addEventListener("click", syncDialog);
toolbarAction.addEventListener("click", () => {
    const action = toolbarActions[currentRoute()];
    if (action && snapshot?.signed_in && snapshot.sync?.ready) editor(action[1]);
});
byId("mobile-menu-toggle").addEventListener("click", () => drawer(true));
byId("mobile-sidebar-close").addEventListener("click", () => drawer(false));
byId("mobile-sidebar-backdrop").addEventListener("click", () => drawer(false));
byId("dialog-close").addEventListener("click", () => dialog.close());
dialog.addEventListener("close", () => {
    if (!dialog.open) content.replaceChildren();
});
window.addEventListener("hashchange", () => {
    drawer(false);
    settingsDirty = false;
    if (dialog.open) dialog.close();
    if (snapshot?.signed_in && snapshot.sync?.ready) {
        try { render(); }
        catch (error) { reportRenderFailure(error); }
    }
    lastPage = currentRoute();
});
app?.addListener("backButton", ({ canGoBack }) => {
    if (dialog.open) dialog.close();
    else if (document.body.classList.contains("mobile-nav-open")) drawer(false);
    else if (canGoBack && snapshot?.signed_in && lastPage !== "overview") history.back();
    else if (snapshot?.signed_in && currentRoute() !== "overview") location.replace("#overview");
    else app.exitApp();
});
app?.addListener("resume", () => refresh(true));
window.addEventListener("online", () => refresh(true));
window.addEventListener("offline", () => refresh(true));
if (native) {
    refresh(true);
    setInterval(() => { if (!document.hidden) refresh(); }, 1500);
} else {
    byId("entry-message").textContent = "Open this workspace in Daymark for Android.";
}
window.lucide?.createIcons();
