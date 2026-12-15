'use strict';

const express = require('express');
const mysql = require('mysql2/promise');
const cookieParser = require('cookie-parser');
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const PORT = parseInt(process.env.PORT || '3260', 10);
const DB_HOST = process.env.DB_HOST || '127.0.0.1';
const DB_PORT = parseInt(process.env.DB_PORT || '3306', 10);
const DB_NAME = process.env.DB_NAME || 'swlegende_moderation';
const DB_USER = process.env.DB_USER || 'swlegende_mod';
const DB_PASS = process.env.DB_PASS || '';

const INIT_ADMIN_USER = process.env.ADMIN_USERNAME || 'admin';
const INIT_ADMIN_PASS = process.env.ADMIN_PASSWORD || '';
const INIT_ADMIN_MC = process.env.ADMIN_MC_NAME || 'SWLegende';

const PLAYER_COOKIE = 'sw_ea_player';
const STAFF_COOKIE = 'sw_ea_staff';
const SESSION_TTL_MS = 7 * 24 * 60 * 60 * 1000;
const APPEAL_COOLDOWN_MS = 14 * 24 * 60 * 60 * 1000;

let pool;

// ---------------------------------------------------------------------------
// Helpers: Password Hashing, Duration Parsing & Formatting
// ---------------------------------------------------------------------------

function hashPassword(password) {
  const salt = crypto.randomBytes(16).toString('hex');
  const derived = crypto.scryptSync(password, salt, 64).toString('hex');
  return `${salt}:${derived}`;
}

function verifyPassword(password, stored) {
  if (!stored || !stored.includes(':')) return false;
  const [salt, keyHex] = stored.split(':');
  const keyBuf = Buffer.from(keyHex, 'hex');
  const derivedBuf = crypto.scryptSync(password, salt, 64);
  if (keyBuf.length !== derivedBuf.length) return false;
  return crypto.timingSafeEqual(keyBuf, derivedBuf);
}

const SECOND_MS = 1000;
const MINUTE_MS = 60 * SECOND_MS;
const HOUR_MS = 60 * MINUTE_MS;
const DAY_MS = 24 * HOUR_MS;
const WEEK_MS = 7 * DAY_MS;
const MONTH_MS = 30 * DAY_MS;
const YEAR_MS = 365 * DAY_MS;

function parseDurationMs(raw) {
  if (!raw || typeof raw !== 'string') return null;
  const input = raw.trim();
  const regex = /(\d+)([yMwWdDhHmMsS])/g;
  let total = 0;
  let matched = 0;
  let m;
  while ((m = regex.exec(input)) !== null) {
    if (m.index !== matched) return null;
    matched = regex.lastIndex;
    const val = parseInt(m[1], 10);
    const unit = m[2];
    if (unit === 'y' || unit === 'Y') total += val * YEAR_MS;
    else if (unit === 'M') total += val * MONTH_MS;
    else if (unit === 'w' || unit === 'W') total += val * WEEK_MS;
    else if (unit === 'd' || unit === 'D') total += val * DAY_MS;
    else if (unit === 'h' || unit === 'H') total += val * HOUR_MS;
    else if (unit === 'm') total += val * MINUTE_MS;
    else if (unit === 's' || unit === 'S') total += val * SECOND_MS;
  }
  if (matched !== input.length || total <= 0) return null;
  return total;
}

function formatDuration(ms) {
  if (ms === null || ms === undefined || Number(ms) === -1) return 'Permanent';
  const n = Number(ms);
  if (n <= 0) return '0h 0m 0s';
  if (n >= MONTH_MS) {
    const months = Math.floor(n / MONTH_MS);
    const days = Math.floor((n % MONTH_MS) / DAY_MS);
    const hours = Math.floor((n % DAY_MS) / HOUR_MS);
    return `${months}M ${days}d ${hours}h`;
  }
  if (n >= DAY_MS) {
    const days = Math.floor(n / DAY_MS);
    const hours = Math.floor((n % DAY_MS) / HOUR_MS);
    const mins = Math.floor((n % HOUR_MS) / MINUTE_MS);
    return `${days}d ${hours}h ${mins}m`;
  }
  const hours = Math.floor(n / HOUR_MS);
  const mins = Math.floor((n % HOUR_MS) / MINUTE_MS);
  const secs = Math.floor((n % MINUTE_MS) / SECOND_MS);
  return `${hours}h ${mins}m ${secs}s`;
}

function formatRemaining(expiresAt, now) {
  if (expiresAt === null || expiresAt === undefined || Number(expiresAt) === -1) return 'Permanent';
  const rem = Number(expiresAt) - now;
  if (rem <= 0) return 'Abgelaufen';
  return formatDuration(rem);
}

function isPunishmentActive(p, now) {
  if (!p || !p.active) return false;
  if (p.expires_at === null || Number(p.expires_at) === -1) return true;
  return Number(p.expires_at) > now;
}

const avatarCache = new Map();

async function resolveMcAvatarUrl(mcUsername, knownUuid = null) {
  if (knownUuid) {
    return `https://mc-heads.net/avatar/${String(knownUuid).replace(/-/g, '')}/64`;
  }
  const key = String(mcUsername || '').trim().toLowerCase();
  if (!key) return 'https://minotar.net/helm/MHF_Steve/64.png';

  const cached = avatarCache.get(key);
  if (cached && cached.expiresAt > Date.now()) {
    return cached.url;
  }

  // 1. In moderation_players DB nachschlagen
  try {
    const [rows] = await pool.query(
      'SELECT uuid FROM moderation_players WHERE LOWER(username) = ? ORDER BY last_seen DESC LIMIT 1',
      [key]
    );
    if (rows.length > 0 && rows[0].uuid) {
      const url = `https://mc-heads.net/avatar/${String(rows[0].uuid).replace(/-/g, '')}/64`;
      avatarCache.set(key, { url, expiresAt: Date.now() + 6 * 60 * 60 * 1000 });
      return url;
    }
  } catch (_) {}

  // 2. Mojang API nachschlagen
  try {
    const resp = await fetch(`https://api.mojang.com/users/profiles/minecraft/${encodeURIComponent(mcUsername)}`, {
      signal: AbortSignal.timeout(4000)
    });
    if (resp.ok) {
      const json = await resp.json();
      if (json && json.id) {
        const url = `https://mc-heads.net/avatar/${String(json.id).replace(/-/g, '')}/64`;
        avatarCache.set(key, { url, expiresAt: Date.now() + 6 * 60 * 60 * 1000 });
        return url;
      }
    }
  } catch (_) {}

  // 3. Fallback: Minotar (unterstützt Namen zuverlässig)
  const fallback = `https://minotar.net/helm/${encodeURIComponent(mcUsername)}/64.png`;
  avatarCache.set(key, { url: fallback, expiresAt: Date.now() + 15 * 60 * 1000 });
  return fallback;
}

function formatPunishmentDto(p, now) {
  if (!p) return null;
  const active = isPunishmentActive(p, now);
  const permanent = p.expires_at === null || Number(p.expires_at) === -1 || Number(p.duration_millis) === -1;
  return {
    id: Number(p.id),
    type: p.type,
    targetUuid: p.target_uuid,
    targetName: p.target_name,
    actorName: p.actor_name,
    reason: p.reason,
    durationMillis: Number(p.duration_millis),
    durationText: formatDuration(p.duration_millis),
    remainingText: active ? (permanent ? 'Permanent' : formatRemaining(p.expires_at, now)) : 'Inaktiv',
    permanent,
    active,
    createdAt: Number(p.created_at),
    expiresAt: p.expires_at !== null ? Number(p.expires_at) : null,
    removedBy: p.removed_by || null,
    shortenedBy: p.shortened_by || null
  };
}

// ---------------------------------------------------------------------------
// Database Schema & Seed
// ---------------------------------------------------------------------------

async function initDatabase() {
  pool = mysql.createPool({
    host: DB_HOST,
    port: DB_PORT,
    user: DB_USER,
    password: DB_PASS,
    database: DB_NAME,
    waitForConnections: true,
    connectionLimit: 10,
    charset: 'utf8mb4'
  });

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_verify_codes (
      code VARCHAR(16) PRIMARY KEY,
      uuid VARCHAR(36) NOT NULL,
      username VARCHAR(32) NOT NULL,
      expires_at BIGINT NOT NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_web_actions (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      action_type VARCHAR(24) NOT NULL,
      punishment_id BIGINT NOT NULL,
      actor_name VARCHAR(32) NOT NULL,
      new_duration_millis BIGINT,
      note VARCHAR(255),
      processed TINYINT(1) NOT NULL DEFAULT 0,
      created_at BIGINT NOT NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_staff_users (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      username VARCHAR(64) NOT NULL UNIQUE,
      password_hash VARCHAR(255) NOT NULL,
      role VARCHAR(16) NOT NULL DEFAULT 'MODERATOR',
      mc_username VARCHAR(32) NOT NULL,
      created_at BIGINT NOT NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_web_sessions (
      token VARCHAR(128) PRIMARY KEY,
      session_type VARCHAR(16) NOT NULL,
      subject_id VARCHAR(64) NOT NULL,
      subject_name VARCHAR(64) NOT NULL,
      role VARCHAR(16),
      expires_at BIGINT NOT NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_appeals (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      punishment_id BIGINT NOT NULL,
      player_uuid VARCHAR(36) NOT NULL,
      player_name VARCHAR(32) NOT NULL,
      punishment_type VARCHAR(16) NOT NULL,
      appeal_category VARCHAR(32) NOT NULL DEFAULT 'APOLOGY',
      status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
      claimed_by_id BIGINT NULL,
      claimed_by_name VARCHAR(64) NULL,
      decision_type VARCHAR(24) NULL,
      decision_note VARCHAR(500) NULL,
      decision_duration VARCHAR(64) NULL,
      discord_message_id VARCHAR(32) NULL,
      created_at BIGINT NOT NULL,
      updated_at BIGINT NOT NULL,
      INDEX idx_appeals_player (player_uuid),
      INDEX idx_appeals_status (status),
      INDEX idx_appeals_punishment (punishment_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query("ALTER TABLE moderation_appeals ADD COLUMN IF NOT EXISTS appeal_category VARCHAR(32) NOT NULL DEFAULT 'APOLOGY'").catch(() => {});
  await pool.query("ALTER TABLE moderation_appeals ADD COLUMN IF NOT EXISTS discord_message_id VARCHAR(32) NULL").catch(() => {});

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_appeal_messages (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      appeal_id BIGINT NOT NULL,
      sender_type VARCHAR(16) NOT NULL,
      sender_name VARCHAR(64) NOT NULL,
      content TEXT NOT NULL,
      decision_type VARCHAR(24) NULL,
      created_at BIGINT NOT NULL,
      INDEX idx_msg_appeal (appeal_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_chat_messages (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      player_uuid VARCHAR(36) NOT NULL,
      player_name VARCHAR(32) NOT NULL,
      server_name VARCHAR(64) NOT NULL,
      message TEXT NOT NULL,
      created_at BIGINT NOT NULL,
      INDEX idx_chat_player_time (player_uuid, created_at)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_chatlog_snapshots (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      punishment_id BIGINT NULL,
      player_uuid VARCHAR(36) NOT NULL,
      player_name VARCHAR(32) NOT NULL,
      created_by VARCHAR(64) NOT NULL,
      messages_json LONGTEXT NOT NULL,
      message_count INT NOT NULL DEFAULT 0,
      created_at BIGINT NOT NULL,
      INDEX idx_chatlog_punishment (punishment_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_pack_tokens (
      token VARCHAR(64) PRIMARY KEY,
      player_uuid VARCHAR(36) NOT NULL,
      player_name VARCHAR(32) NOT NULL,
      player_ip VARCHAR(64) NOT NULL,
      expires_at BIGINT NOT NULL,
      used TINYINT(1) NOT NULL DEFAULT 0
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_reports (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      target_uuid VARCHAR(36) NOT NULL,
      target_name VARCHAR(32) NOT NULL,
      reporter_uuid VARCHAR(36) NOT NULL,
      reporter_name VARCHAR(32) NOT NULL,
      reason VARCHAR(128) NOT NULL,
      server_name VARCHAR(64) NOT NULL,
      status VARCHAR(24) NOT NULL DEFAULT 'OPEN',
      claimed_by_id BIGINT NULL,
      claimed_by_name VARCHAR(64) NULL,
      decision_type VARCHAR(24) NULL,
      decision_note VARCHAR(500) NULL,
      discord_thread_id VARCHAR(32) NULL,
      discord_message_id VARCHAR(32) NULL,
      created_at BIGINT NOT NULL,
      updated_at BIGINT NOT NULL,
      INDEX idx_reports_status (status),
      INDEX idx_reports_target (target_uuid, created_at)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  await pool.query(`
    CREATE TABLE IF NOT EXISTS moderation_report_notes (
      id BIGINT AUTO_INCREMENT PRIMARY KEY,
      report_id BIGINT NOT NULL,
      sender_type VARCHAR(16) NOT NULL,
      sender_name VARCHAR(64) NOT NULL,
      content TEXT NOT NULL,
      decision_type VARCHAR(24) NULL,
      created_at BIGINT NOT NULL,
      INDEX idx_report_notes_report (report_id)
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4
  `);

  // Ensure initial admin account exists
  const [admins] = await pool.query("SELECT id FROM moderation_staff_users WHERE role = 'ADMIN' LIMIT 1");
  if (admins.length === 0 && INIT_ADMIN_PASS) {
    await pool.query(
      'INSERT INTO moderation_staff_users (username, password_hash, role, mc_username, created_at) VALUES (?, ?, ?, ?, ?)',
      [INIT_ADMIN_USER.toLowerCase(), hashPassword(INIT_ADMIN_PASS), 'ADMIN', INIT_ADMIN_MC, Date.now()]
    );
    console.log(`[SWLegende Appeals] Admin-Konto '${INIT_ADMIN_USER}' wurde initial erstellt.`);
  }
}

// ---------------------------------------------------------------------------
// Sessions Middleware
// ---------------------------------------------------------------------------

async function createSession(type, subjectId, subjectName, role) {
  const token = crypto.randomBytes(32).toString('hex');
  const expiresAt = Date.now() + SESSION_TTL_MS;
  await pool.query(
    'INSERT INTO moderation_web_sessions (token, session_type, subject_id, subject_name, role, expires_at) VALUES (?, ?, ?, ?, ?, ?)',
    [token, type, String(subjectId), subjectName, role || null, expiresAt]
  );
  return { token, expiresAt };
}

async function getSession(token, expectedType) {
  if (!token) return null;
  const [rows] = await pool.query(
    'SELECT * FROM moderation_web_sessions WHERE token = ? AND session_type = ? AND expires_at > ? LIMIT 1',
    [token, expectedType, Date.now()]
  );
  return rows[0] || null;
}

async function requirePlayer(req, res, next) {
  try {
    const sess = await getSession(req.cookies[PLAYER_COOKIE], 'PLAYER');
    if (!sess) return res.status(401).json({ error: 'Bitte verknüpfe zuerst deinen Minecraft-Account.' });
    req.playerSession = { uuid: sess.subject_id, username: sess.subject_name };
    next();
  } catch (err) {
    next(err);
  }
}

async function requireStaff(req, res, next) {
  try {
    const sess = await getSession(req.cookies[STAFF_COOKIE], 'STAFF');
    if (!sess) return res.status(401).json({ error: 'Bitte melde dich im Team-Dashboard an.' });
    const [users] = await pool.query(
      'SELECT id, username, role, mc_username FROM moderation_staff_users WHERE id = ? LIMIT 1',
      [Number(sess.subject_id)]
    );
    if (users.length === 0) return res.status(401).json({ error: 'Konto existiert nicht mehr.' });
    req.staff = users[0];
    next();
  } catch (err) {
    next(err);
  }
}

function requireAdmin(req, res, next) {
  if (!req.staff || req.staff.role !== 'ADMIN') {
    return res.status(403).json({ error: 'Nur Administratoren dürfen diese Aktion ausführen.' });
  }
  next();
}

function cookieOptions() {
  return {
    httpOnly: true,
    sameSite: 'lax',
    secure: process.env.COOKIE_SECURE !== 'false',
    maxAge: SESSION_TTL_MS,
    path: '/ea'
  };
}

// ---------------------------------------------------------------------------
// Express App
// ---------------------------------------------------------------------------

const app = express();
app.set('trust proxy', 1);
app.use(express.json({ limit: '256kb' }));
app.use(cookieParser());

// Protected Server Resource Pack Endpoint (Single-Use Token + Official Minecraft Client Headers)
const PRIVATE_PACK_PATH = path.join(__dirname, 'private', 'swlegende-pack.zip');
app.get('/ea/pack/:token.zip', async (req, res) => {
  try {
    const token = String(req.params.token || '').trim().toLowerCase();
    if (!/^[a-f0-9]{32}$/.test(token)) {
      return res.status(404).end();
    }

    const ua = String(req.headers['user-agent'] || '');
    const mcUuid = String(req.headers['x-minecraft-uuid'] || '').replace(/-/g, '').toLowerCase();
    const mcUser = String(req.headers['x-minecraft-username'] || '').trim().toLowerCase();

    // Nur der echte Minecraft Java Client sendet User-Agent "Minecraft Java/..." + UUID/Username-Header
    if (!ua.startsWith('Minecraft Java/') || !mcUuid || !mcUser) {
      return res.status(403).type('text/plain').send('Forbidden');
    }

    const now = Date.now();
    const [rows] = await pool.query(
      'SELECT token, player_uuid, player_name, expires_at, used FROM moderation_pack_tokens WHERE token = ? LIMIT 1',
      [token]
    );
    if (rows.length === 0) {
      return res.status(404).end();
    }

    const row = rows[0];
    const expectedUuid = String(row.player_uuid || '').replace(/-/g, '').toLowerCase();
    const expectedUser = String(row.player_name || '').trim().toLowerCase();

    if (row.used || Number(row.expires_at) <= now || mcUuid !== expectedUuid || mcUser !== expectedUser) {
      return res.status(403).type('text/plain').send('Forbidden');
    }

    // Einmal-Token atomar entwerten, damit die URL nicht geteilt oder erneut geladen werden kann
    const [upd] = await pool.query(
      'UPDATE moderation_pack_tokens SET used = 1 WHERE token = ? AND used = 0',
      [token]
    );
    if (upd.affectedRows === 0) {
      return res.status(403).type('text/plain').send('Forbidden');
    }

    if (!fs.existsSync(PRIVATE_PACK_PATH)) {
      return res.status(503).end();
    }

    res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate');
    res.setHeader('Content-Type', 'application/zip');
    res.setHeader('X-Content-Type-Options', 'nosniff');
    return res.sendFile(PRIVATE_PACK_PATH);
  } catch (err) {
    console.error('[ResourcePack] Fehler beim Ausliefern:', err.message);
    return res.status(500).end();
  }
});

// Static files mounted under /ea
const publicDir = path.join(__dirname, 'public');
app.use('/ea/assets', express.static(path.join(publicDir, 'assets')));
app.use('/ea', express.static(publicDir, { index: false }));

// Redirects & Pages
app.get('/go/ea', (req, res) => res.redirect(302, '/ea'));
app.get(['/ea', '/ea/'], (req, res) => {
  res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate');
  res.sendFile(path.join(publicDir, 'index.html'));
});
app.get(['/ea/staff', '/ea/staff/', '/ea/admin', '/ea/team'], (req, res) => {
  res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate');
  res.sendFile(path.join(publicDir, 'staff.html'));
});

// ---------------------------------------------------------------------------
// PLAYER API (/ea/api/player/*)
// ---------------------------------------------------------------------------

app.post('/ea/api/player/verify', async (req, res, next) => {
  try {
    const rawCode = String(req.body?.code || '').replace(/[^0-9]/g, '').trim();
    if (rawCode.length !== 6) {
      return res.status(400).json({ error: 'Bitte gib einen gültigen 6-stelligen Verifizierungscode ein.' });
    }
    const now = Date.now();
    const [rows] = await pool.query(
      'SELECT code, uuid, username, expires_at FROM moderation_verify_codes WHERE code = ? AND expires_at > ? LIMIT 1',
      [rawCode, now]
    );
    if (rows.length === 0) {
      return res.status(400).json({ error: 'Ungültiger oder abgelaufener Code. Nutze ingame /verify oder schaue auf deinen Ban-Screen.' });
    }
    const entry = rows[0];
    await pool.query('DELETE FROM moderation_verify_codes WHERE code = ?', [entry.code]);

    const { token } = await createSession('PLAYER', entry.uuid, entry.username, 'PLAYER');
    res.cookie(PLAYER_COOKIE, token, cookieOptions());
    res.json({ ok: true, player: { uuid: entry.uuid, username: entry.username } });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/player/logout', async (req, res, next) => {
  try {
    const token = req.cookies[PLAYER_COOKIE];
    if (token) await pool.query('DELETE FROM moderation_web_sessions WHERE token = ?', [token]);
    res.clearCookie(PLAYER_COOKIE, { path: '/ea' });
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/player/me', async (req, res, next) => {
  try {
    const sess = await getSession(req.cookies[PLAYER_COOKIE], 'PLAYER');
    if (!sess) return res.json({ authenticated: false });

    const uuid = sess.subject_id;
    const now = Date.now();

    const [punishments] = await pool.query(
      'SELECT * FROM moderation_punishments WHERE target_uuid = ? ORDER BY id DESC LIMIT 30',
      [uuid]
    );

    const activeBanRow = punishments.find(p => p.type === 'BAN' && isPunishmentActive(p, now)) || null;
    const activeMuteRow = punishments.find(p => p.type === 'MUTE' && isPunishmentActive(p, now)) || null;

    const [appeals] = await pool.query(`
      SELECT a.*,
             (SELECT COUNT(*) FROM moderation_appeal_messages m WHERE m.appeal_id = a.id) AS message_count,
             p.reason AS punishment_reason,
             p.duration_millis,
             p.expires_at,
             p.active AS punishment_active
      FROM moderation_appeals a
      LEFT JOIN moderation_punishments p ON p.id = a.punishment_id
      WHERE a.player_uuid = ?
      ORDER BY a.updated_at DESC
    `, [uuid]);

    const getCooldownUntil = punishmentRow => {
      if (!punishmentRow) return null;
      const lastDecided = appeals.find(
        a => Number(a.punishment_id) === Number(punishmentRow.id) && (a.status === 'SHORTENED' || a.status === 'DENIED')
      );
      if (!lastDecided) return null;
      const until = Number(lastDecided.updated_at) + APPEAL_COOLDOWN_MS;
      return until > now ? until : null;
    };

    const activeBanDto = formatPunishmentDto(activeBanRow, now);
    if (activeBanDto) activeBanDto.cooldownUntil = getCooldownUntil(activeBanRow);

    const activeMuteDto = formatPunishmentDto(activeMuteRow, now);
    if (activeMuteDto) activeMuteDto.cooldownUntil = getCooldownUntil(activeMuteRow);

    res.json({
      authenticated: true,
      player: {
        uuid,
        username: sess.subject_name,
        avatarUrl: `https://mc-heads.net/avatar/${uuid.replace(/-/g, '')}/64`
      },
      activeBan: activeBanDto,
      activeMute: activeMuteDto,
      appeals: appeals.map(a => ({
        id: Number(a.id),
        punishmentId: Number(a.punishment_id),
        punishmentType: a.punishment_type,
        reason: a.punishment_reason || '',
        status: a.status,
        messageCount: Number(a.message_count || 0),
        createdAt: Number(a.created_at),
        updatedAt: Number(a.updated_at)
      }))
    });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/player/appeals', requirePlayer, async (req, res, next) => {
  try {
    const punishmentId = parseInt(req.body?.punishmentId, 10);
    const content = String(req.body?.message || '').trim();
    const rawCategory = String(req.body?.category || '').toUpperCase();
    const category = rawCategory === 'MISTAKE' ? 'MISTAKE' : 'APOLOGY';
    const categoryLabel = category === 'MISTAKE' ? 'Es gab einen Fehler' : 'Entschuldigung';

    if (!punishmentId || Number.isNaN(punishmentId)) {
      return res.status(400).json({ error: 'Ungültige Straf-ID.' });
    }
    if (content.length < 15) {
      return res.status(400).json({ error: 'Bitte formuliere deinen Entbannungsantrag etwas ausführlicher (mind. 15 Zeichen).' });
    }
    if (content.length > 4000) {
      return res.status(400).json({ error: 'Die Nachricht darf maximal 4000 Zeichen lang sein.' });
    }

    const now = Date.now();
    const [pRows] = await pool.query(
      'SELECT * FROM moderation_punishments WHERE id = ? AND target_uuid = ? LIMIT 1',
      [punishmentId, req.playerSession.uuid]
    );
    if (pRows.length === 0 || !isPunishmentActive(pRows[0], now)) {
      return res.status(400).json({ error: 'Diese Strafe ist nicht mehr aktiv.' });
    }
    const punishment = pRows[0];

    const [existing] = await pool.query(
      "SELECT id FROM moderation_appeals WHERE punishment_id = ? AND status IN ('OPEN', 'IN_PROGRESS') LIMIT 1",
      [punishmentId]
    );
    if (existing.length > 0) {
      return res.status(409).json({ error: 'Für diese Strafe existiert bereits ein offener Entbannungsantrag.', appealId: Number(existing[0].id) });
    }

    const [recentDecided] = await pool.query(
      "SELECT id, status, updated_at FROM moderation_appeals WHERE punishment_id = ? AND status IN ('SHORTENED', 'DENIED') ORDER BY updated_at DESC LIMIT 1",
      [punishmentId]
    );
    if (recentDecided.length > 0) {
      const cooldownUntil = Number(recentDecided[0].updated_at) + APPEAL_COOLDOWN_MS;
      if (cooldownUntil > now) {
        const remaining = formatRemaining(cooldownUntil, now);
        return res.status(429).json({
          error: `Nach einer Verkürzung oder Ablehnung kannst du erst nach 14 Tagen einen neuen Entbannungsantrag stellen (verbleibend: ${remaining}).`,
          cooldownUntil
        });
      }
    }

    const [ins] = await pool.query(
      `INSERT INTO moderation_appeals
       (punishment_id, player_uuid, player_name, punishment_type, appeal_category, status, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, 'OPEN', ?, ?)`,
      [punishmentId, req.playerSession.uuid, req.playerSession.username, punishment.type, category, now, now]
    );
    const appealId = Number(ins.insertId);

    await pool.query(
      `INSERT INTO moderation_appeal_messages (appeal_id, sender_type, sender_name, content, created_at)
       VALUES (?, 'PLAYER', ?, ?, ?)`,
      [appealId, req.playerSession.username, content, now]
    );

    // Discord-Benachrichtigung mit Rollen-Pings in Kanal 1579440946767069244 auslösen
    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('NEW_APPEAL', ?, ?, ?, 0, ?)`,
      [punishmentId, req.playerSession.username, `${appealId}|${categoryLabel}`, now]
    );

    res.status(201).json({ ok: true, appealId });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/player/appeals/:id', requirePlayer, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const [rows] = await pool.query(
      'SELECT * FROM moderation_appeals WHERE id = ? AND player_uuid = ? LIMIT 1',
      [appealId, req.playerSession.uuid]
    );
    if (rows.length === 0) return res.status(404).json({ error: 'Entbannungsantrag nicht gefunden.' });
    const appeal = rows[0];

    const [pRows] = await pool.query('SELECT * FROM moderation_punishments WHERE id = ? LIMIT 1', [appeal.punishment_id]);
    const [msgs] = await pool.query(
      'SELECT id, sender_type, content, decision_type, created_at FROM moderation_appeal_messages WHERE appeal_id = ? ORDER BY id ASC',
      [appealId]
    );

    const now = Date.now();
    const isClosed = ['ACCEPTED', 'SHORTENED', 'DENIED'].includes(appeal.status);
    let lastStaffIdx = -1;
    if (isClosed) {
      for (let i = msgs.length - 1; i >= 0; i--) {
        if (msgs[i].sender_type === 'STAFF') {
          lastStaffIdx = i;
          break;
        }
      }
    }

    const redactText = original => {
      const len = Math.max(36, Math.min(220, String(original || '').length));
      const base = 'Diese Nachricht wurde nach Abschluss des Entbannungsantrags aus Datenschutzgründen ausgeblendet. ';
      return base.repeat(Math.ceil(len / base.length)).slice(0, len);
    };

    res.json({
      appeal: {
        id: Number(appeal.id),
        punishmentId: Number(appeal.punishment_id),
        punishmentType: appeal.punishment_type,
        appealCategory: appeal.appeal_category || 'APOLOGY',
        status: appeal.status,
        decisionType: appeal.decision_type,
        decisionNote: appeal.decision_note,
        decisionDuration: appeal.decision_duration,
        createdAt: Number(appeal.created_at),
        updatedAt: Number(appeal.updated_at)
      },
      punishment: formatPunishmentDto(pRows[0] || null, now),
      messages: msgs.map((m, idx) => {
        const blurred = isClosed && m.sender_type !== 'DECISION' && idx !== lastStaffIdx;
        return {
          id: Number(m.id),
          senderType: m.sender_type,
          // Staff-Namen werden gegenüber Spielern IMMER anonymisiert!
          senderLabel: m.sender_type === 'PLAYER' ? 'Du' : 'SWLegende.de Moderator',
          content: blurred ? redactText(m.content) : m.content,
          blurred,
          decisionType: m.decision_type,
          createdAt: Number(m.created_at)
        };
      })
    });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/player/appeals/:id/messages', requirePlayer, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const content = String(req.body?.content || '').trim();
    if (!content) return res.status(400).json({ error: 'Nachricht darf nicht leer sein.' });
    if (content.length > 4000) return res.status(400).json({ error: 'Nachricht ist zu lang (max. 4000 Zeichen).' });

    const [rows] = await pool.query(
      'SELECT * FROM moderation_appeals WHERE id = ? AND player_uuid = ? LIMIT 1',
      [appealId, req.playerSession.uuid]
    );
    if (rows.length === 0) return res.status(404).json({ error: 'Antrag nicht gefunden.' });
    if (rows[0].status !== 'OPEN' && rows[0].status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Dieser Entbannungsantrag wurde bereits abgeschlossen.' });
    }

    const now = Date.now();
    await pool.query(
      `INSERT INTO moderation_appeal_messages (appeal_id, sender_type, sender_name, content, created_at)
       VALUES (?, 'PLAYER', ?, ?, ?)`,
      [appealId, req.playerSession.username, content, now]
    );
    await pool.query('UPDATE moderation_appeals SET updated_at = ? WHERE id = ?', [now, appealId]);
    res.status(201).json({ ok: true });
  } catch (err) {
    next(err);
  }
});

// ---------------------------------------------------------------------------
// STAFF API (/ea/api/staff/*)
// ---------------------------------------------------------------------------

app.post('/ea/api/staff/login', async (req, res, next) => {
  try {
    const username = String(req.body?.username || '').trim().toLowerCase();
    const password = String(req.body?.password || '');
    if (!username || !password) {
      return res.status(400).json({ error: 'Bitte Benutzername und Passwort eingeben.' });
    }
    const [rows] = await pool.query('SELECT * FROM moderation_staff_users WHERE LOWER(username) = ? LIMIT 1', [username]);
    if (rows.length === 0 || !verifyPassword(password, rows[0].password_hash)) {
      return res.status(401).json({ error: 'Ungültige Zugangsdaten.' });
    }
    const user = rows[0];
    const { token } = await createSession('STAFF', user.id, user.username, user.role);
    res.cookie(STAFF_COOKIE, token, cookieOptions());
    res.json({
      ok: true,
      staff: {
        id: Number(user.id),
        username: user.username,
        role: user.role,
        mcUsername: user.mc_username,
        avatarUrl: await resolveMcAvatarUrl(user.mc_username)
      }
    });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/logout', async (req, res, next) => {
  try {
    const token = req.cookies[STAFF_COOKIE];
    if (token) await pool.query('DELETE FROM moderation_web_sessions WHERE token = ?', [token]);
    res.clearCookie(STAFF_COOKIE, { path: '/ea' });
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/staff/me', async (req, res, next) => {
  try {
    const sess = await getSession(req.cookies[STAFF_COOKIE], 'STAFF');
    if (!sess) return res.json({ authenticated: false });
    const [users] = await pool.query(
      'SELECT id, username, role, mc_username FROM moderation_staff_users WHERE id = ? LIMIT 1',
      [Number(sess.subject_id)]
    );
    if (users.length === 0) return res.json({ authenticated: false });
    const u = users[0];
    res.json({
      authenticated: true,
      staff: {
        id: Number(u.id),
        username: u.username,
        role: u.role,
        mcUsername: u.mc_username,
        avatarUrl: await resolveMcAvatarUrl(u.mc_username)
      }
    });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/staff/appeals', requireStaff, async (req, res, next) => {
  try {
    const staffId = Number(req.staff.id);
    const [rows] = await pool.query(`
      SELECT a.*,
             (SELECT COUNT(*) FROM moderation_appeal_messages m WHERE m.appeal_id = a.id) AS message_count,
             p.reason AS punishment_reason,
             p.duration_millis,
             p.expires_at,
             p.actor_name AS punished_by
      FROM moderation_appeals a
      LEFT JOIN moderation_punishments p ON p.id = a.punishment_id
      ORDER BY a.updated_at DESC
    `);

    const mapRow = a => ({
      id: Number(a.id),
      punishmentId: Number(a.punishment_id),
      punishmentType: a.punishment_type,
      appealCategory: a.appeal_category || 'APOLOGY',
      playerUuid: a.player_uuid,
      playerName: a.player_name,
      playerAvatarUrl: `https://mc-heads.net/avatar/${a.player_uuid.replace(/-/g, '')}/48`,
      reason: a.punishment_reason || '',
      punishedBy: a.punished_by || '-',
      status: a.status,
      claimedById: a.claimed_by_id ? Number(a.claimed_by_id) : null,
      claimedByName: a.claimed_by_name || null,
      messageCount: Number(a.message_count || 0),
      createdAt: Number(a.created_at),
      updatedAt: Number(a.updated_at)
    });

    // Offene Anträge: für alle sichtbar
    const open = rows.filter(a => a.status === 'OPEN' && !a.claimed_by_id).map(mapRow);
    // Deine Anträge: NUR die von DIESEM Teammitglied geclaimten Anträge!
    const mine = rows.filter(a => a.status === 'IN_PROGRESS' && Number(a.claimed_by_id) === staffId).map(mapRow);
    // Abgeschlossene Anträge (für eigene Übersicht / Admin)
    const closed = rows
      .filter(a => ['ACCEPTED', 'SHORTENED', 'DENIED'].includes(a.status) && (req.staff.role === 'ADMIN' || Number(a.claimed_by_id) === staffId))
      .map(mapRow);

    res.json({ open, mine, closed });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/appeals/:id/claim', requireStaff, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const now = Date.now();
    const [result] = await pool.query(
      `UPDATE moderation_appeals
       SET status = 'IN_PROGRESS', claimed_by_id = ?, claimed_by_name = ?, updated_at = ?
       WHERE id = ? AND status = 'OPEN' AND claimed_by_id IS NULL`,
      [Number(req.staff.id), req.staff.mc_username, now, appealId]
    );
    if (result.affectedRows === 0) {
      return res.status(409).json({ error: 'Dieser Antrag wurde bereits von einem anderen Teammitglied geclaimt.' });
    }
    const [aRows] = await pool.query('SELECT punishment_id, appeal_category FROM moderation_appeals WHERE id = ? LIMIT 1', [appealId]);
    if (aRows.length > 0) {
      const catLabel = aRows[0].appeal_category === 'MISTAKE' ? 'Es gab einen Fehler' : 'Entschuldigung';
      await pool.query(
        `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
         VALUES ('APPEAL_STATUS', ?, ?, ?, 0, ?)`,
        [aRows[0].punishment_id, req.staff.mc_username, `${appealId}|IN_PROGRESS|${catLabel}`, now]
      );
    }
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/appeals/:id/unclaim', requireStaff, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const [rows] = await pool.query('SELECT * FROM moderation_appeals WHERE id = ? LIMIT 1', [appealId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Antrag nicht gefunden.' });
    const appeal = rows[0];
    if (appeal.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Nur Anträge in Bearbeitung können freigegeben werden.' });
    }
    if (Number(appeal.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Du kannst nur deine eigenen geclaimten Anträge freigeben.' });
    }
    const now = Date.now();
    await pool.query(
      "UPDATE moderation_appeals SET status = 'OPEN', claimed_by_id = NULL, claimed_by_name = NULL, updated_at = ? WHERE id = ?",
      [now, appealId]
    );
    const catLabel = appeal.appeal_category === 'MISTAKE' ? 'Es gab einen Fehler' : 'Entschuldigung';
    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('APPEAL_STATUS', ?, ?, ?, 0, ?)`,
      [appeal.punishment_id, req.staff.mc_username, `${appealId}|OPEN|${catLabel}`, now]
    );
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/staff/appeals/:id', requireStaff, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const [rows] = await pool.query('SELECT * FROM moderation_appeals WHERE id = ? LIMIT 1', [appealId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Antrag nicht gefunden.' });
    const appeal = rows[0];

    // Geclaimte Anträge sind nur für das claimende Teammitglied (oder Admin) sichtbar
    if (appeal.status === 'IN_PROGRESS' && Number(appeal.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Dieser Antrag wird bereits von einem anderen Teammitglied bearbeitet.' });
    }

    const [pRows] = await pool.query('SELECT * FROM moderation_punishments WHERE id = ? LIMIT 1', [appeal.punishment_id]);
    const [msgs] = await pool.query(
      'SELECT id, sender_type, sender_name, content, decision_type, created_at FROM moderation_appeal_messages WHERE appeal_id = ? ORDER BY id ASC',
      [appealId]
    );

    const now = Date.now();
    let chatlog = null;
    let chatlogSnapshotId = null;
    if (appeal.punishment_type === 'MUTE') {
      chatlog = [];
      try {
        const [snapRows] = await pool.query(
          'SELECT id, messages_json FROM moderation_chatlog_snapshots WHERE punishment_id = ? ORDER BY id DESC LIMIT 1',
          [appeal.punishment_id]
        );
        if (snapRows.length > 0) {
          chatlogSnapshotId = Number(snapRows[0].id);
          const parsed = JSON.parse(snapRows[0].messages_json || '[]');
          if (Array.isArray(parsed)) {
            chatlog = parsed.map(item => ({
              server: String(item.server || 'Lobby'),
              message: String(item.message || ''),
              createdAt: Number(item.createdAt || 0)
            }));
          }
        } else {
          const refTime = pRows[0]?.created_at ? Number(pRows[0].created_at) : Number(appeal.created_at);
          const since = refTime - 24 * 60 * 60 * 1000;
          const [msgRows] = await pool.query(
            `SELECT server_name, message, created_at
             FROM moderation_chat_messages
             WHERE player_uuid = ? AND created_at >= ? AND created_at <= ?
             ORDER BY created_at ASC
             LIMIT 500`,
            [appeal.player_uuid, since, refTime]
          );
          chatlog = msgRows.map(r => ({
            server: String(r.server_name || 'Lobby'),
            message: String(r.message || ''),
            createdAt: Number(r.created_at)
          }));
        }
      } catch (_) {
        chatlog = [];
      }
    }

    res.json({
      appeal: {
        id: Number(appeal.id),
        punishmentId: Number(appeal.punishment_id),
        punishmentType: appeal.punishment_type,
        appealCategory: appeal.appeal_category || 'APOLOGY',
        playerUuid: appeal.player_uuid,
        playerName: appeal.player_name,
        playerAvatarUrl: `https://mc-heads.net/avatar/${appeal.player_uuid.replace(/-/g, '')}/64`,
        status: appeal.status,
        claimedById: appeal.claimed_by_id ? Number(appeal.claimed_by_id) : null,
        claimedByName: appeal.claimed_by_name || null,
        isClaimedByMe: Number(appeal.claimed_by_id) === Number(req.staff.id),
        decisionType: appeal.decision_type,
        decisionNote: appeal.decision_note,
        decisionDuration: appeal.decision_duration,
        createdAt: Number(appeal.created_at),
        updatedAt: Number(appeal.updated_at)
      },
      punishment: formatPunishmentDto(pRows[0] || null, now),
      chatlog,
      chatlogSnapshotId,
      messages: msgs.map(m => ({
        id: Number(m.id),
        senderType: m.sender_type,
        senderLabel: m.sender_type === 'PLAYER' ? appeal.player_name : `${m.sender_name} (sichtbar als SWLegende.de Moderator)`,
        content: m.content,
        decisionType: m.decision_type,
        createdAt: Number(m.created_at)
      }))
    });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/appeals/:id/messages', requireStaff, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const content = String(req.body?.content || '').trim();
    if (!content) return res.status(400).json({ error: 'Nachricht darf nicht leer sein.' });
    if (content.length > 4000) return res.status(400).json({ error: 'Nachricht ist zu lang (max. 4000 Zeichen).' });

    const [rows] = await pool.query('SELECT * FROM moderation_appeals WHERE id = ? LIMIT 1', [appealId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Antrag nicht gefunden.' });
    const appeal = rows[0];

    if (appeal.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Bitte claime den Antrag zuerst, bevor du antwortest.' });
    }
    if (Number(appeal.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Dieser Antrag wird von einem anderen Teammitglied bearbeitet.' });
    }

    const now = Date.now();
    await pool.query(
      `INSERT INTO moderation_appeal_messages (appeal_id, sender_type, sender_name, content, created_at)
       VALUES (?, 'STAFF', ?, ?, ?)`,
      [appealId, req.staff.mc_username, content, now]
    );
    await pool.query('UPDATE moderation_appeals SET updated_at = ? WHERE id = ?', [now, appealId]);
    res.status(201).json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/appeals/:id/decision', requireStaff, async (req, res, next) => {
  try {
    const appealId = parseInt(req.params.id, 10);
    const decision = String(req.body?.decision || '').toUpperCase();
    const note = String(req.body?.note || '').trim();
    const durationRaw = String(req.body?.duration || '').trim();

    if (!['ACCEPT', 'SHORTEN', 'DENY'].includes(decision)) {
      return res.status(400).json({ error: 'Ungültige Entscheidung.' });
    }

    const [rows] = await pool.query('SELECT * FROM moderation_appeals WHERE id = ? LIMIT 1', [appealId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Antrag nicht gefunden.' });
    const appeal = rows[0];

    if (appeal.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Bitte claime den Antrag zuerst, bevor du eine Entscheidung triffst.' });
    }
    if (Number(appeal.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Nur das bearbeitende Teammitglied darf entscheiden.' });
    }

    const [pRows] = await pool.query('SELECT * FROM moderation_punishments WHERE id = ? LIMIT 1', [appeal.punishment_id]);
    const punishment = pRows[0];
    if (!punishment) return res.status(404).json({ error: 'Zugehörige Strafe nicht gefunden.' });

    const now = Date.now();
    const actor = req.staff.mc_username;
    let newStatus;
    let decisionDurationText = null;
    let decisionBannerContent;

    if (decision === 'ACCEPT') {
      newStatus = 'ACCEPTED';
      await pool.query(
        'UPDATE moderation_punishments SET active = 0, removed_by = ?, removed_at = ?, removed_reason = ? WHERE id = ?',
        [`${actor} (Web)`, now, note || 'Entbannungsantrag angenommen', punishment.id]
      );
      await pool.query(
        `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
         VALUES (?, ?, ?, ?, 0, ?)`,
        [punishment.type === 'BAN' ? 'UNBAN' : 'UNMUTE', punishment.id, actor, note || 'Entbannungsantrag angenommen', now]
      );
      const actionText = punishment.type === 'BAN'
        ? 'Dein Entbannungsantrag wurde angenommen. Dein Bann wurde aufgehoben!'
        : 'Dein Entbannungsantrag wurde angenommen. Dein Chatbann wurde aufgehoben!';
      decisionBannerContent = note ? `${actionText}\n\nHinweis: ${note}` : actionText;
    } else if (decision === 'SHORTEN') {
      const durationMs = parseDurationMs(durationRaw);
      if (!durationMs) {
        return res.status(400).json({ error: 'Bitte gib eine gültige neue Dauer an (z. B. 12h, 1d, 3d, 7d, 14d, 1M).' });
      }
      newStatus = 'SHORTENED';
      decisionDurationText = formatDuration(durationMs);
      const newExpiresAt = now + durationMs;
      const updatedReason = punishment.reason.includes('[VERKÜRZT]')
        ? punishment.reason
        : `${punishment.reason} [VERKÜRZT]`;

      await pool.query(
        `UPDATE moderation_punishments
         SET reason = ?, duration_millis = ?, expires_at = ?, shortened_by = ?, shortened_at = ?, active = 1
         WHERE id = ?`,
        [updatedReason, durationMs, newExpiresAt, `${actor} (Web)`, now, punishment.id]
      );
      await pool.query(
        `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, new_duration_millis, note, processed, created_at)
         VALUES ('SHORTEN', ?, ?, ?, ?, 0, ?)`,
        [punishment.id, actor, durationMs, note || null, now]
      );
      const baseText = `Deine Strafe wurde auf ${decisionDurationText} verkürzt.`;
      decisionBannerContent = note ? `${baseText}\n\nHinweis: ${note}` : baseText;
    } else {
      newStatus = 'DENIED';
      const baseText = 'Dein Entbannungsantrag wurde abgelehnt. Deine Strafe bleibt bestehen.';
      decisionBannerContent = note ? `${baseText}\n\nBegründung: ${note}` : baseText;
    }

    await pool.query(
      `UPDATE moderation_appeals
       SET status = ?, decision_type = ?, decision_note = ?, decision_duration = ?, updated_at = ?
       WHERE id = ?`,
      [newStatus, decision, note || null, decisionDurationText, now, appealId]
    );

    const templateKey = String(req.body?.template || '').trim().toUpperCase();
    const presetMessages = {
      TEAM_ERROR:
        'Heyho,\n\nvielen Dank für deinen Entbannungsantrag und dein Interesse an SWLegende.de!\n\nWir haben uns um deinen Entbannungsantrag gekümmert und mussten feststellen, dass es sich bei der Strafe um einen Fehler unsererseits handelte.\nDaher haben wir deine Strafe umgehend aufgehoben. Wir entschuldigen uns für alle entstandenen Unannehmlichkeiten!\n\nWir wünschen dir weiterhin viel Spaß auf SWLegende.de und noch einen schönen Tag!',
      APOLOGY_ACCEPTED:
        'Heyho,\n\nvielen Dank für deinen Entbannungsantrag und deine ehrliche Entschuldigung!\n\nNach Prüfung deines Antrags haben wir uns dazu entschieden, dir eine weitere Chance zu geben und deine Strafe aufzuheben. Bitte achte in Zukunft darauf, dich an alle Serverregeln zu halten.\n\nWir wünschen dir weiterhin viel Spaß auf SWLegende.de!',
      SHORTEN_STANDARD:
        `Heyho,\n\nvielen Dank für deinen Entbannungsantrag!\n\nNach sorgfältiger Prüfung haben wir uns dazu entschieden, deine Strafe auf ${decisionDurationText || 'die neue Dauer'} zu verkürzen. Bitte halte dich nach Ablauf der Strafe an alle Regeln auf SWLegende.de.\n\nViele Grüße, dein SWLegende.de Team!`,
      DENY_STANDARD:
        'Heyho,\n\nvielen Dank für deinen Entbannungsantrag.\n\nNach sorgfältiger Prüfung konnten wir deinem Antrag leider nicht stattgeben. Deine Strafe bleibt daher bestehen. Du kannst nach 14 Tagen gerne erneut einen Antrag stellen.\n\nViele Grüße, dein SWLegende.de Team!',
      DENY_INSUFFICIENT:
        'Heyho,\n\nvielen Dank für deinen Entbannungsantrag.\n\nLeider hat uns deine Begründung nicht überzeugt bzw. wir konnten keine ausreichende Einsicht erkennen. Dein Antrag wurde daher abgelehnt.\n\nViele Grüße, dein SWLegende.de Team!'
    };
    const presetContent = presetMessages[templateKey] || null;
    if (presetContent) {
      await pool.query(
        `INSERT INTO moderation_appeal_messages (appeal_id, sender_type, sender_name, content, created_at)
         VALUES (?, 'STAFF', ?, ?, ?)`,
        [appealId, actor, presetContent, now]
      );
    }

    await pool.query(
      `INSERT INTO moderation_appeal_messages (appeal_id, sender_type, sender_name, content, decision_type, created_at)
       VALUES (?, 'DECISION', ?, ?, ?, ?)`,
      [appealId, actor, decisionBannerContent, decision, now + 1]
    );

    const catLabel = appeal.appeal_category === 'MISTAKE' ? 'Es gab einen Fehler' : 'Entschuldigung';
    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('APPEAL_STATUS', ?, ?, ?, 0, ?)`,
      [punishment.id, actor, `${appealId}|${newStatus}|${catLabel}`, now]
    );

    res.json({ ok: true, status: newStatus });
  } catch (err) {
    next(err);
  }
});

// ---------------------------------------------------------------------------
// STAFF REPORTS API (/ea/api/staff/reports*)
// ---------------------------------------------------------------------------

app.get('/ea/api/staff/reports', requireStaff, async (req, res, next) => {
  try {
    const staffId = Number(req.staff.id);
    const [rows] = await pool.query(`
      SELECT r.*,
             (SELECT COUNT(*) FROM moderation_report_notes n WHERE n.report_id = r.id) AS note_count
      FROM moderation_reports r
      ORDER BY r.updated_at DESC
    `);

    const mapRow = r => ({
      id: Number(r.id),
      targetUuid: r.target_uuid,
      targetName: r.target_name,
      targetAvatarUrl: `https://mc-heads.net/avatar/${String(r.target_uuid || '').replace(/-/g, '')}/48`,
      reporterUuid: r.reporter_uuid,
      reporterName: r.reporter_name,
      reason: r.reason || '',
      serverName: r.server_name || 'Netzwerk',
      status: r.status || 'OPEN',
      claimedById: r.claimed_by_id ? Number(r.claimed_by_id) : null,
      claimedByName: r.claimed_by_name || null,
      decisionType: r.decision_type || null,
      decisionNote: r.decision_note || null,
      noteCount: Number(r.note_count || 0),
      createdAt: Number(r.created_at),
      updatedAt: Number(r.updated_at)
    });

    const open = rows.filter(r => r.status === 'OPEN' && !r.claimed_by_id).map(mapRow);
    const mine = rows.filter(r => r.status === 'IN_PROGRESS' && Number(r.claimed_by_id) === staffId).map(mapRow);
    const closed = rows
      .filter(r => ['ACCEPTED', 'DENIED'].includes(r.status) && (req.staff.role === 'ADMIN' || Number(r.claimed_by_id) === staffId))
      .map(mapRow);

    res.json({ open, mine, closed });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/reports/:id/claim', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const now = Date.now();
    const [result] = await pool.query(
      `UPDATE moderation_reports
       SET status = 'IN_PROGRESS', claimed_by_id = ?, claimed_by_name = ?, updated_at = ?
       WHERE id = ? AND status = 'OPEN' AND claimed_by_id IS NULL`,
      [Number(req.staff.id), req.staff.mc_username, now, reportId]
    );
    if (result.affectedRows === 0) {
      return res.status(409).json({ error: 'Dieser Report wurde bereits von einem anderen Teammitglied geclaimt.' });
    }
    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('REPORT_STATUS', ?, ?, 'IN_PROGRESS', 0, ?)`,
      [reportId, req.staff.mc_username, now]
    );
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/reports/:id/unclaim', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const [rows] = await pool.query('SELECT * FROM moderation_reports WHERE id = ? LIMIT 1', [reportId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Report nicht gefunden.' });
    const report = rows[0];
    if (report.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Nur Reports in Bearbeitung können freigegeben werden.' });
    }
    if (Number(report.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Du kannst nur deine eigenen geclaimten Reports freigeben.' });
    }
    const now = Date.now();
    await pool.query(
      "UPDATE moderation_reports SET status = 'OPEN', claimed_by_id = NULL, claimed_by_name = NULL, updated_at = ? WHERE id = ?",
      [now, reportId]
    );
    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('REPORT_STATUS', ?, ?, 'OPEN', 0, ?)`,
      [reportId, req.staff.mc_username, now]
    );
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/staff/reports/:id', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const [rows] = await pool.query('SELECT * FROM moderation_reports WHERE id = ? LIMIT 1', [reportId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Report nicht gefunden.' });
    const report = rows[0];

    if (report.status === 'IN_PROGRESS' && Number(report.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Dieser Report wird bereits von einem anderen Teammitglied bearbeitet.' });
    }

    const [notes] = await pool.query(
      'SELECT id, sender_type, sender_name, content, decision_type, created_at FROM moderation_report_notes WHERE report_id = ? ORDER BY id ASC',
      [reportId]
    );

    // 24h Chatlog des gemeldeten Spielers laden (besonders hilfreich bei CHAT-Reports)
    let chatlog = [];
    try {
      const refTime = Number(report.created_at) + 5 * 60 * 1000;
      const since = Number(report.created_at) - 24 * 60 * 60 * 1000;
      const [msgRows] = await pool.query(
        `SELECT server_name, message, created_at
         FROM moderation_chat_messages
         WHERE player_uuid = ? AND created_at >= ? AND created_at <= ?
         ORDER BY created_at ASC
         LIMIT 500`,
        [report.target_uuid, since, refTime]
      );
      chatlog = msgRows.map(r => ({
        server: String(r.server_name || 'Lobby'),
        message: String(r.message || ''),
        createdAt: Number(r.created_at)
      }));
    } catch (_) {
      chatlog = [];
    }

    res.json({
      report: {
        id: Number(report.id),
        targetUuid: report.target_uuid,
        targetName: report.target_name,
        targetAvatarUrl: `https://mc-heads.net/avatar/${String(report.target_uuid || '').replace(/-/g, '')}/64`,
        reporterUuid: report.reporter_uuid,
        reporterName: report.reporter_name,
        reason: report.reason || '',
        serverName: report.server_name || 'Netzwerk',
        status: report.status || 'OPEN',
        claimedById: report.claimed_by_id ? Number(report.claimed_by_id) : null,
        claimedByName: report.claimed_by_name || null,
        isClaimedByMe: Number(report.claimed_by_id) === Number(req.staff.id),
        decisionType: report.decision_type || null,
        decisionNote: report.decision_note || null,
        evidenceName: report.evidence_name || report.target_name || null,
        evidenceSkinUrl: report.evidence_skin_url || null,
        evidenceSkinModel: report.evidence_skin_model || 'classic',
        hasSavedSkin: Boolean(report.evidence_skin_png && String(report.evidence_skin_png).length > 0),
        createdAt: Number(report.created_at),
        updatedAt: Number(report.updated_at)
      },
      chatlog,
      notes: notes.map(n => ({
        id: Number(n.id),
        senderType: n.sender_type,
        senderLabel: n.sender_name,
        content: n.content,
        decisionType: n.decision_type || null,
        createdAt: Number(n.created_at)
      }))
    });
  } catch (err) {
    next(err);
  }
});

app.get('/ea/api/staff/reports/:id/skin.png', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const [rows] = await pool.query(
      'SELECT target_uuid, evidence_skin_png FROM moderation_reports WHERE id = ? LIMIT 1',
      [reportId]
    );
    if (rows.length === 0) return res.status(404).end();
    const row = rows[0];
    if (row.evidence_skin_png) {
      const buf = Buffer.from(String(row.evidence_skin_png), 'base64');
      res.setHeader('Content-Type', 'image/png');
      res.setHeader('Cache-Control', 'private, max-age=3600');
      return res.send(buf);
    }
    const uuidNoDash = String(row.target_uuid || '').replace(/-/g, '');
    if (uuidNoDash) {
      return res.redirect(`https://mc-heads.net/skin/${uuidNoDash}`);
    }
    return res.status(404).end();
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/reports/:id/notes', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const content = String(req.body?.content || '').trim();
    if (!content) return res.status(400).json({ error: 'Notiz darf nicht leer sein.' });
    if (content.length > 4000) return res.status(400).json({ error: 'Notiz ist zu lang (max. 4000 Zeichen).' });

    const [rows] = await pool.query('SELECT * FROM moderation_reports WHERE id = ? LIMIT 1', [reportId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Report nicht gefunden.' });
    const report = rows[0];

    if (report.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Bitte claime den Report zuerst, bevor du eine Notiz hinzufügst.' });
    }
    if (Number(report.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Dieser Report wird von einem anderen Teammitglied bearbeitet.' });
    }

    const now = Date.now();
    await pool.query(
      `INSERT INTO moderation_report_notes (report_id, sender_type, sender_name, content, created_at)
       VALUES (?, 'STAFF', ?, ?, ?)`,
      [reportId, req.staff.mc_username, content, now]
    );
    await pool.query('UPDATE moderation_reports SET updated_at = ? WHERE id = ?', [now, reportId]);
    res.status(201).json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/reports/:id/decision', requireStaff, async (req, res, next) => {
  try {
    const reportId = parseInt(req.params.id, 10);
    const decision = String(req.body?.decision || '').toUpperCase();
    const note = String(req.body?.note || '').trim();
    const templateKey = String(req.body?.template || '').trim().toUpperCase();

    if (!['ACCEPT', 'DENY'].includes(decision)) {
      return res.status(400).json({ error: 'Ungültige Entscheidung.' });
    }

    const [rows] = await pool.query('SELECT * FROM moderation_reports WHERE id = ? LIMIT 1', [reportId]);
    if (rows.length === 0) return res.status(404).json({ error: 'Report nicht gefunden.' });
    const report = rows[0];

    if (report.status !== 'IN_PROGRESS') {
      return res.status(400).json({ error: 'Bitte claime den Report zuerst, bevor du eine Entscheidung triffst.' });
    }
    if (Number(report.claimed_by_id) !== Number(req.staff.id) && req.staff.role !== 'ADMIN') {
      return res.status(403).json({ error: 'Nur das bearbeitende Teammitglied darf entscheiden.' });
    }

    const now = Date.now();
    const actor = req.staff.mc_username;
    const newStatus = decision === 'ACCEPT' ? 'ACCEPTED' : 'DENIED';

    const presetLabels = {
      PUNISHED: 'Regelverstoß bestätigt — Spieler wurde entsprechend bestraft.',
      ALREADY_PUNISHED: 'Regelverstoß bestätigt — Spieler wurde bereits bestraft.',
      NO_VIOLATION: 'Nach Prüfung konnte kein Regelverstoß festgestellt werden.',
      INSUFFICIENT_PROOF: 'Es lagen nicht genügend Beweise für eine Strafe vor.'
    };
    const resolvedNote = note || presetLabels[templateKey] || null;
    const bannerBody = decision === 'ACCEPT'
      ? (resolvedNote || 'Der Report wurde bestätigt und abgeschlossen.')
      : (resolvedNote || 'Der Report wurde abgelehnt und geschlossen.');

    await pool.query(
      `UPDATE moderation_reports
       SET status = ?, decision_type = ?, decision_note = ?, updated_at = ?
       WHERE id = ?`,
      [newStatus, decision, resolvedNote, now, reportId]
    );

    await pool.query(
      `INSERT INTO moderation_report_notes (report_id, sender_type, sender_name, content, decision_type, created_at)
       VALUES (?, 'DECISION', ?, ?, ?, ?)`,
      [reportId, actor, bannerBody, decision, now]
    );

    await pool.query(
      `INSERT INTO moderation_web_actions (action_type, punishment_id, actor_name, note, processed, created_at)
       VALUES ('REPORT_STATUS', ?, ?, ?, 0, ?)`,
      [reportId, actor, newStatus, now]
    );

    res.json({ ok: true, status: newStatus });
  } catch (err) {
    next(err);
  }
});

// ---------------------------------------------------------------------------
// ADMIN STAFF ACCOUNT MANAGEMENT (/ea/api/staff/accounts)
// ---------------------------------------------------------------------------

app.get('/ea/api/staff/accounts', requireStaff, requireAdmin, async (req, res, next) => {
  try {
    const [rows] = await pool.query(
      'SELECT id, username, role, mc_username, created_at FROM moderation_staff_users ORDER BY role ASC, username ASC'
    );
    const accounts = await Promise.all(rows.map(async u => ({
      id: Number(u.id),
      username: u.username,
      role: u.role,
      mcUsername: u.mc_username,
      avatarUrl: await resolveMcAvatarUrl(u.mc_username),
      createdAt: Number(u.created_at)
    })));
    res.json({ accounts });
  } catch (err) {
    next(err);
  }
});

app.post('/ea/api/staff/accounts', requireStaff, requireAdmin, async (req, res, next) => {
  try {
    const username = String(req.body?.username || '').trim().toLowerCase();
    const password = String(req.body?.password || '');
    const mcUsername = String(req.body?.mcUsername || '').trim();
    const role = String(req.body?.role || 'MODERATOR').toUpperCase() === 'ADMIN' ? 'ADMIN' : 'MODERATOR';

    if (!/^[a-z0-9._-]{3,32}$/.test(username)) {
      return res.status(400).json({ error: 'Benutzername muss 3–32 Zeichen lang sein (a-z, 0-9, ., _, -).' });
    }
    if (password.length < 6) {
      return res.status(400).json({ error: 'Passwort muss mindestens 6 Zeichen lang sein.' });
    }
    if (!mcUsername || mcUsername.length > 32) {
      return res.status(400).json({ error: 'Bitte gib einen gültigen Minecraft-Namen ein.' });
    }

    const [exists] = await pool.query('SELECT id FROM moderation_staff_users WHERE LOWER(username) = ? LIMIT 1', [username]);
    if (exists.length > 0) {
      return res.status(409).json({ error: 'Ein Konto mit diesem Benutzernamen existiert bereits.' });
    }

    await pool.query(
      'INSERT INTO moderation_staff_users (username, password_hash, role, mc_username, created_at) VALUES (?, ?, ?, ?, ?)',
      [username, hashPassword(password), role, mcUsername, Date.now()]
    );
    res.status(201).json({ ok: true });
  } catch (err) {
    next(err);
  }
});

app.delete('/ea/api/staff/accounts/:id', requireStaff, requireAdmin, async (req, res, next) => {
  try {
    const id = parseInt(req.params.id, 10);
    if (id === Number(req.staff.id)) {
      return res.status(400).json({ error: 'Du kannst dein eigenes Konto nicht löschen.' });
    }
    await pool.query('DELETE FROM moderation_staff_users WHERE id = ?', [id]);
    await pool.query("DELETE FROM moderation_web_sessions WHERE session_type = 'STAFF' AND subject_id = ?", [String(id)]);
    res.json({ ok: true });
  } catch (err) {
    next(err);
  }
});

// Error handler
app.use((err, req, res, _next) => {
  console.error('[SWLegende Appeals Error]', err);
  res.status(500).json({ error: 'Interner Serverfehler. Bitte versuche es erneut.' });
});

initDatabase()
  .then(() => {
    app.listen(PORT, '127.0.0.1', () => {
      console.log(`[SWLegende Appeals] Läuft auf http://127.0.0.1:${PORT}/ea (Team: /ea/staff)`);
    });
  })
  .catch(err => {
    console.error('[SWLegende Appeals] Datenbank-Start fehlgeschlagen:', err);
    process.exit(1);
  });
