(function () {
      const segBtns = document.querySelectorAll('.seg-btn');
      const decks = {
        kids: document.getElementById('deck-kids'),
        pro: document.getElementById('deck-pro'),
        menu: document.getElementById('deck-menu'),
      };
      const connLabel = document.getElementById('conn-label');
      const vibBtn = document.getElementById('btn-vib');
      const fullBtn = document.getElementById('btn-full');

      let vibOn = true;
      let ws = null;
      let retry = 0;
      let heartbeat = 0;
      let lastPong = 0;
      let lastPing = 0;
      const releaseControls = [];
      const isLan = /^https?:$/.test(location.protocol) && Boolean(location.host);

      function haptic(ms) {
        if (vibOn && navigator.vibrate) navigator.vibrate(ms);
      }

      function send(message) {
        if (!ws || ws.readyState !== WebSocket.OPEN) return;
        if (ws.bufferedAmount > 8192) {
          ws.close();
          return;
        }
        ws.send(JSON.stringify(message));
      }

      function sendInput(cmd, down) {
        send({ v: 1, cmd, down });
      }

      function releaseInputs() {
        releaseControls.forEach(release => release());
        send({ release: true });
      }

      function stop() {
        clearTimeout(retry);
        clearInterval(heartbeat);
        retry = heartbeat = 0;
        releaseInputs();
        if (ws) {
          const previous = ws;
          ws = null;
          previous.close();
        }
        connLabel.textContent = '1P';
      }

      function connectWs() {
        if (!isLan || document.hidden || ws) return;
        clearTimeout(retry);
        connLabel.textContent = '重连中';
        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
        let socket;
        try {
          socket = new WebSocket(proto + '//' + location.host + '/ws');
        } catch (_) {
          retry = setTimeout(connectWs, 1500);
          return;
        }
        ws = socket;
        const ping = () => {
          if (performance.now() - lastPong > 5500) {
            socket.close();
            return;
          }
          lastPing = Date.now();
          send({ ping: lastPing });
        };
        socket.onopen = () => {
          if (ws !== socket) return;
          connLabel.textContent = '1P · 已连';
          lastPong = performance.now();
          ping();
          heartbeat = setInterval(ping, 1500);
        };
        socket.onmessage = (event) => {
          if (ws !== socket) return;
          try {
            if (JSON.parse(event.data).pong === lastPing) lastPong = performance.now();
          } catch (_) {}
        };
        socket.onclose = () => {
          if (ws !== socket) return;
          ws = null;
          clearInterval(heartbeat);
          releaseInputs();
          connLabel.textContent = '重连中';
          if (!document.hidden) retry = setTimeout(connectWs, 1500);
        };
      }

      function setMode(mode) {
        releaseInputs();
        segBtns.forEach(b => b.classList.toggle('active', b.dataset.mode === mode));
        Object.entries(decks).forEach(([k, el]) => el.classList.toggle('active', k === mode));
      }

      segBtns.forEach(b => b.addEventListener('click', () => {
        haptic(8);
        setMode(b.dataset.mode);
      }));

      vibBtn.addEventListener('click', () => {
        vibOn = !vibOn;
        vibBtn.classList.toggle('on', vibOn);
      });

      fullBtn.addEventListener('click', async () => {
        try {
          if (!document.fullscreenElement && document.documentElement.requestFullscreen) {
            await document.documentElement.requestFullscreen();
            if (screen.orientation && screen.orientation.lock) {
              await screen.orientation.lock('landscape').catch(() => {});
            }
          } else if (document.fullscreenElement && document.exitFullscreen) {
            await document.exitFullscreen();
          }
        } catch (_) {}
      });

      function bindThumbstick(socket) {
        if (!socket) return;
        const cap = socket.querySelector('.stick-cap');
        const arrowL = socket.querySelector('.stick-arrow.left');
        const arrowR = socket.querySelector('.stick-arrow.right');
        const arcL = socket.querySelector('.arc-l');
        const arcR = socket.querySelector('.arc-r');

        let pid = null;
        let dir = null;

        function move(clientX, clientY) {
          const rect = socket.getBoundingClientRect();
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const maxR = rect.width * 0.22;

          let dx = clientX - cx;
          let dy = (clientY - cy) * 0.42;
          const dist = Math.hypot(dx, dy);
          if (dist > maxR) {
            dx = (dx / dist) * maxR;
            dy = (dy / dist) * maxR;
          }

          cap.style.transform = `translate(${dx.toFixed(1)}px, ${dy.toFixed(1)}px)`;
          const normX = dx / maxR;
          const nextDir = normX < -0.18 ? 'left' : normX > 0.18 ? 'right' : null;
          cap.classList.toggle('engaged', Boolean(nextDir));

          if (nextDir !== dir) {
            if (dir === 'left') sendInput('steer_left', false);
            if (dir === 'right') sendInput('steer_right', false);
            dir = nextDir;
            if (dir === 'left') { sendInput('steer_left', true); haptic(10); }
            if (dir === 'right') { sendInput('steer_right', true); haptic(10); }
            arrowL.classList.toggle('lit', dir === 'left');
            arrowR.classList.toggle('lit', dir === 'right');
            arcL.classList.toggle('lit', dir === 'left');
            arcR.classList.toggle('lit', dir === 'right');
          }
        }

        function release() {
          if (dir === 'left') sendInput('steer_left', false);
          if (dir === 'right') sendInput('steer_right', false);
          dir = null;
          pid = null;
          cap.style.transform = 'translate(0px, 0px)';
          cap.classList.remove('engaged');
          arrowL.classList.remove('lit');
          arrowR.classList.remove('lit');
          arcL.classList.remove('lit');
          arcR.classList.remove('lit');
        }

        socket.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          if (pid !== null) return;
          socket.setPointerCapture(e.pointerId);
          pid = e.pointerId;
          move(e.clientX, e.clientY);
        });
        socket.addEventListener('pointermove', (e) => {
          if (e.pointerId === pid) move(e.clientX, e.clientY);
        });
        socket.addEventListener('pointerup', (e) => { if (e.pointerId === pid) release(); });
        socket.addEventListener('pointercancel', (e) => { if (e.pointerId === pid) release(); });
        socket.addEventListener('lostpointercapture', (e) => { if (e.pointerId === pid) release(); });
        releaseControls.push(() => { if (pid !== null) release(); });
      }

      bindThumbstick(document.getElementById('stick-kids'));
      bindThumbstick(document.getElementById('stick-pro'));

      document.querySelectorAll('[data-cmd]').forEach(btn => {
        const cmd = btn.dataset.cmd;
        const pts = new Set();
        btn.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          if (btn.setPointerCapture) { try { btn.setPointerCapture(e.pointerId); } catch (_) {} }
          const first = pts.size === 0;
          pts.add(e.pointerId);
          if (first) {
            btn.classList.add('pressed');
            haptic(cmd === 'fire' || cmd === 'dpad_ok' ? 14 : 9);
            sendInput(cmd, true);
          }
        });
        const end = (e) => {
          if (!pts.has(e.pointerId)) return;
          pts.delete(e.pointerId);
          if (pts.size === 0) {
            btn.classList.remove('pressed');
            sendInput(cmd, false);
          }
        };
        btn.addEventListener('pointerup', end);
        btn.addEventListener('pointercancel', end);
        btn.addEventListener('lostpointercapture', end);
        releaseControls.push(() => {
          if (pts.size === 0) return;
          pts.clear();
          btn.classList.remove('pressed');
          sendInput(cmd, false);
        });
      });

      window.addEventListener('blur', releaseInputs);
      window.addEventListener('pagehide', stop);
      window.addEventListener('pageshow', connectWs);
      document.addEventListener('visibilitychange', () => {
        if (document.hidden) stop();
        else connectWs();
      });
      connectWs();
    })();

