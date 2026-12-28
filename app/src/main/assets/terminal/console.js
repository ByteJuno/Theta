'use strict';

// Only the host can transfer this port. Terminal output is parsed as bytes,
// never interpreted as HTML, URLs, shell commands or clipboard requests.
window.addEventListener('message', function connect(event) {
  if (event.data !== 'terminal' || event.ports.length !== 1) return;
  window.removeEventListener('message', connect);
  const port = event.ports[0];
  const send = text => port.postMessage(text);
  const screen = document.getElementById('screen');
  const term = new Terminal({
    fontFamily: 'monospace', fontSize: 13, lineHeight: 1.14, scrollback: 3000,
    cursorBlink: true, cursorStyle: 'block', allowTransparency: false,
    theme: {background:'#10151e', foreground:'#e4eaf4', cursor:'#92beff',
      selectionBackground:'#3b5685', blue:'#7caaff', brightBlue:'#a1c5ff'},
    linkHandler: {activate() {}},
  });
  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(screen);
  term.parser.registerOscHandler(52, () => true);
  const area = term.textarea;
  area.setAttribute('autocorrect', 'off');
  area.setAttribute('autocapitalize', 'off');
  area.setAttribute('autocomplete', 'off');
  area.setAttribute('enterkeyhint', 'enter');
  area.spellcheck = false;
  let ctrl = false, alt = false;
  function input(data) {
    if ((ctrl || alt) && data.length === 1) {
      if (ctrl) {
        const key = data === ' ' ? 64 : data.toUpperCase().charCodeAt(0);
        if (key >= 64 && key <= 95) data = String.fromCharCode(key - 64);
        else if (data === '?') data = '\x7f';
      }
      if (alt) data = '\x1b' + data;
      ctrl = alt = false;
      send('clear');
    }
    send('i' + data);
  }
  term.onData(input);
  term.onBinary(data => send('b' + data));
  // Some Android IMEs emit only a beforeinput event for these editing keys.
  area.addEventListener('beforeinput', e => {
    if (e.isComposing) return;
    const key = {deleteContentBackward:'\x7f', deleteContentForward:'\x1b[3~',
      insertLineBreak:'\r', insertParagraph:'\r'}[e.inputType];
    if (key) { e.preventDefault(); term.input(key); }
  });
  function resize() {
    if (screen.clientWidth < 30 || screen.clientHeight < 20) return;
    fit.fit();
    send('r' + term.cols + ',' + term.rows);
  }
  new ResizeObserver(resize).observe(screen);
  const arrows = {up:'A', down:'B', right:'C', left:'D', home:'H', end:'F'};
  const keys = {esc:'\x1b', tab:'\t', interrupt:'\x03', enter:'\r',
    pgup:'\x1b[5~', pgdn:'\x1b[6~', del:'\x1b[3~', backspace:'\x7f'};
  function key(name) {
    if (arrows[name]) {
      const mod = (ctrl ? 4 : 0) + (alt ? 2 : 0);
      const prefix = mod ? '[1;' + (mod + 1) : term.modes.applicationCursorKeysMode ? 'O' : '[';
      ctrl = alt = false;
      send('clear');
      term.input('\x1b' + prefix + arrows[name]);
    } else if (keys[name]) term.input(keys[name]);
  }
  // Scroll ordinary history, or send cursor keys in full-screen programs.
  // Long-press and drag selects cells without relying on browser text selection.
  const grid = screen.querySelector('.xterm-screen');
  let start, lastY, selection, timer;
  function cell(t) {
    const rect = grid.getBoundingClientRect();
    const col = Math.floor((t.clientX - rect.left) * term.cols / rect.width);
    const row = Math.floor((t.clientY - rect.top) * term.rows / rect.height);
    return Math.min(term.cols - 1, Math.max(0, col)) + term.cols *
      (term.buffer.active.viewportY + Math.min(term.rows - 1, Math.max(0, row)));
  }
  screen.addEventListener('touchstart', e => {
    clearTimeout(timer);
    start = e.touches[0]; lastY = start.clientY; selection = false;
    const index = cell(start);
    timer = setTimeout(() => { selection = true; term.select(index % term.cols, Math.floor(index / term.cols), 1); }, 450);
  }, {passive:true});
  screen.addEventListener('touchmove', e => {
    const t = e.touches[0];
    if (!start) return;
    if (Math.abs(t.clientY - start.clientY) + Math.abs(t.clientX - start.clientX) > 6) clearTimeout(timer);
    if (selection) {
      const a = cell(start), b = cell(t), first = Math.min(a, b);
      term.select(first % term.cols, Math.floor(first / term.cols), Math.abs(a - b) + 1);
    } else {
      const height = grid.clientHeight / term.rows;
      const lines = Math.trunc((lastY - t.clientY) / height);
      if (lines) {
        lastY -= lines * height;
        if (term.buffer.active.type === 'alternate') {
          for (let i = 0; i < Math.min(12, Math.abs(lines)); i++) key(lines > 0 ? 'down' : 'up');
        } else term.scrollLines(lines);
      }
    }
    e.preventDefault(); e.stopPropagation();
  }, {passive:false, capture:true});
  for (const kind of ['touchend','touchcancel']) screen.addEventListener(kind, e => {
    clearTimeout(timer);
    if (selection) e.preventDefault();
    else if (kind === 'touchend' && start && Math.abs(e.changedTouches[0].clientY - start.clientY) < 6) term.focus();
    start = null;
  }, {passive:false});
  function copy() {
    if (term.hasSelection()) return send('c' + term.getSelection());
    const buffer = term.buffer.active;
    const lines = [];
    for (let i = 0; i < buffer.length; i++) {
      const line = buffer.getLine(i);
      if (!line.isWrapped && i) lines.push('\n');
      lines.push(line.translateToString(true));
    }
    send('c' + lines.join('').trimEnd().slice(-262144));
  }
  port.onmessage = ({data}) => {
    switch (data[0]) {
      case 'o': case 'x': {
        if (data[0] === 'x') term.reset();
        const chunk = Uint8Array.from(atob(data.slice(1)), ch => ch.charCodeAt(0));
        term.write(chunk, () => send('ack'));
        break;
      }
      case 'k': key(data.slice(1)); break;
      case 't': term.input(data.slice(1)); break;
      case 'm': ctrl = data[1] === '1'; alt = data[2] === '1'; break;
      case 'p': term.paste(data.slice(1)); break;
      case 'f': term.focus(); break;
      case 'c': copy(); break;
      case 'r': resize(); break;
      case 'z': term.options.fontSize = Math.min(24, Math.max(9, term.options.fontSize + Number(data.slice(1)))); resize(); break;
    }
  };
  resize();
  send('ready');
});
