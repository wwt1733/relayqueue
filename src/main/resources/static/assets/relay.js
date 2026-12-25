const $ = (id) => document.getElementById(id);
const esc = (x) =>
    String(x ?? "").replace(
        /[&<>"']/g,
        (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c],
    );
const tm = (ms) => (ms > 0 ? new Date(ms).toLocaleTimeString("zh-CN", { hour12: false }) : "—");
const clock = (ms) => (ms > 0 ? new Date(ms).toLocaleString("zh-CN", { hour12: false }) : "—");
const warn = (msg) => {
    $("error").textContent = msg || "";
    $("error").hidden = !msg;
};
let apiKey = "";
async function api(path, data, method, allowed = []) {
    const headers = { "X-API-Key": apiKey || "local" };
    const opts = {
        headers,
        method: method || (data !== undefined ? "POST" : "GET"),
        cache: "no-store",
        signal: AbortSignal.timeout(15000),
    };
    if (data instanceof FormData) opts.body = data;
    else if (data !== undefined) {
        headers["Content-Type"] = "application/json";
        opts.body = JSON.stringify(data);
    }
    const r = await fetch("/api/" + path, opts);
    if (r.status === 401 || r.status === 403) {
        if (!$("auth").open) $("auth").showModal();
        throw Error("请使用有权限的访问密钥");
    }
    if (allowed.includes(r.status)) return null;
    const text = await r.text();
    let body = null;
    try {
        body = JSON.parse(text);
    } catch {
        body = text;
    }
    if (!r.ok)
        throw Error(
            (body?.error || (typeof body?.detail === "string" ? body.detail : "请求失败")) +
                " (" +
                r.status +
                ")",
        );
    return body;
}
function action(fn) {
    return async (ev) => {
        const button = ev?.currentTarget;
        if (button?.tagName === "BUTTON") button.disabled = true;
        warn("");
        try {
            await fn(ev);
        } catch (e) {
            warn(e.message);
        } finally {
            if (button?.tagName === "BUTTON") button.disabled = false;
        }
    };
}
function authentication(fn) {
    $("login").onclick = () => {
        $("secret").value = apiKey;
        $("auth").showModal();
    };
    $("access").onsubmit = action(async (e) => {
        e.preventDefault();
        apiKey = $("secret").value.trim();
        $("secret").value = "";
        $("auth").close();
        await fn();
    });
    $("cancel").onclick = () => $("auth").close();
}
const states = {
    QUEUED: "待领取",
    RUNNING: "执行中",
    RETRY: "等待重试",
    DEAD: "死信",
    DONE: "成功",
    CANCELLED: "已取消",
};
const actions = { ...states, CLAIMED: "执行器领取", ENQUEUED: "提交入队", REPLAY: "从死信重放" };
const statusChip = (s) =>
    '<span class="pill ' +
    ({ DEAD: "fail", DONE: "success", CANCELLED: "idle", RETRY: "warn", QUEUED: "idle" }[s] || "") +
    '">' +
    esc(states[s]) +
    "</span>";
let lane = "demo",
    config,
    selected,
    jobs = [],
    schedules = [],
    started = false,
    updating = 0,
    selection = 0;
const uid = () => crypto.randomUUID().slice(0, 8);
const title = (s) => (s.startsWith("~replay:") ? "重放 " + s.slice(8, 16) : s.replace("~cron:", "定时 "));
function stats(totals) {
    const n = (state) => totals.find((x) => x.lane === lane && x.state === state)?.total || 0;
    const total = Object.keys(states).reduce((sum, s) => sum + n(s), 0) || 1;
    const pairs = [
        ["等待领取与重试", n("QUEUED") + n("RETRY"), total],
        ["执行中 / 容量", n("RUNNING"), config.capacity],
        ["执行成功", n("DONE"), total],
        ["进入死信", n("DEAD"), total],
    ];
    $("stats").innerHTML = pairs
        .map(
            ([k, v, t], i) =>
                '<div class="stat"><span>' +
                k +
                '</span><div class="num">' +
                v +
                (i === 1 ? "<small> / " + t + "</small>" : "") +
                '</div><div class="bar"><i style="width:' +
                Math.min(100, (v * 100) / t) +
                '%"></i></div></div>',
        )
        .join("");
    $("health").className = "pill " + (config.paused ? "warn" : "success");
    $("health").textContent = config.paused ? "暂停" : "运行中";
    $("limits").textContent = "租约 " + config.leaseMs / 1000 + " 秒";
    $("toggle").textContent = config.paused ? "恢复领取" : "暂停领取";
    $("demo").hidden = lane !== "demo";
}
function list() {
    $("rows").innerHTML =
        jobs
            .map(
                (j) =>
                    '<tr class="' +
                    (selected === j.id ? "selected" : "") +
                    '"><td><button data-id="' +
                    j.id +
                    '" class="mono" title="' +
                    esc(j.key) +
                    '">' +
                    esc(title(j.key)) +
                    '</button></td><td class="mono">' +
                    esc(j.work.handler) +
                    "</td><td>" +
                    statusChip(j.state) +
                    '</td><td class="mono">' +
                    j.attempts +
                    " / " +
                    j.work.maxAttempts +
                    '</td><td class="mono muted">' +
                    tm(j.updatedMs) +
                    "</td></tr>",
            )
            .join("") ||
        '<tr><td class="empty" colspan="5">当前队列为空。可提交任务或运行故障演练。</td></tr>';
}
async function details(id) {
    const token = ++selection;
    selected = id;
    list();
    if (!id) {
        $("state").textContent = "";
        $("detail").innerHTML = '<p class="empty">选择一项任务查看执行历史</p>';
        return;
    }
    const [j, h] = await Promise.all([api("jobs/" + id), api("jobs/" + id + "/history")]);
    if (token !== selection) return;
    $("state").innerHTML = statusChip(j.state);
    const info = [
        ["处理器", j.work.handler],
        ["优先级", j.work.priority],
        ["已尝试", j.attempts + " / " + j.work.maxAttempts],
        ["执行器", j.owner || "—"],
    ];
    if (j.deadlineMs) info.push(["租约截止", tm(j.deadlineMs)]);
    if (["QUEUED", "RETRY"].includes(j.state)) info.push(["预计可领取", clock(j.dueMs)]);
    const open = $("detail").querySelector("details")?.open;
    $("detail").innerHTML =
        "<h3>" +
        esc(title(j.key)) +
        '</h3><code class="muted small">' +
        j.id +
        "</code>" +
        '<dl class="meta">' +
        info.map(([k, v]) => "<dt>" + k + '</dt><dd class="mono">' + esc(v) + "</dd>").join("") +
        "</dl>" +
        (j.outcome ? '<div class="summary small"><b>最近结果</b><p>' + esc(j.outcome) + "</p></div>" : "") +
        '<div class="actions">' +
        (j.state === "DEAD"
            ? '<button class="primary" id="replay">重放死信</button>'
            : ["DONE", "CANCELLED"].includes(j.state)
              ? ""
              : '<button id="stop">取消任务</button>') +
        (j.replayOf ? '<button id="parent">原始任务</button>' : "") +
        "</div><details " +
        (open ? "open" : "") +
        '><summary class="muted small">查看任务参数</summary><pre>' +
        esc(JSON.stringify(j.work.payload, null, 2)) +
        "</pre></details>" +
        '<h3 style="margin-top:20px">执行记录</h3><ol>' +
        h
            .map(
                (r) =>
                    '<li><div class="between"><b>' +
                    esc(actions[r.action] || r.action) +
                    '</b><time class="mono small">' +
                    tm(r.atMs) +
                    '</time></div><p class="small muted">' +
                    esc(r.actor) +
                    " " +
                    esc(r.detail) +
                    "</p></li>",
            )
            .join("") +
        "</ol>";
    if ($("parent")) $("parent").onclick = action(() => details(j.replayOf));
    if ($("replay"))
        $("replay").onclick = action(async () => {
            const child = await api("jobs/" + id + "/replay", {});
            $("filter").value = "";
            selected = child.id;
            await refresh();
        });
    if ($("stop"))
        $("stop").onclick = action(async () => {
            await api("jobs/" + id + "/cancel", { expectedRevision: j.revision });
            await refresh();
        });
}
async function refresh() {
    const t = ++updating,
        tag = $("filter").value;
    const data = await Promise.all(
        [
            "lanes",
            "stats",
            "lanes/" + lane + "/jobs" + (tag ? "?state=" + tag : ""),
            "lanes/" + lane + "/workers",
            "lanes/" + lane + "/plans",
        ].map((p) => api(p)),
    );
    if (t !== updating) return;
    const [lanes, totals, rows, workers, plans] = data;
    config = lanes.find((x) => x.id === lane);
    $("lane").innerHTML = lanes
        .map((x) => "<option " + (x.id === lane ? "selected" : "") + ">" + esc(x.id) + "</option>")
        .join("");
    jobs = rows;
    schedules = plans;
    $("workers").innerHTML =
        workers
            .map(
                (w) =>
                    '<div class="between"><code>' +
                    esc(w.id) +
                    '</code><span class="muted small">最近联络 ' +
                    tm(w.lastSeenMs) +
                    "</span><span>已领 " +
                    w.claimed +
                    '</span><span class="pill idle">执行中 ' +
                    w.active +
                    "</span></div>",
            )
            .join("") || '<p class="empty">暂未检测到执行节点</p>';
    $("plans").hidden = !plans.length;
    $("schedules").innerHTML = plans
        .map(
            (x, i) =>
                '<div class="between"><b>' +
                esc(x.id) +
                "</b><code>" +
                esc(x.cron) +
                "</code><small>" +
                esc(x.zone) +
                "　" +
                x.shards +
                ' 分片</small><button data-plan="' +
                i +
                '">' +
                (x.enabled ? "停用" : "启用") +
                "</button></div>",
        )
        .join("");
    stats(totals);
    $("fresh").textContent = tm(Date.now()) + " 更新";
    if (tag && !jobs.some((j) => j.id === selected)) selected = null;
    await details(selected || jobs[0]?.id);
    started = true;
}
function submit(key, payload, delayMs = 0) {
    return api("lanes/" + lane + "/jobs", {
        key,
        delayMs,
        work: { handler: "delivery.record", payload, priority: 5, maxAttempts: 4, backoffMs: 700 },
    });
}
async function sample() {
    const prefix = uid();
    let target;
    for (let i = 1; i <= 9; i++) {
        const order = "DO-" + prefix + "-" + i;
        const payload = { order, content: "样例回执 " + i };
        if (i === 7 || i === 9) payload.fault = "after-write";
        if (i === 8) payload.content = "";
        const j = await submit(order, payload, i === 4 ? 60000 : 0);
        if (i === 9) target = j.id;
    }
    selected = target;
    $("filter").value = "";
    await refresh();
}
$("rows").onclick = action(async (e) => {
    const b = e.target.closest("button[data-id]");
    if (b) await details(b.dataset.id);
});
$("demo").onclick = action(sample);
$("refresh").onclick = action(refresh);
$("toggle").onclick = action(async () => {
    await api(
        "lanes/" + lane,
        {
            capacity: config.capacity,
            leaseMs: config.leaseMs,
            paused: !config.paused,
            expectedRevision: config.revision,
        },
        "PUT",
    );
    await refresh();
});
$("lane").onchange = action(async (e) => {
    lane = e.target.value;
    selected = null;
    await refresh();
});
for (const [k, label] of Object.entries(states)) $("filter").add(new Option(label, k));
$("filter").onchange = action(async () => {
    selected = null;
    await refresh();
});
$("add").onclick = () => {
    $("business").value = $("requestKey").value = "DO-" + uid();
    $("create").showModal();
};
$("newJob").onsubmit = action(async (e) => {
    e.preventDefault();
    $("create").close();
    const job = await submit(
        $("requestKey").value,
        { order: $("business").value, content: $("content").value },
        +$("delay").value * 1000,
    );
    selected = job.id;
    $("filter").value = "";
    await refresh();
});
$("plan").onclick = () => {
    $("planId").value = "report" + uid();
    $("scheduler").showModal();
};
$("planForm").onsubmit = action(async (e) => {
    e.preventDefault();
    $("scheduler").close();
    await api(
        "lanes/" + lane + "/plans/" + $("planId").value,
        {
            cron: $("cron").value,
            zone: $("zone").value,
            shards: +$("shards").value,
            work: { handler: "delivery.summary", payload: {}, priority: 3, maxAttempts: 3, backoffMs: 2000 },
            enabled: true,
            expectedRevision: 0,
        },
        "PUT",
    );
    await refresh();
});
$("schedules").onclick = action(async (e) => {
    const b = e.target.closest("button[data-plan]");
    if (!b) return;
    const { cron, zone, shards, work, id, revision, enabled } = schedules[+b.dataset.plan];
    await api(
        "lanes/" + lane + "/plans/" + id,
        { cron, zone, shards, work, enabled: !enabled, expectedRevision: revision },
        "PUT",
    );
    await refresh();
});
document.querySelectorAll("[data-close]").forEach((el) => (el.onclick = () => $(el.dataset.close).close()));
authentication(refresh);
action(refresh)();
setInterval(() => {
    if (started && !document.hidden && !document.querySelector("dialog[open]"))
        refresh().catch((e) => {
            started = false;
            warn(e.message);
        });
}, 3000);
