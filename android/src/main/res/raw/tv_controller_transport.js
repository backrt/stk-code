(function () {
      document.title = '萌宠卡丁车 · 手机手柄';
      const segBtns = document.querySelectorAll('.seg-btn');
      const decks = {
        kids: document.getElementById('deck-kids'),
        pro: document.getElementById('deck-pro'),
        menu: document.getElementById('deck-menu'),
      };
      const connLabel = document.getElementById('conn-label');
      const vibBtn = document.getElementById('btn-vib');
      const fullBtn = document.getElementById('btn-full');
      const stage = document.getElementById('pad-stage');
      const orientationBtn = document.getElementById('btn-orientation');
      const orientationLabel = document.getElementById('orientation-label');

      let vibOn = true;
      let ws = null;
      let retry = 0;
      let heartbeat = 0;
      let lastPong = 0;
      let lastPing = 0;
      let gameMode = null;
      let activeDeck = 'kids';
      let drivingDeck = 'kids';
      let orientationPreference = 'auto';
      let layout = null;
      let physicalLandscape = null;
      let cssRotated = false;
      try {
        if (localStorage.getItem('stk-driving-deck') === 'pro') drivingDeck = 'pro';
      } catch (_) {}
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
        if (gameMode !== null) send({ v: 1, cmd, down });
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
        gameMode = null;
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
            const message = JSON.parse(event.data);
            if (message.pong === lastPing) lastPong = performance.now();
            if (message.type === 'state' && (message.mode === 'menu' || message.mode === 'race') &&
                message.mode !== gameMode) {
              releaseInputs();
              gameMode = message.mode;
              setMode(gameMode === 'menu' ? 'menu' : drivingDeck);
            }
          } catch (_) {}
        };
        socket.onclose = () => {
          if (ws !== socket) return;
          ws = null;
          clearInterval(heartbeat);
          releaseInputs();
          gameMode = null;
          connLabel.textContent = '重连中';
          if (!document.hidden) retry = setTimeout(connectWs, 1500);
        };
      }

      function setMode(mode) {
        activeDeck = mode;
        segBtns.forEach(b => b.classList.toggle('active', b.dataset.mode === mode));
        Object.entries(decks).forEach(([k, el]) => el.classList.toggle('active', k === mode));
      }

      segBtns.forEach(b => b.addEventListener('click', () => {
        haptic(8);
        const deck = b.dataset.mode;
        if (deck !== 'menu') {
          drivingDeck = deck;
          try { localStorage.setItem('stk-driving-deck', deck); } catch (_) {}
        }
        if (deck !== activeDeck) {
          releaseInputs();
          setMode(deck);
        }
      }));

      vibBtn.addEventListener('click', () => {
        vibOn = !vibOn;
        vibBtn.classList.toggle('on', vibOn);
      });

      function updateOrientation(releaseOnChange = true) {
        const isPhysicallyLandscape = window.innerWidth > window.innerHeight;
        const nextLayout = orientationPreference === 'auto' ?
          (isPhysicallyLandscape ? 'landscape' : 'portrait') : orientationPreference;
        if (layout === nextLayout && physicalLandscape === isPhysicallyLandscape) return;
        if (layout !== null && releaseOnChange) releaseInputs();

        layout = nextLayout;
        physicalLandscape = isPhysicallyLandscape;
        cssRotated = layout === 'landscape' && !physicalLandscape;
        stage.dataset.layout = layout;
        stage.classList.toggle('rotated', cssRotated);
        const label = layout === 'landscape' ? '竖屏' : '横屏';
        orientationLabel.textContent = label;
        orientationBtn.setAttribute('aria-label', '切换到' + label);
      }

      orientationBtn.addEventListener('click', () => {
        releaseInputs();
        orientationPreference = layout === 'landscape' ? 'portrait' : 'landscape';
        const orientation = window.screen && window.screen.orientation;
        try {
          if (orientationPreference === 'landscape' && orientation && orientation.lock) {
            Promise.resolve(orientation.lock('landscape')).then(() => {
              if (orientationPreference === 'portrait' && orientation.unlock) orientation.unlock();
            }).catch(() => {});
          } else if (orientationPreference === 'portrait' && orientation && orientation.unlock) {
            orientation.unlock();
          }
        } catch (_) {}
        // Native locking may fail or leave the viewport in portrait. Apply the CSS layout immediately.
        updateOrientation(false);
      });
      window.addEventListener('resize', () => updateOrientation());
      window.addEventListener('orientationchange', () => updateOrientation());
      updateOrientation();

      fullBtn.addEventListener('click', async () => {
        releaseInputs();
        try {
          if (!document.fullscreenElement && document.documentElement.requestFullscreen) {
            await document.documentElement.requestFullscreen();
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
        let command = null;
        let repeat = 0;

        function repeatDirection() {
          if (!command || gameMode !== 'menu') return;
          sendInput(command, false);
          sendInput(command, true);
          repeat = setTimeout(repeatDirection, 145);
        }

        function move(clientX, clientY) {
          const rect = socket.getBoundingClientRect();
          const cx = rect.left + rect.width / 2;
          const cy = rect.top + rect.height / 2;
          const maxR = rect.width * 0.22;

          const screenDx = clientX - cx;
          const screenDy = clientY - cy;
          let dx = cssRotated ? screenDy : screenDx;
          const rawY = cssRotated ? -screenDx : screenDy;
          let dy = rawY * 0.42;
          const absX = Math.abs(dx), absY = Math.abs(rawY);
          const mode = gameMode || (activeDeck === 'menu' ? 'menu' : 'race');
          let nextDir = null;
          if (mode === 'menu') {
            // A wider entry threshold and a smaller release threshold prevent jitter.
            if (Math.max(absX, absY) >= maxR * (dir ? 0.23 : 0.36)) {
              if (absY > absX * 1.18) nextDir = rawY < 0 ? 'up' : 'down';
              else if (absX > absY * 1.18) nextDir = dx < 0 ? 'left' : 'right';
              else nextDir = (dir === 'left' || dir === 'right' || (!dir && absX >= absY)) ?
                (dx < 0 ? 'left' : 'right') :
                (rawY < 0 ? 'up' : 'down');
            }
            dy = rawY;
          } else {
            if (rawY > maxR * 0.7 && rawY > absX * 1.5) nextDir = 'down';
            else if (absX > maxR * 0.18) nextDir = dx < 0 ? 'left' : 'right';
          }
          const dist = Math.hypot(dx, dy);
          if (dist > maxR) {
            dx = (dx / dist) * maxR;
            dy = (dy / dist) * maxR;
          }

          cap.style.transform = `translate(${dx.toFixed(1)}px, ${dy.toFixed(1)}px)`;
          cap.classList.toggle('engaged', Boolean(nextDir));

          if (nextDir !== dir) {
            clearTimeout(repeat);
            if (command) sendInput(command, false);
            dir = nextDir;
            command = !dir ? null : mode === 'menu' ? 'dpad_' + dir :
              dir === 'down' ? 'look_back' : dir === 'left' ? 'steer_left' : 'steer_right';
            if (command) {
              sendInput(command, true);
              haptic(10);
              if (gameMode === 'menu') repeat = setTimeout(repeatDirection, 380);
            }
            arrowL.classList.toggle('lit', dir === 'left');
            arrowR.classList.toggle('lit', dir === 'right');
            arcL.classList.toggle('lit', dir === 'left');
            arcR.classList.toggle('lit', dir === 'right');
          }
        }

        function release() {
          clearTimeout(repeat);
          if (command) sendInput(command, false);
          command = null;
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
        let sentCmd = null;
        const pts = new Set();
        btn.addEventListener('pointerdown', (e) => {
          e.preventDefault();
          if (btn.setPointerCapture) { try { btn.setPointerCapture(e.pointerId); } catch (_) {} }
          const first = pts.size === 0;
          pts.add(e.pointerId);
          if (first) {
            btn.classList.add('pressed');
            haptic(cmd === 'fire' || cmd === 'dpad_ok' ? 14 : 9);
            sentCmd = gameMode === 'menu' && cmd === 'fire' ? 'dpad_ok' : cmd;
            sendInput(sentCmd, true);
          }
        });
        const end = (e) => {
          if (!pts.has(e.pointerId)) return;
          pts.delete(e.pointerId);
          if (pts.size === 0) {
            btn.classList.remove('pressed');
            sendInput(sentCmd, false);
            sentCmd = null;
          }
        };
        btn.addEventListener('pointerup', end);
        btn.addEventListener('pointercancel', end);
        btn.addEventListener('lostpointercapture', end);
        releaseControls.push(() => {
          if (pts.size === 0) return;
          pts.clear();
          btn.classList.remove('pressed');
          sendInput(sentCmd, false);
          sentCmd = null;
        });
      });

      window.addEventListener('blur', releaseInputs);
      window.addEventListener('pagehide', stop);
      window.addEventListener('pageshow', () => {
        updateOrientation();
        connectWs();
      });
      document.addEventListener('visibilitychange', () => {
        if (document.hidden) stop();
        else connectWs();
      });
      connectWs();
    })();

