'use strict';

(() => {
  const state = {
    staff: null,
    tab: 'open',
    appeals: { open: [], mine: [], closed: [] },
    currentAppealId: null,
    pendingDecision: null,
    pollTimer: null
  };

  const $ = id => document.getElementById(id);

  function escapeHtml(str) {
    return String(str ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatDateTime(ms) {
    const d = new Date(Number(ms));
    const pad = n => String(n).padStart(2, '0');
    return `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()} | ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }

  function statusBadge(status) {
    const labels = {
      OPEN: ['Offen', 'open'],
      IN_PROGRESS: ['In Bearbeitung', 'in_progress'],
      ACCEPTED: ['Angenommen', 'accepted'],
      SHORTENED: ['Verkürzt', 'shortened'],
      DENIED: ['Abgelehnt', 'denied']
    };
    const [text, cls] = labels[status] || [status, 'open'];
    return `<span class="badge ${cls}">${escapeHtml(text)}</span>`;
  }

  function typeLabel(type) {
    return type === 'BAN' ? 'Bann' : 'Chatbann';
  }

  async function api(url, opts = {}) {
    const res = await fetch(url, {
      headers: { 'Content-Type': 'application/json' },
      credentials: 'same-origin',
      ...opts
    });
    const body = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(body.error || 'Ein Fehler ist aufgetreten.');
    return body;
  }

  function stopPoll() {
    if (state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
    }
  }

  async function init() {
    const me = await api('/ea/api/staff/me');
    if (!me.authenticated) {
      $('staffAppView').classList.add('hidden');
      $('staffLoginView').classList.remove('hidden');
      return;
    }
    state.staff = me.staff;
    $('staffLoginView').classList.add('hidden');
    $('staffAppView').classList.remove('hidden');

    $('staffAvatar').src = me.staff.avatarUrl;
    $('staffMcName').textContent = me.staff.mcUsername;
    $('staffRoleBadge').textContent = me.staff.role === 'ADMIN' ? 'Admin' : 'Mod';
    $('navAccountsBtn').classList.toggle('hidden', me.staff.role !== 'ADMIN');

    await refreshAppeals();
    switchTab('open');
  }

  async function refreshAppeals() {
    const data = await api('/ea/api/staff/appeals');
    state.appeals = data;
    $('countOpen').textContent = data.open.length;
    $('countMine').textContent = data.mine.length;
    $('countClosed').textContent = data.closed.length;
    if (['open', 'mine', 'closed'].includes(state.tab) && $('staffDetailSection').classList.contains('hidden')) {
      renderAppealsList();
    }
  }

  function switchTab(tab) {
    stopPoll();
    state.tab = tab;
    state.currentAppealId = null;

    document.querySelectorAll('.nav-btn').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.tab === tab);
    });

    const titles = {
      open: 'Offene Entbannungsanträge',
      mine: 'Deine Entbannungsanträge',
      closed: 'Abgeschlossene Anträge',
      accounts: 'Team-Konten verwalten'
    };
    $('staffPageTitle').textContent = titles[tab] || 'Dashboard';

    $('staffDetailSection').classList.add('hidden');
    $('staffAccountsSection').classList.toggle('hidden', tab !== 'accounts');
    $('staffListSection').classList.toggle('hidden', tab === 'accounts');

    if (tab === 'accounts') {
      loadAccounts();
    } else {
      refreshAppeals().then(renderAppealsList);
    }
  }

  function renderAppealsList() {
    const list = state.appeals[state.tab] || [];
    const container = $('staffAppealsContainer');

    if (list.length === 0) {
      const emptyTexts = {
        open: 'Aktuell gibt es keine offenen Entbannungsanträge.',
        mine: 'Du hast aktuell keine geclaimten Entbannungsanträge.',
        closed: 'Noch keine abgeschlossenen Entbannungsanträge vorhanden.'
      };
      container.innerHTML = `<div class="empty-state">${emptyTexts[state.tab]}</div>`;
      return;
    }

    container.innerHTML = list.map(a => `
      <div class="staff-appeal-row" data-appeal-id="${a.id}">
        <div class="staff-appeal-player">
          <img src="${escapeHtml(a.playerAvatarUrl)}" alt="Kopf" />
          <div>
            <div style="font-weight:700;">
              ${escapeHtml(a.playerName)}
              <span style="color:var(--text-muted);font-weight:500;"> • ${typeLabel(a.punishmentType)} #${a.punishmentId}</span>
            </div>
            <div style="font-size:0.84rem;color:var(--text-muted);">
              Grund: <span style="color:#ff6b6b;font-weight:600;">${escapeHtml(a.reason || '-')}</span>
              • ${a.messageCount} ${a.messageCount === 1 ? 'Nachricht' : 'Nachrichten'}
              • ${formatDateTime(a.updatedAt)}
            </div>
          </div>
        </div>
        <div style="display:flex;align-items:center;gap:10px;">
          ${statusBadge(a.status)}
        </div>
      </div>
    `).join('');

    container.querySelectorAll('[data-appeal-id]').forEach(row => {
      row.onclick = () => openAppeal(Number(row.dataset.appealId));
    });
  }

  function renderDecisionBanner(msg) {
    const titles = {
      ACCEPT: 'Entbannungsantrag angenommen!',
      SHORTEN: 'Strafe wurde verkürzt!',
      DENY: 'Entbannungsantrag abgelehnt'
    };
    return `
      <div class="decision-card ${escapeHtml(msg.decisionType || '')}">
        <img src="/ea/assets/SWLegendeDE.png" alt="SWLegende.de Logo" />
        <div class="decision-server">SWLegende.de</div>
        <h3 class="decision-title">${escapeHtml(titles[msg.decisionType] || 'Entscheidung')}</h3>
        <p class="decision-body">${escapeHtml(msg.content)}</p>
        <div class="chat-meta">${escapeHtml(msg.senderLabel)} • ${formatDateTime(msg.createdAt)}</div>
      </div>
    `;
  }

  function categoryLabel(cat) {
    return cat === 'MISTAKE' ? 'Es gab einen Fehler' : 'Entschuldigung';
  }

  function formatShortTime(ms) {
    const d = new Date(Number(ms));
    const pad = n => String(n).padStart(2, '0');
    return `${pad(d.getDate())}.${pad(d.getMonth() + 1)} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  }

  async function openAppeal(appealId, silent = false) {
    state.currentAppealId = appealId;
    const data = await api(`/ea/api/staff/appeals/${appealId}`);
    const { appeal, punishment, messages, chatlog, chatlogSnapshotId } = data;

    $('detailPlayerAvatar').src = appeal.playerAvatarUrl;
    $('detailPlayerName').textContent = appeal.playerName;
    $('detailAppealSubtitle').textContent = `Antrag #${appeal.id} • ${typeLabel(appeal.punishmentType)} #${appeal.punishmentId} • ${categoryLabel(appeal.appealCategory)} • Eingereicht am ${formatDateTime(appeal.createdAt)}`;
    $('detailStatusBadge').innerHTML = statusBadge(appeal.status);

    $('staffPunishmentGrid').innerHTML = punishment ? `
      <span class="detail-label">Typ:</span>
      <span class="detail-value">${typeLabel(punishment.type)}</span>
      <span class="detail-label">Art des Antrags:</span>
      <span class="detail-value">${escapeHtml(categoryLabel(appeal.appealCategory))}</span>
      <span class="detail-label">Grund:</span>
      <span class="detail-value reason">${escapeHtml(punishment.reason)}</span>
      <span class="detail-label">Bestraft von:</span>
      <span class="detail-value">${escapeHtml(punishment.actorName)}</span>
      <span class="detail-label">Ursprüngliche Dauer:</span>
      <span class="detail-value">${escapeHtml(punishment.durationText)}</span>
      <span class="detail-label">Verbleibende Zeit:</span>
      <span class="detail-value">${escapeHtml(punishment.remainingText)}</span>
      ${appeal.claimedByName ? `
        <span class="detail-label">Bearbeitet von:</span>
        <span class="detail-value">${escapeHtml(appeal.claimedByName)}</span>
      ` : ''}
    ` : '<span class="detail-label">Strafe nicht mehr in DB</span><span>-</span>';

    const claimArea = $('staffClaimActions');
    claimArea.innerHTML = '';
    if (appeal.status === 'OPEN') {
      const btn = document.createElement('button');
      btn.className = 'btn btn-primary';
      btn.textContent = 'Antrag claimen & bearbeiten';
      btn.onclick = async () => {
        btn.disabled = true;
        try {
          await api(`/ea/api/staff/appeals/${appeal.id}/claim`, { method: 'POST' });
          await refreshAppeals();
          await openAppeal(appeal.id, true);
        } catch (err) {
          alert(err.message);
          btn.disabled = false;
        }
      };
      claimArea.appendChild(btn);
    } else if (appeal.status === 'IN_PROGRESS' && (appeal.isClaimedByMe || state.staff.role === 'ADMIN')) {
      const btn = document.createElement('button');
      btn.className = 'btn btn-secondary';
      btn.textContent = 'Claim freigeben';
      btn.onclick = async () => {
        btn.disabled = true;
        try {
          await api(`/ea/api/staff/appeals/${appeal.id}/unclaim`, { method: 'POST' });
          await refreshAppeals();
          switchTab('open');
        } catch (err) {
          alert(err.message);
          btn.disabled = false;
        }
      };
      claimArea.appendChild(btn);
    }

    const canAct = appeal.status === 'IN_PROGRESS' && (appeal.isClaimedByMe || state.staff.role === 'ADMIN');
    $('staffDecisionPanel').classList.toggle('hidden', !canAct);
    $('staffReplyBox').classList.toggle('hidden', !canAct);

    $('staffChatFeed').innerHTML = messages.map(m => {
      if (m.senderType === 'DECISION') {
        return renderDecisionBanner(m);
      }
      const cls = m.senderType === 'STAFF' ? 'outgoing' : 'incoming';
      return `
        <div class="chat-msg ${cls}">
          <div class="chat-meta">
            <span>${escapeHtml(m.senderLabel)}</span>
            <span>•</span>
            <span>${formatDateTime(m.createdAt)}</span>
          </div>
          <div class="chat-bubble">${escapeHtml(m.content)}</div>
        </div>
      `;
    }).join('');

    // 24h Chatlog-Seitenpanel nur für Mute-Entbannungsanträge anzeigen
    const detailGrid = $('staffDetailGrid');
    const chatlogPanel = $('staffChatlogPanel');
    if (appeal.punishmentType === 'MUTE') {
      detailGrid.classList.add('has-chatlog');
      chatlogPanel.classList.remove('hidden');
      const entries = Array.isArray(chatlog) ? chatlog : [];
      $('staffChatlogCount').textContent = `${entries.length} ${entries.length === 1 ? 'Nachricht' : 'Nachrichten'}`;
      $('staffChatlogSubtitle').textContent = chatlogSnapshotId
        ? `Snapshot #${chatlogSnapshotId} • Letzte 24h vor dem Mute`
        : 'Letzte 24 Stunden vor dem Mute';

      if (entries.length === 0) {
        $('staffChatlogList').innerHTML = '<div class="chatlog-empty">Keine Chat-Nachrichten in den letzten 24 Stunden vor diesem Mute gespeichert.</div>';
      } else {
        $('staffChatlogList').innerHTML = entries.map(entry => `
          <div class="chatlog-entry">
            <div class="chatlog-entry-meta">
              <span class="chatlog-time">${formatShortTime(entry.createdAt)}</span>
              <span class="chatlog-server">${escapeHtml(entry.server)}</span>
            </div>
            <div class="chatlog-text">${escapeHtml(entry.message)}</div>
          </div>
        `).join('');
      }
    } else {
      detailGrid.classList.remove('has-chatlog');
      chatlogPanel.classList.add('hidden');
    }

    if (!silent) {
      $('staffListSection').classList.add('hidden');
      $('staffAccountsSection').classList.add('hidden');
      $('staffDetailSection').classList.remove('hidden');
      stopPoll();
      state.pollTimer = setInterval(() => {
        if (state.currentAppealId === appealId) {
          openAppeal(appealId, true).catch(() => {});
        }
      }, 5000);
    }
  }

  function openDecisionModal(type) {
    state.pendingDecision = type;
    $('decisionModalError').classList.add('hidden');
    $('decisionDurationInput').value = '';

    const config = {
      ACCEPT: {
        title: 'Entbannungsantrag annehmen',
        desc: 'Der Spieler wird sofort automatisch auf dem Minecraft-Server entbannt / entmutet und erhält die offizielle SWLegende.de Annahme-Nachricht.',
        btnText: 'Jetzt annehmen & aufheben',
        btnClass: 'btn btn-success',
        showDuration: false,
        templates: [
          ['TEAM_ERROR', 'Fehler vom Team (Fehlbann / Fehlmute)'],
          ['APOLOGY_ACCEPTED', 'Entschuldigung angenommen'],
          ['NONE', 'Keine Vorlage (nur Entscheidungs-Banner)']
        ]
      },
      SHORTEN: {
        title: 'Strafe verkürzen',
        desc: 'Gib die neue verbleibende Dauer an (z. B. 12h, 1d, 3d, 7d, 14d, 1M). Die Strafe wird automatisch auf dem Server angepasst.',
        btnText: 'Strafe verkürzen',
        btnClass: 'btn btn-warning',
        showDuration: true,
        templates: [
          ['SHORTEN_STANDARD', 'Standard-Antwort (Strafe verkürzt)'],
          ['NONE', 'Keine Vorlage (nur Entscheidungs-Banner)']
        ]
      },
      DENY: {
        title: 'Entbannungsantrag ablehnen',
        desc: 'Der Antrag wird geschlossen, die Strafe bleibt unverändert bestehen und der Spieler erhält die Ablehnungs-Nachricht.',
        btnText: 'Jetzt ablehnen',
        btnClass: 'btn btn-danger',
        showDuration: false,
        templates: [
          ['DENY_STANDARD', 'Standard-Antwort (Antrag abgelehnt)'],
          ['DENY_INSUFFICIENT', 'Unzureichende Begründung / Keine Einsicht'],
          ['NONE', 'Keine Vorlage (nur Entscheidungs-Banner)']
        ]
      }
    }[type];

    $('decisionModalTitle').textContent = config.title;
    $('decisionModalDesc').textContent = config.desc;
    $('decisionDurationField').classList.toggle('hidden', !config.showDuration);
    $('decisionDurationInput').required = config.showDuration;
    $('decisionTemplateSelect').innerHTML = config.templates
      .map(([val, label]) => `<option value="${escapeHtml(val)}">${escapeHtml(label)}</option>`)
      .join('');
    $('decisionModalSubmit').textContent = config.btnText;
    $('decisionModalSubmit').className = config.btnClass;
    $('decisionModal').classList.remove('hidden');
  }

  async function loadAccounts() {
    const data = await api('/ea/api/staff/accounts');
    const container = $('accountsList');
    container.innerHTML = data.accounts.map(acc => `
      <div class="account-row">
        <div class="staff-appeal-player">
          <img src="${escapeHtml(acc.avatarUrl)}" alt="Kopf" style="width:34px;height:34px;" />
          <div>
            <div style="font-weight:700;">${escapeHtml(acc.mcUsername)} <span style="color:var(--text-muted);font-weight:400;">(@${escapeHtml(acc.username)})</span></div>
            <div style="font-size:0.78rem;color:var(--text-muted);">${acc.role === 'ADMIN' ? 'Administrator' : 'Moderator'}</div>
          </div>
        </div>
        ${
          acc.id !== state.staff.id
            ? `<button type="button" class="btn btn-danger" style="padding:6px 10px;font-size:0.8rem;" data-del-acc="${acc.id}">Löschen</button>`
            : '<span class="badge accepted">Du</span>'
        }
      </div>
    `).join('');

    container.querySelectorAll('[data-del-acc]').forEach(btn => {
      btn.onclick = async () => {
        if (!confirm('Dieses Team-Konto wirklich löschen?')) return;
        await api(`/ea/api/staff/accounts/${btn.dataset.delAcc}`, { method: 'DELETE' });
        await loadAccounts();
      };
    });
  }

  // ---------------- Event Handlers ----------------

  $('staffLoginForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('staffLoginError');
    errEl.classList.add('hidden');
    const btn = $('staffLoginBtn');
    btn.disabled = true;
    try {
      await api('/ea/api/staff/login', {
        method: 'POST',
        body: JSON.stringify({
          username: $('staffUserInput').value,
          password: $('staffPassInput').value
        })
      });
      $('staffPassInput').value = '';
      await init();
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  $('staffLogoutBtn').addEventListener('click', async () => {
    stopPoll();
    await api('/ea/api/staff/logout', { method: 'POST' }).catch(() => {});
    await init();
  });

  document.querySelectorAll('.nav-btn').forEach(btn => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });

  $('staffBackBtn').addEventListener('click', () => switchTab(state.tab));

  $('staffReplyForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('staffReplyError');
    errEl.classList.add('hidden');
    const btn = $('staffReplySubmitBtn');
    const input = $('staffReplyInput');
    btn.disabled = true;
    try {
      await api(`/ea/api/staff/appeals/${state.currentAppealId}/messages`, {
        method: 'POST',
        body: JSON.stringify({ content: input.value })
      });
      input.value = '';
      await openAppeal(state.currentAppealId, true);
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  $('btnDecisionAccept').addEventListener('click', () => openDecisionModal('ACCEPT'));
  $('btnDecisionShorten').addEventListener('click', () => openDecisionModal('SHORTEN'));
  $('btnDecisionDeny').addEventListener('click', () => openDecisionModal('DENY'));
  $('decisionModalCancel').addEventListener('click', () => $('decisionModal').classList.add('hidden'));

  $('decisionModalForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('decisionModalError');
    errEl.classList.add('hidden');
    const btn = $('decisionModalSubmit');
    btn.disabled = true;
    try {
      await api(`/ea/api/staff/appeals/${state.currentAppealId}/decision`, {
        method: 'POST',
        body: JSON.stringify({
          decision: state.pendingDecision,
          duration: $('decisionDurationInput').value,
          template: $('decisionTemplateSelect').value
        })
      });
      $('decisionModal').classList.add('hidden');
      await refreshAppeals();
      await openAppeal(state.currentAppealId, true);
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  $('createAccountForm').addEventListener('submit', async e => {
    e.preventDefault();
    const msgEl = $('accountFormMsg');
    msgEl.classList.add('hidden');
    const btn = $('createAccountBtn');
    btn.disabled = true;
    try {
      await api('/ea/api/staff/accounts', {
        method: 'POST',
        body: JSON.stringify({
          username: $('accUsername').value,
          mcUsername: $('accMcName').value,
          password: $('accPassword').value,
          role: $('accRole').value
        })
      });
      $('createAccountForm').reset();
      msgEl.className = 'alert success';
      msgEl.textContent = 'Team-Konto wurde erfolgreich erstellt!';
      await loadAccounts();
    } catch (err) {
      msgEl.className = 'alert error';
      msgEl.textContent = err.message;
    } finally {
      btn.disabled = false;
    }
  });

  // Periodically refresh sidebar counts every 10s
  setInterval(() => {
    if (state.staff) refreshAppeals().catch(() => {});
  }, 10000);

  init().catch(console.error);
})();
