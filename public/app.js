'use strict';

const $ = (id) => document.getElementById(id);

// Random id for this page load only. Nothing is stored on the device.
// (crypto.randomUUID is not used because it is missing on plain-http LAN addresses.)
const clientId = Array.from(crypto.getRandomValues(new Uint8Array(12)),
  (byte) => byte.toString(16).padStart(2, '0')).join('');

let state = null;
let clockOffset = 0;      // server clock minus phone clock
let adminCode = '';
let chimedRound = -1;
let source = null;
let toastTimer = 0;
let audio = null;

function post(path, body = '') {
  return fetch(`${path}?id=${clientId}`, { method: 'POST', body });
}

function connect() {
  source = new EventSource(`/events?id=${clientId}`);
  source.onmessage = (event) => {
    state = JSON.parse(event.data);
    clockOffset = state.serverNow - Date.now();
    if (state.youWon && chimedRound !== state.round) {
      chimedRound = state.round;
      celebrate();
    }
    render();
  };
  source.addEventListener('kicked', () => toast('Another host took admin mode'));
  source.onerror = () => {
    state = null; // EventSource reconnects by itself
    render();
  };
}

function secondsUntil(serverTime) {
  return Math.max(0, Math.ceil((serverTime - clockOffset - Date.now()) / 1000));
}

function render() {
  const buzzer = $('buzzer');
  const admin = Boolean(state && state.admin);
  const players = state ? state.players : 0;

  $('topCount').textContent = players;
  $('count').textContent = players;
  buzzer.hidden = admin;
  $('reset').hidden = !admin;
  $('adminExit').hidden = !admin;
  $('adminOpen').hidden = admin;

  buzzer.classList.toggle('winner', Boolean(state && state.youWon));
  buzzer.classList.toggle('loser', Boolean(state && state.hasWinner && !state.youWon));

  if (!state) {
    buzzer.textContent = 'Connecting…';
    buzzer.disabled = true;
    setStatus('');
    return;
  }

  if (state.youWon) buzzer.textContent = 'Winner!';
  else if (state.hasWinner) buzzer.textContent = state.youPressed ? 'Pressed' : 'Too slow';
  else buzzer.textContent = 'PUSH';
  buzzer.disabled = state.youPressed || state.phase === 'locked';

  const tally = `${state.pressed} of ${state.players} pressed`;
  if (state.phase === 'counting') {
    setStatus(tally, secondsUntil(state.countdownEndsAt));
  } else if (state.phase === 'locked') {
    setStatus(`Round over. ${tally}. Auto reset in`, `${secondsUntil(state.resetAt)}s`);
  } else {
    setStatus(admin ? 'You are the host' : 'Be the first!');
  }
}

function setStatus(text, big) {
  const status = $('status');
  status.textContent = text;
  if (big !== undefined) {
    const number = document.createElement('b');
    number.textContent = big;
    status.append(number);
  }
}

function toast(message) {
  $('toast').textContent = message;
  $('toast').hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { $('toast').hidden = true; }, 3500);
}

// Phones only allow sound after a touch, so the audio context is opened on the first one.
function unlockAudio() {
  const AudioContext = window.AudioContext || window.webkitAudioContext;
  if (!AudioContext) return;
  audio = audio || new AudioContext();
  if (audio.state !== 'running') audio.resume();
}

function celebrate() {
  if (navigator.vibrate) navigator.vibrate([80, 40, 160]);
  if (!audio) return;
  // Success chime: C, E, G, high C.
  [523.25, 659.25, 783.99, 1046.5].forEach((frequency, index) => {
    const start = audio.currentTime + index * 0.11;
    const oscillator = audio.createOscillator();
    const gain = audio.createGain();
    oscillator.type = 'triangle';
    oscillator.frequency.value = frequency;
    gain.gain.setValueAtTime(0.0001, start);
    gain.gain.exponentialRampToValueAtTime(0.35, start + 0.02);
    gain.gain.exponentialRampToValueAtTime(0.0001, start + 0.6);
    oscillator.connect(gain).connect(audio.destination);
    oscillator.start(start);
    oscillator.stop(start + 0.65);
  });
}

document.addEventListener('pointerdown', unlockAudio);
document.addEventListener('keydown', unlockAudio);

// pointerdown reacts the moment the finger lands; click covers keyboard users.
function press() {
  const buzzer = $('buzzer');
  if (buzzer.disabled) return;
  buzzer.disabled = true;
  unlockAudio();
  post('/press').catch(() => { toast('No connection'); render(); });
}
$('buzzer').addEventListener('pointerdown', press);
$('buzzer').addEventListener('click', press);

$('reset').addEventListener('click', () => {
  post('/reset', adminCode).catch(() => toast('No connection'));
});

$('adminExit').addEventListener('click', () => {
  post('/admin/exit').catch(() => toast('No connection'));
});

$('adminOpen').addEventListener('click', () => {
  $('code').value = '';
  $('codeError').textContent = '';
  $('adminDialog').showModal();
});

$('adminCancel').addEventListener('click', () => $('adminDialog').close());

$('adminForm').addEventListener('submit', async (event) => {
  event.preventDefault();
  const code = $('code').value.trim();
  try {
    const response = await post('/admin', code);
    if (response.ok) {
      adminCode = code;
      $('adminDialog').close();
    } else {
      $('codeError').textContent = response.status === 403 ? 'Wrong code' : 'Not connected yet, try again';
    }
  } catch {
    $('codeError').textContent = 'No connection';
  }
});

// Leave the session right away when the page is closed, and rejoin if it is restored.
window.addEventListener('pagehide', () => {
  source.close();
  navigator.sendBeacon(`/leave?id=${clientId}`);
  state = null;
});
window.addEventListener('pageshow', (event) => {
  if (event.persisted) connect();
});

setInterval(() => {
  if (state && state.phase !== 'idle') render();
}, 200);

connect();
