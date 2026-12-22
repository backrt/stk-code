// SPDX-License-Identifier: GPL-3.0-or-later
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function element(dataset = {}) {
  const activeClasses = new Set();
  const handlers = new Map();
  return {
    dataset, style: {},
    classList: {
      add: name => activeClasses.add(name),
      remove: name => activeClasses.delete(name),
      contains: name => activeClasses.has(name),
      toggle(name, enabled) {
        if (enabled ?? !activeClasses.has(name)) activeClasses.add(name);
        else activeClasses.delete(name);
      },
    },
    addEventListener: (name, callback) => handlers.set(name, callback),
    emit(name, fields = {}) {
      handlers.get(name)?.({ preventDefault() {}, pointerId: 1, ...fields });
    },
    querySelector: () => element(),
    setPointerCapture() {},
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 200, height: 200 }),
  };
}

const tabs = ['kids', 'pro', 'menu'].map(mode => element({ mode }));
const fire = element({ cmd: 'fire' });
const sticks = { 'stick-kids': element(), 'stick-pro': element() };
const views = new Map(Object.entries(sticks));
const window = element();
const document = {
  ...element(),
  querySelectorAll: selector => selector === '.seg-btn' ? tabs : [fire],
  getElementById(id) {
    if (!views.has(id)) views.set(id, element());
    return views.get(id);
  },
};
const sockets = [];
class WebSocket {
  static OPEN = 1;
  constructor() {
    this.readyState = WebSocket.OPEN;
    this.bufferedAmount = 0;
    this.sent = [];
    sockets.push(this);
  }
  send(data) { this.sent.push(JSON.parse(data)); }
  state(mode) { this.onmessage({ data: JSON.stringify({ type: 'state', mode }) }); }
}
const timeouts = new Map();
let timer = 0;
function runTimeout(delay) {
  const pending = [...timeouts].find(([, task]) => task.delay === delay);
  assert.ok(pending, 'Expected timer for ' + delay);
  timeouts.delete(pending[0]);
  pending[1].callback();
}
const storage = new Map();
const script = fs.readFileSync(path.join(__dirname,
  '../../android/src/main/res/raw/tv_controller_transport.js'), 'utf8');
vm.runInNewContext(script, {
  document, window, WebSocket, navigator: {}, performance: { now: () => 0 },
  location: { protocol: 'http:', host: '192.168.1.2:8765' },
  localStorage: { getItem: key => storage.get(key), setItem: (key, value) => storage.set(key, value) },
  setTimeout: (callback, delay) => (timeouts.set(++timer, { callback, delay }), timer),
  clearTimeout: id => timeouts.delete(id),
  setInterval: () => ++timer, clearInterval() {},
});
assert.equal(document.title, '萌宠卡丁车 · 手机手柄');

function deck() { return tabs.find(t => t.classList.contains('active'))?.dataset.mode; }
function choose(name) { tabs.find(t => t.dataset.mode === name).emit('click'); }
function point(stick, action, x, y) { stick.emit(action, { clientX: x, clientY: y }); }
const keys = socket => socket.sent.filter(msg => msg.cmd).map(msg => [msg.cmd, msg.down]);
let phone = sockets[0];
phone.onopen();
phone.state('menu');
assert.equal(deck(), 'menu');
phone.state('race');
assert.equal(deck(), 'kids', 'The default driving layout is kids');
choose('pro');
phone.state('menu');
assert.equal(deck(), 'menu');
phone.state('race');
assert.equal(deck(), 'pro', 'Restore the manually selected driving layout');
phone.state('menu');
choose('kids');
phone.state('menu');
assert.equal(deck(), 'kids', 'Duplicate state frames preserve the manual tab');

const stick = sticks['stick-kids'];
let start = keys(phone).length;
point(stick, 'pointerdown', 103, 104);
assert.equal(keys(phone).length, start, 'Center dead zone sends no key');
for (const [x, y] of [[100, 140], [50, 100], [100, 50], [150, 100]]) {
  point(stick, 'pointermove', x, y);
}
point(stick, 'pointermove', 148, 102);
assert.deepEqual(keys(phone).slice(start), [
  ['dpad_down', true], ['dpad_down', false], ['dpad_left', true], ['dpad_left', false],
  ['dpad_up', true], ['dpad_up', false], ['dpad_right', true],
]);
runTimeout(380);
assert.deepEqual(keys(phone).slice(-2), [['dpad_right', false], ['dpad_right', true]]);
window.emit('blur');
assert.deepEqual(keys(phone).slice(-1), [['dpad_right', false]]);
assert.equal(timeouts.size, 0, 'Blur cancels repeats');
fire.emit('pointerdown');
phone.state('race');
assert.deepEqual(keys(phone).slice(-2), [['dpad_ok', true], ['dpad_ok', false]]);
point(stick, 'pointerdown', 100, 155);
point(stick, 'pointerup', 100, 155);
assert.deepEqual(keys(phone).slice(-2), [['look_back', true], ['look_back', false]]);
phone.onclose();
runTimeout(1500);
phone = sockets[1];
phone.onopen();
phone.state('menu');
assert.equal(deck(), 'menu', 'A new connection always synchronizes with the TV');
console.log('Phone tabs, menu joystick, repeat, select, look-back and reconnect passed');
