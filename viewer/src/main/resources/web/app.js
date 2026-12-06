"use strict";
/* battle-viewer UI. Vanilla JS, no build step.
 * Rendering semantics ported from the ladder's BattleVisualizer.tsx
 * (paint ops, scan arcs, bullet trails/explosions, colors); the
 * recording schema (docs/recording-schema.md) is the contract.
 * Replay and live share this pipeline: both are recording JSON
 * Lines arriving over SSE. */

const TOKEN = window.VIEWER_TOKEN;
const COLORS = ["#4da3ff", "#ff6b5e", "#3ddc84", "#ffc94d", "#c792ea", "#2dd4bf"];
const SCAN_RANGE = 1200;
const $ = (id) => document.getElementById(id);

const state = {
  mode: "idle", // idle | replay | live
  config: { battlefieldWidth: 800, battlefieldHeight: 600, robotSize: 36, bulletExplosionTurns: 17 },
  participants: [],
  participantDetails: [],
  frames: [],            // turn snapshots
  paintByFrame: new Map(), // "round:turn" -> [paint events]
  paintRobots: new Set(),
  hiddenPaint: new Set(),
  consoleLines: [],      // {round, turn, robot, text}
  debugEvents: [],       // {round, turn, robot, properties}
  results: null,
  frameIndex: -1,
  playing: false,
  playTimer: null,
  battleId: null,
  liveFinished: true,
  lastSetup: null,
  lastSeed: null,
  selectedRobot: null,
  robots: [],            // picker entries
  presets: {},
  source: null,          // EventSource
  watchGeneration: null,
};

function api(path, options) {
  const sep = path.includes("?") ? "&" : "?";
  return fetch(path + sep + "token=" + encodeURIComponent(TOKEN), options)
    .then(async (res) => {
      const body = await res.json().catch(() => ({}));
      if (!res.ok) throw new Error(body.error || ("HTTP " + res.status));
      return body;
    });
}
function post(path, body) {
  return api(path, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
}
function setStatus(text) { $("status").textContent = text; }
function showError(text) {
  const box = $("errorBox");
  if (!text) { box.hidden = true; box.textContent = ""; return; }
  box.hidden = false;
  box.textContent = text;
}
function label(name) {
  const i = state.participants.indexOf(name);
  const detail = i >= 0 ? state.participantDetails[i] : null;
  if (detail && (detail.identity === name || detail.name === name)) {
    return detail.displayName || name;
  }
  const found = state.participantDetails.find(
    (d) => d.identity === name || d.name === name);
  return (found && found.displayName) || name;
}
function colorFor(name) {
  return COLORS[Math.max(0, state.participants.indexOf(name)) % COLORS.length];
}

// ---------------------------------------------------------- event intake

function resetBattle() {
  state.frames = [];
  state.paintByFrame = new Map();
  state.paintRobots = new Set();
  state.hiddenPaint = new Set();
  state.consoleLines = [];
  state.debugEvents = [];
  state.results = null;
  state.participants = [];
  state.participantDetails = [];
  state.frameIndex = -1;
  state.selectedRobot = null;
  showError(null);
  renderPaintToggles();
  renderResults();
  $("roundSelect").innerHTML = "";
  $("consoleFilter").innerHTML = '<option value="">all robots</option>';
}

function ingest(event) {
  switch (event.type) {
    case "battle_started":
      state.config = Object.assign({}, state.config, event.config || {});
      state.participants = event.participants || [];
      state.participantDetails = event.participantDetails || [];
      sizeCanvas();
      for (const name of state.participants) {
        const opt = document.createElement("option");
        opt.value = name;
        opt.textContent = label(name);
        $("consoleFilter").appendChild(opt);
      }
      break;
    case "turn": {
      state.frames.push(event);
      const sel = $("roundSelect");
      if (![...sel.options].some((o) => +o.value === event.round)) {
        const opt = document.createElement("option");
        opt.value = event.round;
        opt.textContent = "round " + event.round;
        sel.appendChild(opt);
      }
      $("scrub").max = state.frames.length - 1;
      if (state.mode === "live" && $("follow").checked) {
        state.frameIndex = state.frames.length - 1;
        render();
      } else if (state.frameIndex < 0) {
        state.frameIndex = 0;
        render();
      } else {
        updateFrameLabel();
      }
      break;
    }
    case "paint": {
      const key = event.round + ":" + event.turn;
      if (!state.paintByFrame.has(key)) state.paintByFrame.set(key, []);
      state.paintByFrame.get(key).push(event);
      if (!state.paintRobots.has(event.robot)) {
        state.paintRobots.add(event.robot);
        renderPaintToggles();
      }
      // Paint for the frame on screen may arrive after the snapshot.
      const frame = currentFrame();
      if (frame && frame.round === event.round && frame.turn === event.turn) draw();
      break;
    }
    case "console":
      state.consoleLines.push({ round: event.round, turn: event.turn,
        robot: event.robot, text: event.text || "" });
      break;
    case "robot_error":
      state.consoleLines.push({ round: event.round, turn: event.turn,
        robot: event.robot,
        text: "ERROR " + (event.error || "") +
          (event.stackTrace ? "\n" + event.stackTrace : "") });
      break;
    case "debug_properties":
      state.debugEvents.push(event);
      break;
    case "battle_ended":
      state.results = event.results || [];
      renderResults();
      break;
    case "viewer_stream_end":
      onStreamEnd(event);
      break;
    default:
      break; // shots/hits/scans/deaths: visible via snapshots+console
  }
}

function onStreamEnd(event) {
  if (state.mode === "live") {
    state.liveFinished = true;
    if (event.exitCode !== undefined && event.exitCode !== 0) {
      const tail = (event.stderr || []).join("\n");
      showError("Battle process exited with code " + event.exitCode +
        (event.error ? "\n" + event.error : "") +
        (tail ? "\n" + tail : ""));
      setStatus("battle failed");
    } else {
      setStatus("battle finished");
    }
  } else if (state.mode === "replay") {
    setStatus("replay loaded (" + state.frames.length + " turns)");
    if (state.frameIndex < 0 && state.frames.length) {
      state.frameIndex = 0;
    }
    render();
  }
  if (state.source) { state.source.close(); state.source = null; }
}

function openStream(url) {
  if (state.source) state.source.close();
  const source = new EventSource(url + (url.includes("?") ? "&" : "?") +
    "token=" + encodeURIComponent(TOKEN));
  state.source = source;
  source.onmessage = (msg) => {
    try { ingest(JSON.parse(msg.data)); } catch (e) { /* keep streaming */ }
  };
  source.onerror = () => {
    // EventSource retries on its own; the stream-end event closes
    // us explicitly. A hard failure before any frame is an error.
    if (state.frames.length === 0 && state.mode !== "idle") {
      setStatus("stream error — is the viewer still running?");
    }
  };
}

// ---------------------------------------------------------- drawing
// Ported from BattleVisualizer.tsx draw(): same coordinate mapping
// (origin bottom-left, headings 0=north clockwise), paint ops,
// scan arc, bullet trails, explosions, robot body/gun/radar,
// energy bar and labels.

function sizeCanvas() {
  const canvas = $("arena");
  canvas.width = state.config.battlefieldWidth || 800;
  canvas.height = state.config.battlefieldHeight || 600;
}

function currentFrame() {
  return state.frames[state.frameIndex] || null;
}

function draw() {
  const canvas = $("arena");
  const ctx = canvas.getContext("2d");
  const width = state.config.battlefieldWidth || 800;
  const height = state.config.battlefieldHeight || 600;
  const scale = canvas.width / width;
  const frame = currentFrame();
  ctx.clearRect(0, 0, canvas.width, canvas.height);
  ctx.fillStyle = "#17202a";
  ctx.fillRect(0, 0, canvas.width, canvas.height);
  ctx.strokeStyle = "rgba(255,255,255,0.1)";
  ctx.lineWidth = 1;
  for (let x = 0; x <= width; x += 100) {
    ctx.beginPath(); ctx.moveTo(x * scale, 0);
    ctx.lineTo(x * scale, canvas.height); ctx.stroke();
  }
  for (let y = 0; y <= height; y += 100) {
    ctx.beginPath(); ctx.moveTo(0, y * scale);
    ctx.lineTo(canvas.width, y * scale); ctx.stroke();
  }
  if (!frame) return;

  const px = (x) => x * scale;
  const py = (y) => canvas.height - y * scale;
  const dir = (heading) => {
    const rad = (heading * Math.PI) / 180;
    return { dx: Math.sin(rad), dy: -Math.cos(rad) };
  };
  const canvasAngle = (heading) => ((heading - 90) * Math.PI) / 180;

  // Per-turn paint only: exactly this frame's ops, merged across
  // dispatch batches, minus toggled-off robots.
  const paintEvents = (state.paintByFrame.get(frame.round + ":" + frame.turn) || [])
    .filter((e) => !state.hiddenPaint.has(e.robot));
  for (const event of paintEvents) {
    for (const op of event.ops || []) {
      ctx.save();
      if (op.clip) {
        const [cx, cy, cw, ch] = op.clip;
        ctx.beginPath();
        ctx.rect(px(cx), py(cy + ch), cw * scale, ch * scale);
        ctx.clip();
      }
      ctx.strokeStyle = op.color || colorFor(event.robot);
      ctx.fillStyle = op.color || colorFor(event.robot);
      ctx.lineWidth = Math.max(1, (op.width || 1) * scale);
      ctx.setLineDash((op.dash || []).map((d) => d * scale));
      ctx.beginPath();
      if (op.op === "line") {
        ctx.moveTo(px(op.x1 || 0), py(op.y1 || 0));
        ctx.lineTo(px(op.x2 || 0), py(op.y2 || 0));
        ctx.stroke();
      } else if (op.op === "rect") {
        const x = px(op.x || 0), y = py((op.y || 0) + (op.h || 0));
        const w = (op.w || 0) * scale, h = (op.h || 0) * scale;
        if (op.fill) ctx.fillRect(x, y, w, h); else ctx.strokeRect(x, y, w, h);
      } else if (op.op === "oval" || op.op === "arc") {
        const cx = px((op.x || 0) + (op.w || 0) / 2);
        const cy = py((op.y || 0) + (op.h || 0) / 2);
        if (op.op === "arc") {
          const start = -((op.start || 0) * Math.PI) / 180;
          const end = -(((op.start || 0) + (op.extent || 0)) * Math.PI) / 180;
          if (op.fill) ctx.moveTo(cx, cy);
          ctx.ellipse(cx, cy, Math.abs((op.w || 0) * scale) / 2,
            Math.abs((op.h || 0) * scale) / 2, 0, start, end,
            (op.extent || 0) > 0);
          if (op.fill) ctx.closePath();
        } else {
          ctx.ellipse(cx, cy, Math.abs((op.w || 0) * scale) / 2,
            Math.abs((op.h || 0) * scale) / 2, 0, 0, Math.PI * 2);
        }
        if (op.fill) ctx.fill(); else ctx.stroke();
      } else if (op.op === "polygon" || op.op === "polyline") {
        (op.points || []).forEach(([x, y], i) => {
          if (i === 0) ctx.moveTo(px(x), py(y)); else ctx.lineTo(px(x), py(y));
        });
        if (op.op === "polygon") ctx.closePath();
        if (op.fill) ctx.fill(); else ctx.stroke();
      } else if (op.op === "text" && op.text) {
        const fontPx = Math.max(8, (op.fontSize || 12) * scale);
        ctx.font = fontPx + "px system-ui, sans-serif";
        ctx.textAlign = "left";
        ctx.fillText(op.text, px(op.x || 0), py(op.y || 0));
      }
      ctx.restore();
    }
  }
  ctx.lineWidth = 1;
  ctx.setLineDash([]);

  // Scan arcs: swept area prevRadarHeading -> radarHeading.
  for (const robot of frame.robots) {
    if (!robot.alive || robot.prevRadarHeading === undefined) continue;
    let sweep = robot.radarHeading - robot.prevRadarHeading;
    while (sweep > 180) sweep -= 360;
    while (sweep < -180) sweep += 360;
    if (Math.abs(sweep) < 0.01) continue;
    ctx.save();
    ctx.globalAlpha = 0.2;
    ctx.fillStyle = (robot.colors && robot.colors.scan) || colorFor(robot.name);
    ctx.beginPath();
    ctx.moveTo(px(robot.x), py(robot.y));
    ctx.arc(px(robot.x), py(robot.y), SCAN_RANGE * scale,
      canvasAngle(robot.prevRadarHeading),
      canvasAngle(robot.radarHeading), sweep < 0);
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }

  const bulletColor = (bullet) => bullet.color ||
    ((frame.robots.find((r) => r.name === bullet.owner) || {}).colors || {}).bullet ||
    colorFor(bullet.owner);
  for (const bullet of frame.bullets || []) {
    ctx.strokeStyle = bulletColor(bullet);
    ctx.lineWidth = Math.max(1, bullet.power * scale);
    ctx.beginPath();
    ctx.moveTo(px(bullet.prevX ?? bullet.x), py(bullet.prevY ?? bullet.y));
    ctx.lineTo(px(bullet.x), py(bullet.y));
    ctx.stroke();
    ctx.fillStyle = bulletColor(bullet);
    ctx.beginPath();
    ctx.arc(px(bullet.x), py(bullet.y),
      Math.max(2, bullet.power * 1.6 * scale), 0, Math.PI * 2);
    ctx.fill();
  }
  ctx.lineWidth = 1;

  const explosionTurns = state.config.bulletExplosionTurns || 17;
  for (const explosion of frame.explosions || []) {
    const progress = 1 - Math.max(0, explosion.explosionTurnsLeft) / explosionTurns;
    ctx.strokeStyle = "rgba(243, 156, 18, " + (0.9 * (1 - progress)) + ")";
    ctx.lineWidth = 2 * scale;
    ctx.beginPath();
    ctx.arc(px(explosion.x), py(explosion.y),
      (6 + progress * 30) * scale, 0, Math.PI * 2);
    ctx.stroke();
  }
  ctx.lineWidth = 1;

  const robotSize = (state.config.robotSize || 36) * scale;
  for (const robot of frame.robots) {
    const color = (robot.colors && robot.colors.body) || colorFor(robot.name);
    const x = px(robot.x), y = py(robot.y);
    ctx.save();
    ctx.globalAlpha = robot.alive ? 1 : 0.3;
    if (robot.alive) {
      const radar = dir(robot.radarHeading);
      ctx.strokeStyle = (robot.colors &&
        (robot.colors.radar || robot.colors.scan)) || "rgba(255,255,255,0.35)";
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(x + radar.dx * robotSize * 1.6, y + radar.dy * robotSize * 1.6);
      ctx.stroke();
    }
    const body = dir(robot.heading);
    ctx.translate(x, y);
    ctx.rotate(Math.atan2(body.dy, body.dx));
    ctx.fillStyle = color;
    ctx.fillRect(-robotSize / 2, -robotSize / 2, robotSize, robotSize);
    ctx.strokeStyle = state.selectedRobot === robot.name ? "#fff" : "#fff";
    ctx.lineWidth = state.selectedRobot === robot.name ? 3 : 1;
    ctx.strokeRect(-robotSize / 2, -robotSize / 2, robotSize, robotSize);
    ctx.fillStyle = "#fff";
    ctx.beginPath();
    ctx.moveTo(robotSize / 2, 0);
    ctx.lineTo(robotSize / 4, -robotSize / 5);
    ctx.lineTo(robotSize / 4, robotSize / 5);
    ctx.closePath();
    ctx.fill();
    if (!robot.alive) {
      ctx.strokeStyle = "#e74c3c";
      ctx.lineWidth = Math.max(1, 2 * scale);
      ctx.beginPath();
      ctx.moveTo(-robotSize / 2, -robotSize / 2);
      ctx.lineTo(robotSize / 2, robotSize / 2);
      ctx.moveTo(robotSize / 2, -robotSize / 2);
      ctx.lineTo(-robotSize / 2, robotSize / 2);
      ctx.stroke();
    }
    ctx.restore();
    if (robot.alive) {
      const gun = dir(robot.gunHeading);
      ctx.strokeStyle = (robot.colors && robot.colors.gun) || "#fff";
      ctx.lineWidth = 3 * scale;
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(x + gun.dx * robotSize * 0.9, y + gun.dy * robotSize * 0.9);
      ctx.stroke();
      ctx.lineWidth = 1;
      const barW = robotSize, barH = Math.max(2, 3 * scale);
      const barX = x - barW / 2, barY = y + robotSize / 2 + 3 * scale;
      ctx.fillStyle = "rgba(255,255,255,0.25)";
      ctx.fillRect(barX, barY, barW, barH);
      ctx.fillStyle = robot.energy > 30 ? "#2ecc71" : "#e74c3c";
      ctx.fillRect(barX, barY,
        barW * Math.min(1, Math.max(0, robot.energy / 100)), barH);
    }
    const text = label(robot.name) + " · " + Math.max(0, robot.energy).toFixed(0);
    ctx.fillStyle = "#fff";
    ctx.strokeStyle = "rgba(0,0,0,0.75)";
    ctx.lineWidth = 3;
    ctx.lineJoin = "round";
    ctx.font = "13px system-ui, sans-serif";
    ctx.textAlign = "center";
    const half = ctx.measureText(text).width / 2;
    const labelX = Math.min(Math.max(x, half + 2), canvas.width - half - 2);
    const labelY = Math.max(13, y - robotSize / 2 - 6 * scale);
    ctx.strokeText(text, labelX, labelY);
    ctx.fillText(text, labelX, labelY);
  }
}

// ---------------------------------------------------------- panels

function updateFrameLabel() {
  const frame = currentFrame();
  $("frameLabel").textContent = frame
    ? "round " + frame.round + " · turn " + frame.turn +
      " (" + (state.frameIndex + 1) + "/" + state.frames.length + ")"
    : "no battle";
  if (frame) {
    $("scrub").value = state.frameIndex;
    $("roundSelect").value = frame.round;
  }
}

function render() {
  draw();
  updateFrameLabel();
  renderRobotTable();
  renderConsole();
  renderDebugProps();
}

function renderRobotTable() {
  const frame = currentFrame();
  const tbody = $("robotTable").querySelector("tbody");
  tbody.innerHTML = "";
  if (!frame) { $("inspector").textContent = "No robot selected."; return; }
  for (const robot of frame.robots) {
    const tr = document.createElement("tr");
    const color = (robot.colors && robot.colors.body) || colorFor(robot.name);
    tr.innerHTML =
      '<td><span class="swatch" style="background:' + color + '"></span></td>' +
      "<td>" + escapeHtml(label(robot.name)) + (robot.alive ? "" : " (dead)") + "</td>" +
      '<td class="num">' + Math.max(0, robot.energy).toFixed(1) + "</td>" +
      '<td class="num">' + robot.gunHeat.toFixed(2) + "</td>" +
      '<td class="num">' + robot.score.toFixed(0) + "</td>" +
      '<td class="num">' + robot.velocity.toFixed(1) + "</td>" +
      '<td class="num">' + robot.x.toFixed(0) + ", " + robot.y.toFixed(0) + "</td>" +
      '<td class="num">' + robot.heading.toFixed(0) + "° / " +
        robot.gunHeading.toFixed(0) + "° / " + robot.radarHeading.toFixed(0) + "°</td>";
    tr.style.cursor = "pointer";
    tr.onclick = () => selectRobot(robot.name);
    tbody.appendChild(tr);
  }
  renderInspector();
}

function selectRobot(name) {
  state.selectedRobot = name;
  draw();
  renderInspector();
}

function renderInspector() {
  const frame = currentFrame();
  const box = $("inspector");
  if (!frame || !state.selectedRobot) {
    box.textContent = "No robot selected.";
    return;
  }
  const robot = frame.robots.find((r) => r.name === state.selectedRobot);
  if (!robot) { box.textContent = "Selected robot not in this frame."; return; }
  box.textContent =
    label(robot.name) + ": " + (robot.alive ? "alive" : "dead") +
    ", energy " + robot.energy.toFixed(1) +
    ", gun heat " + robot.gunHeat.toFixed(2) +
    ", velocity " + robot.velocity.toFixed(1) +
    ", score " + robot.score.toFixed(0) +
    ", pos (" + robot.x.toFixed(0) + ", " + robot.y.toFixed(0) + ")" +
    ", headings body/gun/radar " + robot.heading.toFixed(0) + "°/" +
    robot.gunHeading.toFixed(0) + "°/" + robot.radarHeading.toFixed(0) + "°";
}

function renderConsole() {
  const frame = currentFrame();
  const filter = $("consoleFilter").value;
  const search = $("consoleSearch").value.toLowerCase();
  const lines = state.consoleLines.filter((l) => {
    if (frame && (l.round > frame.round ||
        (l.round === frame.round && l.turn > frame.turn + 1))) return false;
    if (filter && l.robot !== filter) return false;
    if (search && !l.text.toLowerCase().includes(search)) return false;
    return true;
  }).slice(-500);
  const pre = $("console");
  pre.textContent = lines
    .map((l) => "[" + label(l.robot) + " r" + l.round + " t" + l.turn + "] " + l.text)
    .join("\n");
  pre.scrollTop = pre.scrollHeight;
}

function renderDebugProps() {
  const frame = currentFrame();
  const latest = new Map();
  for (const event of state.debugEvents) {
    if (frame && event.round > frame.round) continue;
    latest.set(event.robot, event.properties || {});
  }
  const box = $("debugProps");
  if (latest.size === 0) { box.textContent = "—"; return; }
  box.innerHTML = [...latest.entries()].map(([robot, props]) =>
    "<div><strong>" + escapeHtml(label(robot)) + "</strong>: " +
    Object.entries(props)
      .map(([k, v]) => escapeHtml(k) + "=" + escapeHtml(String(v)))
      .join(", ") + "</div>").join("");
}

function renderResults() {
  const box = $("results");
  if (!state.results) { box.textContent = "—"; return; }
  const rows = [...state.results].sort((a, b) => b.score - a.score);
  box.innerHTML = "<table><thead><tr><th>robot</th><th>score</th>" +
    "<th>survival</th><th>bullet</th><th>ram</th><th>1sts</th></tr></thead>" +
    "<tbody>" + rows.map((r) =>
      "<tr><td>" + escapeHtml(label(r.robotName)) + "</td>" +
      '<td class="num">' + r.score + '</td><td class="num">' + r.survival +
      '</td><td class="num">' + r.bulletDamage + '</td><td class="num">' +
      Math.round((r.ramDamageTimes2 || 0) / 2) + '</td><td class="num">' +
      r.firsts + "</td></tr>").join("") + "</tbody></table>";
}

function renderPaintToggles() {
  const box = $("paintToggles");
  box.innerHTML = "";
  if (state.paintRobots.size === 0) return;
  const title = document.createElement("span");
  title.textContent = "paint:";
  box.appendChild(title);
  for (const robot of state.paintRobots) {
    const labelEl = document.createElement("label");
    const checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    checkbox.checked = !state.hiddenPaint.has(robot);
    checkbox.onchange = () => {
      if (checkbox.checked) state.hiddenPaint.delete(robot);
      else state.hiddenPaint.add(robot);
      draw();
    };
    labelEl.append(checkbox, document.createTextNode(" " + label(robot)));
    box.appendChild(labelEl);
  }
}

function escapeHtml(text) {
  return String(text).replace(/[&<>"']/g, (c) => ({
    "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
  }[c]));
}

// ---------------------------------------------------------- transport

function speedTps() { return parseFloat($("speed").value); }

function setPlaying(playing) {
  state.playing = playing;
  $("playBtn").textContent = playing ? "⏸" : "▶";
  if (state.playTimer) { clearInterval(state.playTimer); state.playTimer = null; }
  if (!playing) return;
  if (state.mode === "live" && !state.liveFinished && $("follow").checked) {
    control("resume");
    return;
  }
  // Local playback (replay, or scrubbing behind the live edge).
  const tps = speedTps() || 1000;
  const stepMs = Math.max(1, 1000 / tps);
  state.playTimer = setInterval(() => {
    if (state.frameIndex >= state.frames.length - 1) {
      if (state.mode === "live" && !state.liveFinished) {
        $("follow").checked = true;
        control("resume");
      }
      setPlaying(false);
      if (state.mode === "live" && !state.liveFinished) {
        state.playing = true;
        $("playBtn").textContent = "⏸";
      }
      return;
    }
    state.frameIndex++;
    render();
  }, stepMs);
}

function pauseAll() {
  setPlaying(false);
  if (state.mode === "live" && !state.liveFinished) control("pause");
}

function stepTurns(n) {
  pauseLocal();
  const atEdge = state.frameIndex >= state.frames.length - 1;
  if (state.mode === "live" && !state.liveFinished && atEdge) {
    $("follow").checked = true;
    control("step", n);
  } else {
    state.frameIndex = Math.min(state.frames.length - 1,
      Math.max(0, state.frameIndex + n));
    render();
  }
}
function pauseLocal() {
  state.playing = false;
  $("playBtn").textContent = "▶";
  if (state.playTimer) { clearInterval(state.playTimer); state.playTimer = null; }
}

function control(action, value) {
  if (!state.battleId) return;
  post("/api/battle/control",
    { id: state.battleId, action, value }).catch((e) => showError(e.message));
}

$("playBtn").onclick = () => {
  if (state.playing) pauseAll(); else setPlaying(true);
};
$("stepBtn").onclick = () => stepTurns(1);
$("step10Btn").onclick = () => stepTurns(10);
$("roundBtn").onclick = () => {
  const frame = currentFrame();
  if (!frame) return;
  const next = state.frames.findIndex(
    (f, i) => i > state.frameIndex && f.round > frame.round);
  if (next >= 0) { pauseLocal(); state.frameIndex = next; render(); }
};
$("roundSelect").onchange = (e) => {
  const round = +e.target.value;
  const idx = state.frames.findIndex((f) => f.round === round);
  if (idx >= 0) { pauseLocal(); state.frameIndex = idx; render(); }
};
$("scrub").oninput = (e) => {
  pauseLocal();
  state.frameIndex = +e.target.value;
  $("follow").checked = state.frameIndex >= state.frames.length - 1;
  render();
};
$("speed").onchange = () => {
  if (state.mode === "live" && !state.liveFinished) {
    control("speed", speedTps());
  }
  if (state.playing) setPlaying(true); // re-arm timer at new speed
};
$("consoleFilter").onchange = renderConsole;
$("consoleSearch").oninput = renderConsole;
$("arena").onclick = (e) => {
  const frame = currentFrame();
  if (!frame) return;
  const rect = $("arena").getBoundingClientRect();
  const x = (e.clientX - rect.left) / rect.width *
    (state.config.battlefieldWidth || 800);
  const y = (1 - (e.clientY - rect.top) / rect.height) *
    (state.config.battlefieldHeight || 600);
  let best = null, bestDist = 40;
  for (const robot of frame.robots) {
    const d = Math.hypot(robot.x - x, robot.y - y);
    if (d < bestDist) { bestDist = d; best = robot; }
  }
  if (best) selectRobot(best.name);
};

document.addEventListener("keydown", (e) => {
  if (/INPUT|TEXTAREA|SELECT/.test(document.activeElement.tagName)) return;
  if (e.code === "Space") { e.preventDefault(); $("playBtn").click(); }
  else if (e.key === "ArrowRight") stepTurns(e.shiftKey ? 10 : 1);
  else if (e.key === "ArrowLeft") stepTurns(-1);
  else if (e.key === "r" || e.key === "R") $("roundBtn").click();
  else if (e.key === "l" || e.key === "L") {
    $("follow").checked = !$("follow").checked;
    if ($("follow").checked && state.frames.length) {
      state.frameIndex = state.frames.length - 1;
      render();
    }
  } else if (/^[1-9]$/.test(e.key)) {
    const options = [...$("speed").options];
    const idx = Math.min(options.length - 1, +e.key - 1);
    $("speed").selectedIndex = idx;
    $("speed").onchange();
  }
});

// ---------------------------------------------------------- setup / picker

function renderPicker() {
  const box = $("robotPicker");
  box.innerHTML = "";
  if (state.robots.length === 0) {
    box.textContent = "No robots found.";
    return;
  }
  state.robots.forEach((robot, i) => {
    const row = document.createElement("label");
    const checkbox = document.createElement("input");
    checkbox.type = "checkbox";
    checkbox.dataset.index = i;
    checkbox.className = "robot-check";
    checkbox.disabled = !!robot.error;
    const count = document.createElement("input");
    count.type = "number";
    count.min = 1; count.max = 8; count.value = 1;
    count.style.width = "44px";
    count.className = "robot-count";
    count.title = "copies (mirror/melee duplicates)";
    const name = document.createElement("span");
    name.textContent = robot.className || robot.path;
    const meta = document.createElement("span");
    meta.className = robot.error ? "bad" : "meta";
    meta.textContent = robot.error
      ? robot.error
      : [robot.version, robot.author].filter(Boolean).join(" · ");
    row.append(checkbox, name, meta, count);
    row.title = robot.path;
    box.appendChild(row);
  });
}

function selectedRobots() {
  const out = [];
  document.querySelectorAll(".robot-check:checked").forEach((check) => {
    const row = check.closest("label");
    const count = Math.max(1, parseInt(row.querySelector(".robot-count").value, 10) || 1);
    for (let i = 0; i < count; i++) {
      out.push(state.robots[+check.dataset.index].path);
    }
  });
  return out;
}

function collectSetup() {
  return {
    robots: selectedRobots(),
    rounds: parseInt($("rounds").value, 10) || 10,
    width: parseInt($("width").value, 10) || 800,
    height: parseInt($("height").value, 10) || 600,
    gunCooling: parseFloat($("gunCooling").value) || 0.1,
    inactivity: parseInt($("inactivity").value, 10) || 450,
    seed: $("seed").value.trim() || null,
    tps: speedTps(),
    generousCpu: $("generousCpu").checked,
  };
}

function applySetup(setup) {
  if (!setup) return;
  $("rounds").value = setup.rounds ?? 10;
  $("width").value = setup.width ?? 800;
  $("height").value = setup.height ?? 600;
  $("gunCooling").value = setup.gunCooling ?? 0.1;
  $("inactivity").value = setup.inactivity ?? 450;
  $("seed").value = setup.seed ?? "";
  $("generousCpu").checked = !!setup.generousCpu;
  if (setup.tps !== undefined) {
    const match = [...$("speed").options]
      .find((o) => parseFloat(o.value) === setup.tps);
    if (match) $("speed").value = match.value;
  }
  // Re-check picker rows whose jar is in the setup (with counts).
  const counts = new Map();
  for (const path of setup.robots || []) {
    counts.set(path, (counts.get(path) || 0) + 1);
  }
  document.querySelectorAll(".robot-check").forEach((check) => {
    const robot = state.robots[+check.dataset.index];
    const count = counts.get(robot.path) || 0;
    check.checked = count > 0;
    check.closest("label").querySelector(".robot-count").value =
      Math.max(1, count);
  });
}

async function runBattle(setup) {
  if (!setup.robots || setup.robots.length < 2) {
    showError("Pick at least 2 robots (melee: pick more).");
    return;
  }
  showError(null);
  resetBattle();
  state.mode = "live";
  state.liveFinished = false;
  state.lastSetup = setup;
  $("follow").checked = true;
  setStatus("starting battle…");
  try {
    const reply = await post("/api/battle", setup);
    state.battleId = reply.id;
    state.lastSeed = reply.seed;
    $("seedLabel").textContent = "seed " + reply.seed + " (click to copy)";
    setStatus("battle running");
    state.playing = true;
    $("playBtn").textContent = "⏸";
    openStream("/api/battle/events?id=" + encodeURIComponent(reply.id));
    refreshHistory();
    updateWatch();
  } catch (e) {
    setStatus("could not start battle");
    showError(e.message);
  }
}

$("runBtn").onclick = () => runBattle(collectSetup());
$("rerunBtn").onclick = () => {
  const setup = state.lastSetup || collectSetup();
  runBattle(Object.assign({}, setup,
    { seed: state.lastSeed || setup.seed }));
};
$("rerunFreshBtn").onclick = () => {
  const setup = state.lastSetup || collectSetup();
  runBattle(Object.assign({}, setup, { seed: null }));
};
$("stopBtn").onclick = () => {
  control("stop");
  pauseLocal();
  setStatus("stopping…");
};
$("seedLabel").onclick = () => {
  if (state.lastSeed) navigator.clipboard?.writeText(state.lastSeed);
};
$("saveBtn").onclick = async () => {
  if (!state.battleId) { showError("No live battle to save."); return; }
  const path = $("savePath").value.trim();
  if (!path) { showError("Enter a path to save the recording to."); return; }
  try {
    const reply = await post("/api/battle/save",
      { id: state.battleId, path });
    setStatus("recording saved to " + reply.path);
  } catch (e) { showError(e.message); }
};
$("arenaPreset").onchange = (e) => {
  const [w, h] = e.target.value.split("x");
  $("width").value = w;
  $("height").value = h;
};
$("scanBtn").onclick = async () => {
  const dirs = $("scanDirs").value.split("\n").map((s) => s.trim()).filter(Boolean);
  setStatus("scanning…");
  try {
    const reply = await post("/api/scan", { dirs });
    state.robots = reply.robots;
    renderPicker();
    setStatus("found " + reply.robots.filter((r) => !r.error).length +
      " robots" + (reply.robots.some((r) => r.error)
        ? " (" + reply.robots.filter((r) => r.error).length + " bad jars)" : ""));
  } catch (e) { showError(e.message); }
};
$("samplesBtn").onclick = async () => {
  setStatus("building sample robots…");
  try {
    const reply = await api("/api/samples");
    const known = new Set(state.robots.map((r) => r.path));
    for (const robot of reply.robots) {
      if (!known.has(robot.path)) state.robots.push(robot);
    }
    renderPicker();
    setStatus("samples ready — pick two and Run");
  } catch (e) { showError(e.message); setStatus("samples failed"); }
};
$("replayBtn").onclick = () => openReplay($("replayPath").value.trim());

function openReplay(path) {
  if (!path) { showError("Enter a recording path."); return; }
  showError(null);
  resetBattle();
  state.mode = "replay";
  state.liveFinished = true;
  setStatus("loading replay…");
  openStream("/api/replay/events?path=" + encodeURIComponent(path));
}

// ---------------------------------------------------------- presets/history/watch

const BUILTIN_PRESETS = {
  __access: { rounds: 10, width: 800, height: 600 },
  __main: { rounds: 35, width: 800, height: 600 },
  __classic: { rounds: 50, width: 800, height: 600 },
};

function renderPresets() {
  const select = $("presetSelect");
  [...select.options].forEach((o) => {
    if (!o.value.startsWith("__") && o.value !== "") o.remove();
  });
  for (const name of Object.keys(state.presets)) {
    const opt = document.createElement("option");
    opt.value = name;
    opt.textContent = name;
    select.appendChild(opt);
  }
}
$("applyPresetBtn").onclick = () => {
  const name = $("presetSelect").value;
  if (!name) return;
  const preset = BUILTIN_PRESETS[name] || state.presets[name];
  if (preset) applySetup(Object.assign({}, collectSetup(), preset));
};
$("savePresetBtn").onclick = async () => {
  const name = $("presetName").value.trim();
  if (!name) { showError("Name the preset first."); return; }
  try {
    const reply = await post("/api/presets",
      { name, setup: collectSetup() });
    state.presets = reply.presets;
    renderPresets();
    setStatus("preset saved: " + name);
  } catch (e) { showError(e.message); }
};
$("deletePresetBtn").onclick = async () => {
  const name = $("presetSelect").value;
  if (!name || name.startsWith("__")) return;
  try {
    const reply = await post("/api/presets", { name, delete: true });
    state.presets = reply.presets;
    renderPresets();
  } catch (e) { showError(e.message); }
};

function renderHistory(history) {
  const box = $("history");
  box.innerHTML = "";
  if (!history || history.length === 0) { box.textContent = "—"; return; }
  for (const entry of history.slice(0, 10)) {
    const div = document.createElement("div");
    const when = new Date(entry.at).toLocaleString();
    const robots = (entry.setup.robots || [])
      .map((p) => p.split("/").pop()).join(" vs ");
    div.textContent = when + " · " + robots + " · seed " + entry.seed + " ";
    const btn = document.createElement("button");
    btn.textContent = "restore";
    btn.onclick = () => applySetup(
      Object.assign({}, entry.setup, { seed: entry.seed }));
    div.appendChild(btn);
    box.appendChild(div);
  }
}
async function refreshHistory() {
  try {
    const reply = await api("/api/state");
    renderHistory(reply.history);
  } catch (e) { /* history is best-effort */ }
}

async function updateWatch() {
  const enabled = $("watch").checked;
  const robots = (state.lastSetup && state.lastSetup.robots) ||
    selectedRobots();
  try {
    const reply = await post("/api/watch", { enabled, robots });
    state.watchGeneration = reply.generation;
  } catch (e) { showError(e.message); }
}
$("watch").onchange = updateWatch;
setInterval(async () => {
  if (!$("watch").checked || state.watchGeneration === null) return;
  try {
    const reply = await api("/api/watch");
    if (reply.generation !== state.watchGeneration) {
      state.watchGeneration = reply.generation;
      setStatus("jar changed — re-running");
      const setup = state.lastSetup || collectSetup();
      runBattle(Object.assign({}, setup,
        { seed: state.lastSeed || setup.seed }));
    }
  } catch (e) { /* poll again */ }
}, 1000);

// ---------------------------------------------------------- boot

(async function boot() {
  sizeCanvas();
  draw();
  try {
    const reply = await api("/api/state");
    $("version").textContent = "v" + reply.version;
    $("scanDirs").value = (reply.scanDirs || []).join("\n");
    state.presets = reply.presets || {};
    renderPresets();
    renderHistory(reply.history);
  } catch (e) {
    showError("Cannot reach viewer server: " + e.message);
  }
  const params = new URLSearchParams(location.search);
  if (params.get("replay")) {
    $("replayPath").value = params.get("replay");
    openReplay(params.get("replay"));
  }
})();
