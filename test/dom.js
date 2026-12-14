/*
 * A deliberately small DOM + bridge stub, enough to execute assets/automation.js
 * in Node (see automation.test.js). It supports the subset of the DOM the engine uses: querySelector(All)
 * with tag/id/class/attribute/descendant selectors, text, visibility, clicks,
 * closest() and a fake bridge that records calls.
 */
const fs = require('fs');
const path = require('path');

const SRC = path.join(__dirname, '..', 'assets', 'automation.js');

// ---------------------------------------------------------------- selectors
function parseCompound(str) {
  const out = { tag: null, id: null, classes: [], attrs: [] };
  const m = str.match(/^([a-zA-Z][\w-]*|\*)/);
  if (m) {
    out.tag = m[1] === '*' ? '*' : m[1].toUpperCase();
    str = str.slice(m[1].length);
  }
  const re = /#([\w-]+)|\.([\w-]+)|\[([^\]]+)\]/g;
  let x;
  while ((x = re.exec(str))) {
    if (x[1]) out.id = x[1];
    else if (x[2]) out.classes.push(x[2]);
    else {
      const body = x[3];
      const am = body.match(/^([\w-]+)\s*(?:(\*=|\^=|\$=|~=|\|=|=)\s*(.*))?$/);
      if (!am) throw new Error('bad attribute selector: ' + body);
      let value = am[3];
      if (value != null && /^["'].*["']$/.test(value)) value = value.slice(1, -1);
      out.attrs.push({ name: am[1], op: am[2] || null, value });
    }
  }
  return out;
}

function parseSelector(sel) {
  return sel.split(',').map((s) => s.trim()).filter(Boolean)
    .map((group) => group.split(/\s+/).map(parseCompound));
}

function matchesCompound(el, comp) {
  if (comp.tag && comp.tag !== '*' && el.tagName !== comp.tag) return false;
  if (comp.id && el.getAttribute('id') !== comp.id) return false;
  for (const c of comp.classes) {
    if (!(el.className || '').split(/\s+/).includes(c)) return false;
  }
  for (const a of comp.attrs) {
    const v = el.getAttribute(a.name);
    if (v == null) return false;
    if (!a.op) continue;
    switch (a.op) {
      case '=': if (v !== a.value) return false; break;
      case '*=': if (!v.includes(a.value)) return false; break;
      case '^=': if (!v.startsWith(a.value)) return false; break;
      case '$=': if (!v.endsWith(a.value)) return false; break;
      case '~=': if (!v.split(/\s+/).includes(a.value)) return false; break;
      case '|=': if (v !== a.value && !v.startsWith(a.value + '-')) return false; break;
      default: return false;
    }
  }
  return true;
}

function matchesGroup(el, group) {
  if (!matchesCompound(el, group[group.length - 1])) return false;
  let i = group.length - 2;
  let node = el.parentElement;
  while (i >= 0 && node) {
    if (matchesCompound(node, group[i])) i--;
    node = node.parentElement;
  }
  return i < 0;
}

function matches(el, sel) {
  return parseSelector(sel).some((group) => matchesGroup(el, group));
}

// ---------------------------------------------------------------- elements
class El {
  constructor(tag, opts = {}) {
    this.tagName = String(tag).toUpperCase();
    this.attrs = Object.assign({}, opts.attrs);
    this.text = opts.text || '';
    this.children = [];
    this.parentElement = null;
    this.style = Object.assign({}, opts.style);
    this.onClick = opts.onClick || null;
    this.checked = !!opts.checked;
    this.value = opts.value || '';
    this.isConnected = true;
    (opts.children || []).forEach((c) => this.append(c));
  }

  get id() { return this.attrs.id || ''; }
  get className() { return this.attrs.class || ''; }
  get href() { return this.attrs.href || ''; }
  get alt() { return this.attrs.alt || ''; }
  get disabled() { return Object.prototype.hasOwnProperty.call(this.attrs, 'disabled'); }
  get hidden() { return this.attrs.hidden != null; }

  get innerText() { return this._text(); }
  get textContent() { return this._text(); }

  _text() {
    const parts = [];
    (function walk(n) {
      if (n.text) parts.push(n.text);
      n.children.forEach(walk);
    })(this);
    return parts.join(' ');
  }

  append() {
    const added = [];
    for (const child of arguments) {
      child.parentElement = this;
      this.children.push(child);
      added.push(child);
    }
    return added[0];
  }

  removeChild(child) {
    const i = this.children.indexOf(child);
    if (i >= 0) this.children.splice(i, 1);
    child.parentElement = null;
    child.isConnected = false;
  }

  getAttribute(name) {
    if (name === 'class') return this.className || null;
    if (name === 'id') return this.id || null;
    return Object.prototype.hasOwnProperty.call(this.attrs, name) ? String(this.attrs[name]) : null;
  }

  setAttribute(name, value) { this.attrs[name] = String(value); }
  hasAttribute(name) { return this.getAttribute(name) != null; }
  removeAttribute(name) { delete this.attrs[name]; }

  matches(sel) { return matches(this, sel); }

  closest(sel) {
    let node = this;
    while (node) {
      if (matches(node, sel)) return node;
      node = node.parentElement;
    }
    return null;
  }

  all() {
    const out = [];
    (function walk(n) {
      n.children.forEach((c) => { out.push(c); walk(c); });
    })(this);
    return out;
  }

  querySelectorAll(sel) { return this.all().filter((el) => matches(el, sel)); }
  querySelector(sel) { return this.querySelectorAll(sel)[0] || null; }

  getBoundingClientRect() {
    if (this.style.display === 'none' || this.hidden) {
      return { width: 0, height: 0, top: 0, left: 0, bottom: 0, right: 0 };
    }
    return { width: 120, height: 24, top: 0, left: 0, bottom: 24, right: 120 };
  }

  scrollIntoView() {}

  click() {
    this.clicks = (this.clicks || 0) + 1;
    if (this.onClick) {
      this.onClick(this);
      return;
    }
    if (this.tagName === 'INPUT' && (this.attrs.type === 'checkbox')) {
      this.checked = !this.checked;
    }
  }
}

// ---------------------------------------------------------------- document
function makeDocument(body) {
  const documentElement = new El('html', { style: { scrollHeight: 1200 } });
  documentElement.scrollHeight = 1200;
  const doc = {
    body,
    documentElement,
    querySelector: (sel) => body.querySelector(sel),
    querySelectorAll: (sel) => body.querySelectorAll(sel),
  };
  body.parentElement = documentElement; // body is not matched as its own descendant
  return doc;
}

// ---------------------------------------------------------------- harness
function createEnv(opts = {}) {
  const calls = [];
  const bridge = new Proxy({}, {
    get(_, name) {
      return (...args) => calls.push([name].concat(args));
    },
  });

  const body = new El('body');
  const doc = makeDocument(body);

  const win = {
    innerWidth: 412,
    innerHeight: 900,
    scrollTo() {},
    getComputedStyle(el) {
      return {
        visibility: el.style.visibility || 'visible',
        display: el.style.display || 'block',
        opacity: el.style.opacity || '1',
      };
    },
  };

  global.window = win;
  win.window = win;
  win.FGCBridge = bridge;
  global.document = doc;
  global.FGCBridge = bridge;
  global.getComputedStyle = win.getComputedStyle;
  global.location = { href: 'https://store.epicgames.com/en-US/free-games', hostname: 'store.epicgames.com' };
  global.fetch = opts.fetch || (async () => ({ ok: true, status: 200, text: async () => '{}' }));
  global.Date = Date;

  // Speed up the polling loops: every timeout is scaled down.
  const realSetTimeout = setTimeout;
  const scale = opts.scale || 25;
  global.setTimeout = (fn, ms, ...rest) => realSetTimeout(fn, Math.max(1, Math.round((ms || 0) / scale)), ...rest);

  new Function(fs.readFileSync(SRC, 'utf8'))();

  win.__FGC_TOKEN = 'tok';

  return {
    calls,
    body,
    doc,
    win,
    setBodyText(t) { body.children.slice().forEach((c) => body.removeChild(c)); body.text = t; },
    setUrl(url) {
      global.location.href = url;
      win.location = global.location;
    },
    setFetch(fn) { global.fetch = fn; },
    take() { return calls.splice(0, calls.length); },
  };
}

function h(tag, attrs, children, text, extra) {
  return new El(tag, Object.assign({ attrs, children, text }, extra || {}));
}

module.exports = { createEnv, h, El };
