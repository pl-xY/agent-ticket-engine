const state = {
    userId: null,
    currentRunId: null,
};

/* ------------------------------------------------------------------ */
/* 基础请求：所有 /api 请求都带 X-User-Id，身份由服务端校验               */
/* ------------------------------------------------------------------ */
async function api(path, options = {}) {
    const headers = Object.assign(
        { 'Content-Type': 'application/json' },
        options.headers || {}
    );
    if (state.userId) {
        headers['X-User-Id'] = String(state.userId);
    }

    const res = await fetch(path, { ...options, headers });
    const text = await res.text();
    let body = null;
    if (text) {
        try {
            body = JSON.parse(text);
        } catch (e) {
            body = text;
        }
    }

    if (!res.ok) {
        const message = body && body.message ? body.message : res.statusText;
        throw new Error(message || `HTTP ${res.status}`);
    }
    return body;
}

function escapeHtml(value) {
    return String(value == null ? '' : value)
        .replaceAll('&', '&amp;')
        .replaceAll('<', '&lt;')
        .replaceAll('>', '&gt;')
        .replaceAll('"', '&quot;')
        .replaceAll("'", '&#39;');
}

function formatJson(value) {
    if (value == null) return '';
    try {
        return JSON.stringify(value, null, 2);
    } catch (e) {
        return String(value);
    }
}

/* ------------------------------------------------------------------ */
/* 用户列表                                                            */
/* ------------------------------------------------------------------ */
async function loadUsers() {
    const select = document.getElementById('userId');
    try {
        const users = await api('/api/public/users');
        if (!users || users.length === 0) {
            select.innerHTML = '<option value="">无用户</option>';
            return;
        }
        select.innerHTML = users.map(u => {
            const roles = u.roles ? ` · ${u.roles}` : '';
            return `<option value="${u.id}">${escapeHtml(u.username)}${escapeHtml(roles)}</option>`;
        }).join('');
        state.userId = select.value;
    } catch (err) {
        select.innerHTML = '<option value="">加载失败</option>';
        appendMessage('error', `加载用户失败：${err.message}`);
    }
}

/* ------------------------------------------------------------------ */
/* 对话                                                                */
/* ------------------------------------------------------------------ */
function appendMessage(role, text, meta) {
    const container = document.getElementById('messages');
    const hint = container.querySelector('.empty-hint');
    if (hint) hint.remove();

    const div = document.createElement('div');
    div.className = `msg ${role}`;
    div.textContent = text;
    if (meta) {
        const span = document.createElement('span');
        span.className = 'meta';
        span.textContent = meta;
        div.appendChild(span);
    }
    container.appendChild(div);
    container.scrollTop = container.scrollHeight;
}

// 同一页面内传输失败时，保留原请求键供同一用户重发相同消息。
const pendingRequests = new Map();

async function sendMessage(event) {
    event.preventDefault();
    const input = document.getElementById('message');
    const text = input.value.trim();
    if (!text) return;

    appendMessage('user', text);
    input.value = '';
    input.style.height = 'auto';

    const submission = JSON.stringify([state.userId, text]);
    const key = pendingRequests.get(submission) || crypto.getRandomValues(new Uint32Array(4)).join('-');
    pendingRequests.set(submission, key);
    try {
        const result = await api('/api/agent/runs', {
            method: 'POST',
            headers: { 'Idempotency-Key': key },
            body: JSON.stringify({ message: text }),
        });
        if (pendingRequests.get(submission) === key) pendingRequests.delete(submission);
        appendMessage('agent', result.answer || `（${result.status}）`,
            `runId=${result.runId} · runNo=${result.runNo} · status=${result.status}`);

        state.currentRunId = result.runId;
        document.getElementById('runIdInput').value = result.runId;
        await loadRun(result.runId);
    } catch (err) {
        appendMessage('error', `请求失败：${err.message}`);
    }
}

/* ------------------------------------------------------------------ */
/* Trace                                                               */
/* ------------------------------------------------------------------ */
async function loadRun(runId) {
    if (!runId) return;
    try {
        const data = await api(`/api/agent/runs/${runId}`);
        state.currentRunId = Number(runId);
        renderRun(data.run);
        renderSteps(data.steps || []);
    } catch (err) {
        document.getElementById('runSummary').innerHTML =
            `<div class="msg error">加载 run 失败：${escapeHtml(err.message)}</div>`;
        document.getElementById('steps').innerHTML = '';
    }
}

function renderRun(run) {
    const container = document.getElementById('runSummary');
    if (!run) {
        container.innerHTML = '<div class="empty-hint">没有找到 run</div>';
        return;
    }
    container.innerHTML = `
        <div class="run-card">
            <div class="row">
                <strong>${escapeHtml(run.runNo)}</strong>
                <span class="badge ${escapeHtml(run.status)}">${escapeHtml(run.status)}</span>
                <span class="muted">runId=${run.id}</span>
            </div>
            <div class="muted">user=${run.userId} · tokens=${run.totalTokens}/${run.tokenBudget} · step=${run.currentStep}</div>
            <div class="muted">created=${formatTime(run.createdAt)} · finished=${formatTime(run.finishedAt)}</div>
            ${run.errorMessage ? `<div class="muted" style="color:#ff9d97">${escapeHtml(run.errorMessage)}</div>` : ''}
        </div>`;
}

function renderSteps(steps) {
    const container = document.getElementById('steps');
    if (!steps.length) {
        container.innerHTML = '<div class="empty-hint">这个 run 还没有步骤。</div>';
        return;
    }
    container.innerHTML = steps.map(stepCard).join('');
}

function stepCard(step) {
    const args = formatJson(step.actionArgs);
    const observation = formatJson(step.observation);

    return `
        <div class="step ${escapeHtml(step.status)}">
            <div class="step-head">
                <span class="step-no">#${step.stepNo}</span>
                <span class="badge">${escapeHtml(step.stepType)}</span>
                <span class="badge ${escapeHtml(step.status)}">${escapeHtml(step.status)}</span>
                ${step.actionName ? `<code>${escapeHtml(step.actionName)}</code>` : ''}
                ${step.latencyMs != null ? `<span class="muted">${step.latencyMs}ms</span>` : ''}
                ${step.attempt ? `<span class="muted">attempt=${step.attempt}</span>` : ''}
            </div>
            ${step.decisionSummary ? `<div class="summary">${escapeHtml(step.decisionSummary)}</div>` : ''}
            ${step.idempotencyKey ? `<div class="muted mono key">key=${escapeHtml(step.idempotencyKey)}</div>` : ''}
            ${args ? `<details><summary>args</summary><pre>${escapeHtml(args)}</pre></details>` : ''}
            ${observation ? `<details><summary>observation</summary><pre>${escapeHtml(observation)}</pre></details>` : ''}
            ${step.errorMessage ? `<div class="error">${escapeHtml(step.errorMessage)}</div>` : ''}
        </div>`;
}

function formatTime(value) {
    if (!value) return '-';
    try {
        return new Date(value).toLocaleString();
    } catch (e) {
        return value;
    }
}

/* ------------------------------------------------------------------ */
/* 工单                                                                */
/* ------------------------------------------------------------------ */
async function openTickets() {
    const drawer = document.getElementById('ticketDrawer');
    const list = document.getElementById('ticketList');
    drawer.classList.remove('hidden');
    list.innerHTML = '<div class="muted">加载中…</div>';

    try {
        const tickets = await api('/api/tickets/mine');
        if (!tickets || tickets.length === 0) {
            list.innerHTML = '<div class="empty-hint">当前用户还没有工单。</div>';
            return;
        }
        list.innerHTML = tickets.map(t => `
            <div class="ticket">
                <div class="t-head">
                    <span class="t-no">${escapeHtml(t.ticketNo)}</span>
                    <span class="badge ${escapeHtml(t.status)}">${escapeHtml(t.status)}</span>
                </div>
                <div style="margin-top:5px">${escapeHtml(t.title)}</div>
                <div class="muted" style="margin-top:4px">
                    id=${t.id} · priority=${t.priority} · key=${escapeHtml(t.idempotencyKey)}
                </div>
            </div>`).join('');
    } catch (err) {
        list.innerHTML = `<div class="msg error">加载工单失败：${escapeHtml(err.message)}</div>`;
    }
}

/* ------------------------------------------------------------------ */
/* 故障注入                                                            */
/* ------------------------------------------------------------------ */
async function injectCrash() {
    const stateEl = document.getElementById('faultState');
    try {
        await api('/internal/debug/faults/crash-after-tool', { method: 'POST' });
        stateEl.textContent = '已注入：下一次工具执行成功后会模拟崩溃，run 将停在 RUNNING';
    } catch (err) {
        stateEl.textContent = `注入失败：${err.message}`;
    }
}

async function recoverRun() {
    const id = state.currentRunId || document.getElementById('runIdInput').value;
    if (!id) return;
    const stateEl = document.getElementById('faultState');
    try {
        const result = await api(`/internal/debug/recover/${id}`, { method: 'POST' });
        stateEl.textContent = `恢复结果：${result.outcome}`;
        await loadRun(id);
    } catch (err) {
        stateEl.textContent = `恢复失败：${err.message}`;
    }
}

/* ------------------------------------------------------------------ */
/* 事件绑定                                                            */
/* ------------------------------------------------------------------ */
document.addEventListener('DOMContentLoaded', () => {
    loadUsers().then(() => {
        const select = document.getElementById('userId');
        select.addEventListener('change', () => {
            state.userId = select.value;
        });
    });

    document.getElementById('chatForm').addEventListener('submit', sendMessage);

    const message = document.getElementById('message');
    message.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' && !e.shiftKey) {
            e.preventDefault();
            document.getElementById('chatForm').requestSubmit();
        }
    });

    document.getElementById('clearBtn').addEventListener('click', () => {
        document.getElementById('messages').innerHTML = '';
    });

    document.getElementById('loadRunBtn').addEventListener('click', () => {
        const id = document.getElementById('runIdInput').value;
        if (id) loadRun(id);
    });

    document.getElementById('refreshBtn').addEventListener('click', () => {
        const id = state.currentRunId || document.getElementById('runIdInput').value;
        if (id) loadRun(id);
    });

    document.getElementById('crashBtn').addEventListener('click', injectCrash);
    document.getElementById('recoverBtn').addEventListener('click', recoverRun);
    document.getElementById('ticketsBtn').addEventListener('click', openTickets);
    document.getElementById('closeDrawerBtn').addEventListener('click', () => {
        document.getElementById('ticketDrawer').classList.add('hidden');
    });
});