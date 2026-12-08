'use strict';

(() => {
  const state = {
    data: null,
    currentAppealId: null,
    creatingPunishment: null,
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

  function formatDateShort(ms) {
    return new Date(Number(ms)).toLocaleDateString('de-DE', { day: 'numeric', month: 'short', year: 'numeric' });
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
    if (!res.ok) {
      throw new Error(body.error || 'Ein Fehler ist aufgetreten.');
    }
    return body;
  }

  function showView(viewId) {
    ['verifyView', 'overviewView', 'createAppealView', 'appealDetailView'].forEach(id => {
      $(id).classList.toggle('hidden', id !== viewId);
    });
    if (viewId !== 'appealDetailView' && state.pollTimer) {
      clearInterval(state.pollTimer);
      state.pollTimer = null;
    }
  }

  async function loadOverview() {
    const data = await api('/ea/api/player/me');
    state.data = data;

    if (!data.authenticated) {
      $('playerUserArea').classList.add('hidden');
      showView('verifyView');
      return;
    }

    $('playerAvatar').src = data.player.avatarUrl;
    $('playerName').textContent = data.player.username;
    $('playerUserArea').classList.remove('hidden');

    renderPunishmentCard('ban', data.activeBan, data.appeals);
    renderPunishmentCard('mute', data.activeMute, data.appeals);
    renderAppealsList(data.appeals);
    showView('overviewView');
  }

  function renderPunishmentCard(kind, punishment, appeals) {
    const isBan = kind === 'ban';
    const card = $(isBan ? 'banStatusCard' : 'muteStatusCard');
    const toggle = $(isBan ? 'banStatusToggle' : 'muteStatusToggle');
    const icon = $(isBan ? 'banStatusIcon' : 'muteStatusIcon');
    const label = $(isBan ? 'banStatusLabel' : 'muteStatusLabel');
    const chevron = $(isBan ? 'banChevron' : 'muteChevron');
    const body = $(isBan ? 'banStatusBody' : 'muteStatusBody');

    card.classList.remove('active-ban', 'active-mute', 'clean', 'expanded');
    toggle.classList.remove('clickable');
    toggle.onclick = null;

    if (!punishment) {
      card.classList.add('clean');
      icon.className = 'status-icon success';
      icon.textContent = '✓';
      label.textContent = isBan ? 'Kein aktiver Bann' : 'Kein aktiver Chatbann';
      chevron.classList.add('hidden');
      body.innerHTML = '';
      return;
    }

    card.classList.add(isBan ? 'active-ban' : 'active-mute');
    icon.className = 'status-icon danger';
    icon.textContent = '✕';
    label.textContent = isBan ? 'Bann aktiv' : 'Chatbann aktiv';
    chevron.classList.remove('hidden');
    toggle.classList.add('clickable');
    toggle.onclick = () => card.classList.toggle('expanded');

    const openAppeal = appeals.find(a => a.punishmentId === punishment.id && (a.status === 'OPEN' || a.status === 'IN_PROGRESS'));
    const cooldownUntil = punishment.cooldownUntil && Number(punishment.cooldownUntil) > Date.now()
      ? Number(punishment.cooldownUntil)
      : null;

    let actionHtml;
    if (openAppeal) {
      actionHtml = `<button type="button" class="btn btn-secondary btn-block" data-open-appeal="${openAppeal.id}">Aktiven Entbannungsantrag ansehen</button>`;
    } else if (cooldownUntil) {
      actionHtml = `<div class="alert error" style="margin:0;text-align:center;">Du kannst nach einer Verkürzung oder Ablehnung erst wieder am <strong>${escapeHtml(formatDateTime(cooldownUntil))}</strong> einen neuen Entbannungsantrag stellen.</div>`;
    } else {
      actionHtml = `<button type="button" class="btn btn-primary btn-block" data-create-appeal="${kind}">Entbannungsantrag stellen</button>`;
    }

    body.innerHTML = `
      <div class="detail-grid">
        <span class="detail-label">Straf-ID:</span>
        <span class="detail-value">#${punishment.id}</span>
        <span class="detail-label">Grund:</span>
        <span class="detail-value reason">${escapeHtml(punishment.reason)}</span>
        <span class="detail-label">Verbleibende Zeit:</span>
        <span class="detail-value">${escapeHtml(punishment.remainingText)}</span>
      </div>
      <div style="margin-top:14px;">
        ${actionHtml}
      </div>
    `;

    const openBtn = body.querySelector('[data-open-appeal]');
    if (openBtn) {
      openBtn.onclick = () => openAppealDetail(Number(openBtn.dataset.openAppeal));
    }
    const createBtn = body.querySelector('[data-create-appeal]');
    if (createBtn) {
      createBtn.onclick = () => openCreateAppeal(punishment);
    }
  }

  function renderAppealsList(appeals) {
    const container = $('playerAppealsList');
    if (!appeals || appeals.length === 0) {
      container.innerHTML = `<div class="empty-state">Du hast bisher noch keine Entbannungsanträge eingereicht.</div>`;
      return;
    }

    container.innerHTML = appeals.map(a => `
      <div class="appeal-item">
        <div class="appeal-item-top">
          <div>
            <strong>${typeLabel(a.punishmentType)}</strong>
            <span class="appeal-item-meta"> • ${formatDateShort(a.createdAt)}</span>
          </div>
          ${statusBadge(a.status)}
        </div>
        <div class="appeal-item-meta">${a.messageCount} ${a.messageCount === 1 ? 'Nachricht' : 'Nachrichten'} • Grund: ${escapeHtml(a.reason || '-')}</div>
        <button type="button" class="btn btn-secondary btn-block" data-view-appeal="${a.id}">↗ Entbannungsantrag ansehen</button>
      </div>
    `).join('');

    container.querySelectorAll('[data-view-appeal]').forEach(btn => {
      btn.onclick = () => openAppealDetail(Number(btn.dataset.viewAppeal));
    });
  }

  function openCreateAppeal(punishment) {
    state.creatingPunishment = punishment;
    $('createAppealError').classList.add('hidden');
    $('createAppealMessage').value = '';
    $('createAppealPunishmentDetails').innerHTML = `
      <span class="detail-label">Typ:</span>
      <span class="detail-value">${typeLabel(punishment.type)}</span>
      <span class="detail-label">Straf-ID:</span>
      <span class="detail-value">#${punishment.id}</span>
      <span class="detail-label">Grund:</span>
      <span class="detail-value reason">${escapeHtml(punishment.reason)}</span>
      <span class="detail-label">Verbleibende Zeit:</span>
      <span class="detail-value">${escapeHtml(punishment.remainingText)}</span>
    `;
    showView('createAppealView');
  }

  function renderDecisionBanner(msg) {
    const titles = {
      ACCEPT: 'Entbannungsantrag angenommen!',
      SHORTEN: 'Strafe wurde verkürzt!',
      DENY: 'Entbannungsantrag abgelehnt'
    };
    const title = titles[msg.decisionType] || 'Entscheidung getroffen';
    return `
      <div class="decision-card ${escapeHtml(msg.decisionType || '')}">
        <img src="/ea/assets/SWLegendeDE.png" alt="SWLegende.de Logo" />
        <div class="decision-server">SWLegende.de</div>
        <h3 class="decision-title">${escapeHtml(title)}</h3>
        <p class="decision-body">${escapeHtml(msg.content)}</p>
        <div class="chat-meta" style="margin-top:4px;">${formatDateTime(msg.createdAt)}</div>
      </div>
    `;
  }

  function categoryLabel(cat) {
    return cat === 'MISTAKE' ? 'Es gab einen Fehler' : 'Ich möchte mich entschuldigen';
  }

  function getSelectedCategory() {
    const checked = document.querySelector('input[name="appealCategory"]:checked');
    return checked ? checked.value : 'APOLOGY';
  }

  document.querySelectorAll('#appealCategoryGrid .category-option').forEach(opt => {
    opt.addEventListener('click', () => {
      document.querySelectorAll('#appealCategoryGrid .category-option').forEach(o => o.classList.remove('selected'));
      opt.classList.add('selected');
      const radio = opt.querySelector('input[type="radio"]');
      if (radio) radio.checked = true;
    });
  });

  async function openAppealDetail(appealId, silent = false) {
    state.currentAppealId = appealId;
    const data = await api(`/ea/api/player/appeals/${appealId}`);
    const { appeal, punishment, messages } = data;

    $('detailPunishmentGrid').innerHTML = `
      <span class="detail-label">Typ:</span>
      <span class="detail-value">${typeLabel(appeal.punishmentType)}</span>
      <span class="detail-label">Art des Antrags:</span>
      <span class="detail-value">${escapeHtml(categoryLabel(appeal.appealCategory))}</span>
      ${punishment ? `
        <span class="detail-label">Grund:</span>
        <span class="detail-value reason">${escapeHtml(punishment.reason)}</span>
        <span class="detail-label">Straf-ID:</span>
        <span class="detail-value">#${punishment.id}</span>
        <span class="detail-label">Verbleibende Zeit:</span>
        <span class="detail-value">${escapeHtml(punishment.remainingText)}</span>
      ` : ''}
      <span class="detail-label">Status:</span>
      <span class="detail-value">${statusBadge(appeal.status)}</span>
    `;

    $('detailChatFeed').innerHTML = messages.map(m => {
      if (m.senderType === 'DECISION') {
        return renderDecisionBanner(m);
      }
      const cls = m.senderType === 'PLAYER' ? 'outgoing' : 'incoming';
      const blurCls = m.blurred ? ' blurred' : '';
      return `
        <div class="chat-msg ${cls}${blurCls}">
          <div class="chat-meta">
            <span>${escapeHtml(m.senderLabel)}</span>
            <span>•</span>
            <span>${formatDateTime(m.createdAt)}</span>
          </div>
          <div class="chat-bubble">${escapeHtml(m.content)}</div>
        </div>
      `;
    }).join('');

    const canReply = appeal.status === 'OPEN' || appeal.status === 'IN_PROGRESS';
    $('detailReplyBox').classList.toggle('hidden', !canReply);

    if (!silent) {
      showView('appealDetailView');
      state.pollTimer = setInterval(() => {
        if (state.currentAppealId === appealId) {
          openAppealDetail(appealId, true).catch(() => {});
        }
      }, 5000);
    }
  }

  // ---------------- Event Handlers ----------------

  $('verifyForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('verifyError');
    errEl.classList.add('hidden');
    const btn = $('verifySubmitBtn');
    btn.disabled = true;
    try {
      await api('/ea/api/player/verify', {
        method: 'POST',
        body: JSON.stringify({ code: $('verifyCodeInput').value })
      });
      $('verifyCodeInput').value = '';
      await loadOverview();
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  $('playerLogoutBtn').addEventListener('click', async () => {
    await api('/ea/api/player/logout', { method: 'POST' }).catch(() => {});
    await loadOverview();
  });

  $('backFromCreateBtn').addEventListener('click', () => loadOverview());
  $('backFromDetailBtn').addEventListener('click', () => loadOverview());

  $('createAppealForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('createAppealError');
    errEl.classList.add('hidden');
    const btn = $('createAppealSubmitBtn');
    btn.disabled = true;
    try {
      const res = await api('/ea/api/player/appeals', {
        method: 'POST',
        body: JSON.stringify({
          punishmentId: state.creatingPunishment.id,
          category: getSelectedCategory(),
          message: $('createAppealMessage').value
        })
      });
      await openAppealDetail(res.appealId);
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  $('detailReplyForm').addEventListener('submit', async e => {
    e.preventDefault();
    const errEl = $('detailReplyError');
    errEl.classList.add('hidden');
    const btn = $('detailReplySubmitBtn');
    const input = $('detailReplyInput');
    btn.disabled = true;
    try {
      await api(`/ea/api/player/appeals/${state.currentAppealId}/messages`, {
        method: 'POST',
        body: JSON.stringify({ content: input.value })
      });
      input.value = '';
      await openAppealDetail(state.currentAppealId, true);
    } catch (err) {
      errEl.textContent = err.message;
      errEl.classList.remove('hidden');
    } finally {
      btn.disabled = false;
    }
  });

  loadOverview().catch(err => {
    console.error(err);
    showView('verifyView');
  });
})();
