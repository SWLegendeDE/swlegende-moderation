'use strict';

(() => {
  const state = {
    staff: null,
    tab: 'open',
    appeals: { open: [], mine: [], closed: [] },
    reports: { open: [], mine: [], closed: [] },
    currentAppealId: null,
    currentReportId: null,
    pendingDecision: null,
    pendingReportDecision: null,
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

  function isReportTab(tab) {
    return tab === 'reports_open' || tab === 'reports_mine' || tab === 'reports_closed';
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
    const isAdmin = me.staff.role === 'ADMIN';
    $('navAccountsBtn').classList.toggle('hidden', !isAdmin);
    $('navAccountsDivider').classList.toggle('hidden', !isAdmin);

    await Promise.all([refreshAppeals(), refreshReports()]);
    switchTab('open');
  }

  async function refreshAppeals() {
    const data = await api('/ea/api/staff/appeals');
    state.appeals = data;
    $('countOpen').textContent = data.open.length;
    $('countMine').textContent = data.mine.length;
    $('countClosed').textContent = data.closed.length;
    if (
      ['open', 'mine', 'closed'].includes(state.tab) &&
      $('staffDetailSection').classList.contains('hidden') &&
      $('staffReportDetailSection').classList.contains('hidden')
    ) {
      renderAppealsList();
    }
  }

  async function refreshReports() {
    const data = await api('/ea/api/staff/reports');
    state.reports = data;
    $('countReportsOpen').textContent = data.open.length;
    $('countReportsMine').textContent = data.mine.length;
    $('countReportsClosed').textContent = data.closed.length;
    if (
      isReportTab(state.tab) &&
      $('staffDetailSection').classList.contains('hidden') &&
      $('staffReportDetailSection').classList.contains('hidden')
    ) {
      renderReportsList();
    }
  }

  function switchTab(tab) {
    stopPoll();
    state.tab = tab;
    state.currentAppealId = null;
    state.currentReportId = null;

    document.querySelectorAll('.nav-btn').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.tab === tab);
    });

    const titles = {
      open: 'Offene Entbannungsanträge',
      mine: 'Deine Entbannungsanträge',
      closed: 'Abgeschlossene Anträge',
      reports_open: 'Offene Reports',
      reports_mine: 'Deine Reports',
      reports_closed: 'Abgeschlossene Reports',
      accounts: 'Team-Konten verwalten'
    };
    $('staffPageTitle').textContent = titles[tab] || 'Dashboard';

    $('staffDetailSection').classList.add('hidden');
    $('staffReportDetailSection').classList.add('hidden');
    $('staffAccountsSection').classList.toggle('hidden', tab !== 'accounts');
    $('staffListSection').classList.toggle('hidden', tab === 'accounts');

    if (tab === 'accounts') {
      loadAccounts();
    } else if (isReportTab(tab)) {
      refreshReports().then(renderReportsList);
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

  function renderReportsList() {
    const bucket = state.tab.replace('reports_', '');
    const list = state.reports[bucket] || [];
    const container = $('staffAppealsContainer');

    if (list.length === 0) {
      const emptyTexts = {
        open: 'Aktuell gibt es keine offenen Reports.',
        mine: 'Du hast aktuell keine geclaimten Reports.',
        closed: 'Noch keine abgeschlossenen Reports vorhanden.'
      };
      container.innerHTML = `<div class="empty-state">${emptyTexts[bucket]}</div>`;
      return;
    }

    container.innerHTML = list.map(r => `
      <div class="staff-appeal-row" data-report-id="${r.id}">
        <div class="staff-appeal-player">
          <img src="${escapeHtml(r.targetAvatarUrl)}" alt="Kopf" />
          <div>
            <div style="font-weight:700;">
              ${escapeHtml(r.targetName)}
              <span style="color:var(--text-muted);font-weight:500;"> • Report #${r.id} • ${escapeHtml(r.serverName)}</span>
            </div>
            <div style="font-size:0.84rem;color:var(--text-muted);">
              Grund: <span style="color:#ff6b6b;font-weight:600;">${escapeHtml(r.reason || '-')}</span>
              • Gemeldet von <span style="color:#38bdf8;font-weight:600;">${escapeHtml(r.reporterName)}</span>
              • ${formatDateTime(r.createdAt)}
            </div>
          </div>
        </div>
        <div style="display:flex;align-items:center;gap:10px;">
          ${statusBadge(r.status)}
        </div>
      </div>
    `).join('');

    container.querySelectorAll('[data-report-id]').forEach(row => {
      row.onclick = () => openReport(Number(row.dataset.reportId));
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

  function renderReportDecisionBanner(note) {
    const titles = {
      ACCEPT: 'Report bestätigt & abgeschlossen!',
      DENY: 'Report abgelehnt'
    };
    return `
      <div class="decision-card ${escapeHtml(note.decisionType || '')}">
        <img src="/ea/assets/SWLegendeDE.png" alt="SWLegende.de Logo" />
        <div class="decision-server">SWLegende.de</div>
        <h3 class="decision-title">${escapeHtml(titles[note.decisionType] || 'Entscheidung')}</h3>
        <p class="decision-body">${escapeHtml(note.content)}</p>
        <div class="chat-meta">${escapeHtml(note.senderLabel)} • ${formatDateTime(note.createdAt)}</div>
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
    state.currentReportId = null;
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
      $('staffReportDetailSection').classList.add('hidden');
      $('staffDetailSection').classList.remove('hidden');
      stopPoll();
      state.pollTimer = setInterval(() => {
        if (state.currentAppealId === appealId) {
          openAppeal(appealId, true).catch(() => {});
        }
      }, 5000);
    }
  }

  async function openReport(reportId, silent = false) {
    state.currentReportId = reportId;
    state.currentAppealId = null;
    const data = await api(`/ea/api/staff/reports/${reportId}`);
    const { report, notes, chatlog } = data;

    $('reportDetailPlayerAvatar').src = report.targetAvatarUrl;
    $('reportDetailPlayerName').textContent = report.targetName;
    $('reportDetailSubtitle').textContent = `Report #${report.id} • ${report.serverName} • Eingereicht am ${formatDateTime(report.createdAt)}`;
    $('reportDetailStatusBadge').innerHTML = statusBadge(report.status);

    $('staffReportInfoGrid').innerHTML = `
      <span class="detail-label">Gemeldeter Spieler:</span>
      <span class="detail-value">${escapeHtml(report.targetName)}</span>
      <span class="detail-label">Gemeldet von:</span>
      <span class="detail-value">${escapeHtml(report.reporterName)}</span>
      <span class="detail-label">Grund:</span>
      <span class="detail-value reason">${escapeHtml(report.reason)}</span>
      <span class="detail-label">Servername:</span>
      <span class="detail-value">${escapeHtml(report.serverName)}</span>
      <span class="detail-label">Report-ID:</span>
      <span class="detail-value">#${report.id}</span>
      ${report.claimedByName ? `
        <span class="detail-label">Bearbeitet von:</span>
        <span class="detail-value">${escapeHtml(report.claimedByName)}</span>
      ` : ''}
    `;

    renderReportEvidence(report);

    const claimArea = $('staffReportClaimActions');
    claimArea.innerHTML = '';
    if (report.status === 'OPEN') {
      const btn = document.createElement('button');
      btn.className = 'btn btn-primary';
      btn.textContent = 'Report claimen & bearbeiten';
      btn.onclick = async () => {
        btn.disabled = true;
        try {
          await api(`/ea/api/staff/reports/${report.id}/claim`, { method: 'POST' });
          await refreshReports();
          await openReport(report.id, true);
        } catch (err) {
          alert(err.message);
          btn.disabled = false;
        }
      };
      claimArea.appendChild(btn);
    } else if (report.status === 'IN_PROGRESS' && (report.isClaimedByMe || state.staff.role === 'ADMIN')) {
      const btn = document.createElement('button');
      btn.className = 'btn btn-secondary';
      btn.textContent = 'Claim freigeben';
      btn.onclick = async () => {
        btn.disabled = true;
        try {
          await api(`/ea/api/staff/reports/${report.id}/unclaim`, { method: 'POST' });
          await refreshReports();
          switchTab('reports_open');
        } catch (err) {
          alert(err.message);
          btn.disabled = false;
        }
      };
      claimArea.appendChild(btn);
    }

    const canAct = report.status === 'IN_PROGRESS' && (report.isClaimedByMe || state.staff.role === 'ADMIN');
    $('staffReportDecisionPanel').classList.toggle('hidden', !canAct);
    $('staffReportNoteBox').classList.toggle('hidden', !canAct);

    const feedEl = $('staffReportNotesFeed');
    if (!notes || notes.length === 0) {
      feedEl.innerHTML = '<div class="chatlog-empty">Noch keine Team-Notizen zu diesem Report vorhanden.</div>';
    } else {
      feedEl.innerHTML = notes.map(n => {
        if (n.senderType === 'DECISION') {
          return renderReportDecisionBanner(n);
        }
        return `
          <div class="chat-msg outgoing">
            <div class="chat-meta">
              <span>${escapeHtml(n.senderLabel)}</span>
              <span>•</span>
              <span>${formatDateTime(n.createdAt)}</span>
            </div>
            <div class="chat-bubble">${escapeHtml(n.content)}</div>
          </div>
        `;
      }).join('');
    }

    // 24h Chatlog des gemeldeten Spielers
    const entries = Array.isArray(chatlog) ? chatlog : [];
    $('staffReportChatlogCount').textContent = `${entries.length} ${entries.length === 1 ? 'Nachricht' : 'Nachrichten'}`;
    if (entries.length === 0) {
      $('staffReportChatlogList').innerHTML = '<div class="chatlog-empty">Keine Chat-Nachrichten in den letzten 24 Stunden gefunden.</div>';
    } else {
      $('staffReportChatlogList').innerHTML = entries.map(entry => `
        <div class="chatlog-entry">
          <div class="chatlog-entry-meta">
            <span class="chatlog-time">${formatShortTime(entry.createdAt)}</span>
            <span class="chatlog-server">${escapeHtml(entry.server)}</span>
          </div>
          <div class="chatlog-text">${escapeHtml(entry.message)}</div>
        </div>
      `).join('');
    }

    if (!silent) {
      $('staffListSection').classList.add('hidden');
      $('staffAccountsSection').classList.add('hidden');
      $('staffDetailSection').classList.add('hidden');
      $('staffReportDetailSection').classList.remove('hidden');
      stopPoll();
      state.pollTimer = setInterval(() => {
        if (state.currentReportId === reportId) {
          openReport(reportId, true).catch(() => {});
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

  function openReportDecisionModal(type) {
    state.pendingReportDecision = type;
    $('reportDecisionModalError').classList.add('hidden');
    $('reportDecisionNoteInput').value = '';

    const config = {
      ACCEPT: {
        title: 'Report bestätigen (Angenommen)',
        desc: 'Der Report wird als bestätigt abgeschlossen. Das Discord-Embed wird grün aktualisiert und der meldende Spieler erhält ingame eine Rückmeldung.',
        btnText: 'Report bestätigen',
        btnClass: 'btn btn-success',
        templates: [
          ['PUNISHED', 'Regelverstoß bestätigt — Spieler wurde bestraft'],
          ['ALREADY_PUNISHED', 'Regelverstoß bestätigt — Spieler wurde bereits bestraft'],
          ['NONE', 'Eigene Notiz / Kein Standardtext']
        ]
      },
      DENY: {
        title: 'Report ablehnen (Kein Verstoß)',
        desc: 'Der Report wird als abgelehnt geschlossen. Das Discord-Embed wird aktualisiert und der meldende Spieler erhält ingame eine Rückmeldung.',
        btnText: 'Report ablehnen',
        btnClass: 'btn btn-danger',
        templates: [
          ['NO_VIOLATION', 'Kein Regelverstoß festgestellt'],
          ['INSUFFICIENT_PROOF', 'Nicht genügend Beweise'],
          ['NONE', 'Eigene Notiz / Kein Standardtext']
        ]
      }
    }[type];

    $('reportDecisionModalTitle').textContent = config.title;
    $('reportDecisionModalDesc').textContent = config.desc;
    $('reportDecisionTemplateSelect').innerHTML = config.templates
      .map(([val, label]) => `<option value="${escapeHtml(val)}">${escapeHtml(label)}</option>`)
      .join('');
    $('reportDecisionModalSubmit').textContent = config.btnText;
    $('reportDecisionModalSubmit').className = config.btnClass;
    $('reportDecisionModal').classList.remove('hidden');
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
  $('staffReportBackBtn').addEventListener('click', () => switchTab(state.tab));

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

  $('staffReportNoteForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('staffReportNoteError');
    errEl.classList.add('hidden');
    const btn = $('staffReportNoteSubmitBtn');
    const input = $('staffReportNoteInput');
    btn.disabled = true;
    try {
      await api(`/ea/api/staff/reports/${state.currentReportId}/notes`, {
        method: 'POST',
        body: JSON.stringify({ content: input.value })
      });
      input.value = '';
      await openReport(state.currentReportId, true);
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

  $('btnReportAccept').addEventListener('click', () => openReportDecisionModal('ACCEPT'));
  $('btnReportDeny').addEventListener('click', () => openReportDecisionModal('DENY'));
  $('reportDecisionModalCancel').addEventListener('click', () => $('reportDecisionModal').classList.add('hidden'));

  $('reportDecisionModalForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('reportDecisionModalError');
    errEl.classList.add('hidden');
    const btn = $('reportDecisionModalSubmit');
    btn.disabled = true;
    try {
      await api(`/ea/api/staff/reports/${state.currentReportId}/decision`, {
        method: 'POST',
        body: JSON.stringify({
          decision: state.pendingReportDecision,
          template: $('reportDecisionTemplateSelect').value,
          note: $('reportDecisionNoteInput').value
        })
      });
      $('reportDecisionModal').classList.add('hidden');
      await refreshReports();
      await openReport(state.currentReportId, true);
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
    if (state.staff) {
      refreshAppeals().catch(() => {});
      refreshReports().catch(() => {});
    }
  }, 10000);

  function renderReportEvidence(report) {
    const box = $('staffReportEvidenceBox');
    if (!box) return;
    if (state.skinViewer) {
      try { state.skinViewer.dispose(); } catch (_) {}
      state.skinViewer = null;
    }

    const reasonLower = String(report.reason || '').toLowerCase();
    const isSkin = reasonLower.includes('skin');
    const isName = reasonLower.includes('name');

    if (isSkin) {
      const skinSrc = `/ea/api/staff/reports/${report.id}/skin.png?t=${report.createdAt || Date.now()}`;
      box.classList.remove('hidden');
      box.innerHTML = `
        <div style="display:flex;align-items:center;justify-content:space-between;flex-wrap:wrap;gap:8px;margin-bottom:10px;">
          <div style="font-size:0.9rem;font-weight:700;color:var(--accent-2, #38bdf8);">🎨 Gespeicherter Skin (3D-Modell zum Zeitpunkt des Reports)</div>
          <a href="${skinSrc}" download="report-${report.id}-skin.png" class="btn btn-secondary" style="padding:4px 10px;font-size:0.78rem;">Skin-PNG herunterladen</a>
        </div>
        <div style="display:flex;flex-wrap:wrap;gap:18px;align-items:center;">
          <div style="background:rgba(15,23,42,0.7);border:1px solid var(--border);border-radius:12px;padding:8px;display:inline-flex;flex-direction:column;align-items:center;">
            <canvas id="reportSkin3dCanvas" width="220" height="300" style="cursor:grab;border-radius:8px;"></canvas>
            <span style="font-size:0.74rem;color:var(--text-muted);margin-top:4px;">Mit der Maus drehen &amp; zoomen</span>
          </div>
          <div style="font-size:0.84rem;color:var(--text-muted);max-width:340px;line-height:1.5;">
            <div><strong style="color:var(--text);">Status:</strong> ${report.hasSavedSkin ? 'Original-Skin beim Report gespeichert ✓' : 'Live-Fallback (kein Snapshot)'}</div>
            <div><strong style="color:var(--text);">Modell:</strong> ${escapeHtml(report.evidenceSkinModel || 'classic')}</div>
            <div style="margin-top:6px;">Auch wenn der Spieler seinen Skin später ändert, bleibt dieser gespeicherte Skin im Report erhalten.</div>
          </div>
        </div>
      `;

      const canvas = $('reportSkin3dCanvas');
      if (canvas && window.skinview3d) {
        try {
          const viewer = new window.skinview3d.SkinViewer({
            canvas,
            width: 220,
            height: 300,
            skin: skinSrc,
            model: report.evidenceSkinModel === 'slim' ? 'slim' : 'default'
          });
          viewer.autoRotate = true;
          viewer.autoRotateSpeed = 0.6;
          viewer.animation = new window.skinview3d.WalkingAnimation();
          viewer.animation.speed = 0.5;
          state.skinViewer = viewer;
        } catch (err) {
          console.error('SkinViewer error:', err);
        }
      }
      return;
    }

    if (isName) {
      const savedName = report.evidenceName || report.targetName || '';
      box.classList.remove('hidden');
      box.innerHTML = `
        <div style="font-size:0.9rem;font-weight:700;color:#fbbf24;margin-bottom:8px;">🏷️ Gemeldeter Name (zum Zeitpunkt des Reports gespeichert)</div>
        <div style="display:flex;align-items:center;gap:12px;flex-wrap:wrap;background:rgba(15,23,42,0.7);border:1px solid var(--border);border-radius:10px;padding:12px 14px;">
          <code style="font-size:1.15rem;font-weight:700;color:#f87171;letter-spacing:0.3px;">${escapeHtml(savedName)}</code>
          <span style="font-size:0.8rem;color:var(--text-muted);">Gespeichert am ${formatDateTime(report.createdAt)}</span>
        </div>
      `;
      return;
    }

    box.classList.add('hidden');
    box.innerHTML = '';
  }

  init().catch(console.error);
})();
