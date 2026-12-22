// SPDX-License-Identifier: GPL-3.0-or-later
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function element(dataset = {}) {
  const activeClasses = new Set();
  const handlers = new Map();
  const attributes = new Map();
  const children = new Map();
  return {
    dataset, style: {},
    setAttribute: (name, value) => attributes.set(name, value),
    getAttribute: name => attributes.get(name),
    classList: {
      add: name => activeClasses.add(name),
      remove: name => activeClasses.delete(name),
      contains: name => activeClasses.has(name),
      toggle(name, enabled) {
        if (enabled ?? !activeClasses.has(name)) activeClasses.add(name);
        else activeClasses.delete(name);
      },
    },
    addEventListener(name, callback) {
      if (!handlers.has(name)) handlers.set(name, []);
      handlers.get(name).push(callback);
    },
    emit(name, fields = {}) {
      for (const callback of handlers.get(name) ?? []) {
        callback({ preventDefault() {}, pointerId: 1, ...fields });
      }
    },
    querySelector(selector) {
      if (!children.has(selector)) children.set(selector, element());
      return children.get(selector);
    },
    setPointerCapture() {},
    getBoundingClientRect: () => ({ left: 0, top: 0, width: 200, height: 200 }),
  };
}

const raw = path.join(__dirname, '../../android/src/main/res/raw');
const html = fs.readFileSync(path.join(raw, 'tv_controller.html'), 'utf8');
const transport = fs.readFileSync(path.join(raw, 'tv_controller_transport.js'), 'utf8');
const inline = html.match(/<script>([\s\S]*?)<\/script>/)[1];
assert.equal(inline.trim(), transport.trim(), 'The standalone and QR views share the same input logic');
const kidsDisc = html.match(/<main id="deck-kids"[^>]*>[\s\S]*?<div class="action-disc">([\s\S]*?)<\/main>/)[1];
const proDeck = html.match(/<main id="deck-pro"[^>]*>([\s\S]*?)<\/main>/)[1];
const actionCommands = [...kidsDisc.matchAll(/<button\b[^>]*\bdata-cmd="([^"]+)"/g)].map(match => match[1]);
assert.deepEqual(actionCommands, ['fire', 'brake', 'accel']);
const accelMarkup = /<button\b[^>]*\bdata-cmd="accel"[^>]*>[\s\S]*?<\/button>/;
assert.equal(kidsDisc.match(accelMarkup)[0], proDeck.match(accelMarkup)[0]);

function runPage(script, { width = 390, height = 844, orientation } = {}) {
  const tabs = ['kids', 'pro', 'menu'].map(mode => element({ mode }));
  tabs[0].classList.add('active');
  const buttons = Object.fromEntries(actionCommands.map(cmd => [cmd, element({ cmd })]));
  const sticks = { 'stick-kids': element(), 'stick-pro': element() };
  const views = new Map(Object.entries(sticks));
  const window = { ...element(), innerWidth: width, innerHeight: height, screen: { orientation } };
  const document = {
    ...element(),
    querySelectorAll: selector => selector === '.seg-btn' ? tabs : Object.values(buttons),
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
    state(mode) { this.onmessage?.({ data: JSON.stringify({ type: 'state', mode }) }); }
    close() {
      this.readyState = 3;
      this.onclose();
    }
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
  vm.runInNewContext(script, {
    document, window, WebSocket, navigator: {}, performance: { now: () => 0 },
    location: { protocol: 'http:', host: '192.168.1.2:8765' },
    localStorage: { getItem: key => storage.get(key), setItem: (key, value) => storage.set(key, value) },
    setTimeout: (callback, delay) => (timeouts.set(++timer, { callback, delay }), timer),
    clearTimeout: id => timeouts.delete(id),
    setInterval: () => ++timer, clearInterval() {},
  });
  return {
    buttons, sticks, window, document, sockets, timeouts, runTimeout,
    resize(width, height) {
      window.innerWidth = width;
      window.innerHeight = height;
      window.emit('resize');
    },
    deck: () => tabs.find(t => t.classList.contains('active'))?.dataset.mode,
    choose: name => tabs.find(t => t.dataset.mode === name).emit('click'),
  };
}
const { buttons: { fire }, sticks, window, document, sockets, timeouts, runTimeout,
  deck, choose } = runPage(transport);
assert.equal(document.title, '萌宠卡丁车 · 手机手柄');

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
phone.close();
runTimeout(1500);
phone = sockets[1];
phone.onopen();
phone.state('menu');
assert.equal(deck(), 'menu', 'A new connection always synchronizes with the TV');

for (const script of [inline, transport]) {
  const page = runPage(script);
  const { accel } = page.buttons;
  let connection = page.sockets[0];
  connection.onopen();
  connection.state('race');

  function expectRelease(release) {
    const start = keys(connection).length;
    accel.emit('pointerdown');
    assert.equal(accel.classList.contains('pressed'), true);
    release();
    assert.equal(accel.classList.contains('pressed'), false);
    accel.emit('pointerup'); // A late event must not emit a second key-up.
    assert.deepEqual(keys(connection).slice(start), [['accel', true], ['accel', false]]);
  }

  for (const event of ['pointerup', 'pointercancel', 'lostpointercapture']) {
    expectRelease(() => accel.emit(event));
  }
  expectRelease(() => page.choose('pro'));
  page.choose('kids');
  expectRelease(() => page.window.emit('blur'));

  accel.emit('pointerdown');
  connection.close();
  assert.equal(accel.classList.contains('pressed'), false);
  page.runTimeout(1500);
  connection = page.sockets[1];
  connection.onopen();
  connection.state('race');
  assert.deepEqual(keys(connection), [], 'Reconnect must not carry the previous hold');
  expectRelease(() => accel.emit('pointerup'));
  expectRelease(() => page.window.emit('pagehide'));
}

const nativeRequests = [];
const orientationPage = runPage(transport, {
  orientation: {
    lock(mode) {
      nativeRequests.push(mode);
      return Promise.reject(new Error('Orientation lock unavailable'));
    },
    unlock() { nativeRequests.push('unlock'); },
  },
});
const stage = orientationPage.document.getElementById('pad-stage');
const toggleOrientation = orientationPage.document.getElementById('btn-orientation');
const orientationLabel = orientationPage.document.getElementById('orientation-label');
const orientationPhone = orientationPage.sockets[0];
const orientationStick = orientationPage.sticks['stick-kids'];
const cap = orientationStick.querySelector('.stick-cap');

function expectOrientation(layout, rotated, action) {
  assert.equal(stage.dataset.layout, layout);
  assert.equal(stage.classList.contains('rotated'), rotated);
  assert.equal(orientationLabel.textContent, action);
  assert.equal(toggleOrientation.getAttribute('aria-label'), '切换到' + action);
}

expectOrientation('portrait', false, '横屏');
orientationPhone.onopen();
orientationPhone.state('race');
point(orientationStick, 'pointerdown', 60, 100);
orientationPage.buttons.accel.emit('pointerdown');
toggleOrientation.emit('click');
assert.deepEqual(nativeRequests, ['landscape']);
expectOrientation('landscape', true, '竖屏');
assert.deepEqual(keys(orientationPhone).slice(-4), [
  ['steer_left', true], ['accel', true], ['steer_left', false], ['accel', false],
]);
assert.equal(cap.style.transform, 'translate(0px, 0px)');
for (const [y, cmd] of [[60, 'steer_left'], [140, 'steer_right']]) {
  point(orientationStick, 'pointerdown', 100, y);
  point(orientationStick, 'pointerup', 100, y);
  assert.deepEqual(keys(orientationPhone).slice(-2), [[cmd, true], [cmd, false]]);
}

orientationPhone.state('menu');
orientationPage.choose('kids');
for (const [x, y, direction, transform] of [
  [100, 60, 'left', 'translate(-40.0px, 0.0px)'],
  [100, 140, 'right', 'translate(40.0px, 0.0px)'],
  [140, 100, 'up', 'translate(0.0px, -40.0px)'],
  [60, 100, 'down', 'translate(0.0px, 40.0px)'],
]) {
  point(orientationStick, 'pointerdown', x, y);
  assert.equal(cap.style.transform, transform);
  point(orientationStick, 'pointerup', x, y);
  assert.deepEqual(keys(orientationPhone).slice(-2), [['dpad_' + direction, true], ['dpad_' + direction, false]]);
}

point(orientationStick, 'pointerdown', 100, 60);
orientationPage.resize(844, 390);
expectOrientation('landscape', false, '竖屏');
assert.deepEqual(keys(orientationPhone).slice(-2), [['dpad_left', true], ['dpad_left', false]]);
assert.equal(orientationPage.timeouts.size, 0, 'Physical rotation cancels menu repeat');
point(orientationStick, 'pointerdown', 60, 100);
toggleOrientation.emit('click');
expectOrientation('portrait', false, '横屏');
assert.deepEqual(nativeRequests, ['landscape', 'unlock']);
assert.deepEqual(keys(orientationPhone).slice(-2), [['dpad_left', true], ['dpad_left', false]]);

const autoPage = runPage(inline, { width: 667, height: 375 });
const autoStage = autoPage.document.getElementById('pad-stage');
assert.equal(autoStage.dataset.layout, 'landscape');
assert.equal(autoStage.classList.contains('rotated'), false);
autoPage.resize(375, 667);
assert.equal(autoStage.dataset.layout, 'portrait');
assert.equal(autoStage.classList.contains('rotated'), false);

console.log('Controller input, orientation fallback, rotated axes and release checks passed');
