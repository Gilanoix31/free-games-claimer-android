/*
 * Free Games Claimer for Android — in-page automation engine.
 *
 * This is a WebView port of the Playwright flows in vogler/free-games-claimer:
 *   epic-games.js, prime-gaming.js, gog.js
 *
 * Playwright's auto-waiting is replaced with polling helpers. Page navigation is
 * driven from Java (see FGCBridge.gotoUrl), so every flow is a small state machine:
 * Java loads a page, injects this file, then calls FGC.begin(store, phase, payload).
 *
 * The website is untrusted input: this script never passes page content as code.
 */
(function () {
  'use strict';

  if (window.__FGC_LOADED__) return;
  window.__FGC_LOADED__ = true;

  var B = window.FGCBridge || {};
  var busy = false;
  var lastPhase = null;
  var lastPayload = {};

  // ---------------------------------------------------------------- utilities

  function bridge(name) {
    var args = Array.prototype.slice.call(arguments, 1);
    try {
      if (B && typeof B[name] === 'function') {
        B[name].apply(B, [window.__FGC_TOKEN || ''].concat(args));
      }
    } catch (e) { /* bridge is gone after navigation */ }
  }

  function log(msg) { bridge('log', 'info', String(msg)); }
  function warn(msg) { bridge('log', 'warn', String(msg)); }
  function error(msg) { bridge('log', 'error', String(msg)); }

  function sleep(ms) {
    return new Promise(function (resolve) { setTimeout(resolve, ms); });
  }

  function norm(s) {
    return String(s == null ? '' : s).replace(/\s+/g, ' ').trim();
  }

  function text(el) {
    if (!el) return '';
    return norm(el.innerText || el.textContent || '');
  }

  function q(sel, root) { return (root || document).querySelector(sel); }
  function qa(sel, root) {
    return Array.prototype.slice.call((root || document).querySelectorAll(sel));
  }

  function visible(el) {
    if (!el) return false;
    try {
      var r = el.getBoundingClientRect();
      if (r.width < 2 || r.height < 2) return false;
      var st = window.getComputedStyle(el);
      if (st.visibility === 'hidden' || st.display === 'none' || Number(st.opacity) === 0) return false;
      return true;
    } catch (e) { return false; }
  }

  function clickable(root) {
    return qa('button, a, [role="button"], input[type="submit"], input[type="button"]', root);
  }

  function byText(re, root) {
    return clickable(root).filter(function (el) {
      return visible(el) && re.test(text(el));
    });
  }

  function clickEl(el) {
    if (!el) return false;
    try {
      el.scrollIntoView({ block: 'center', inline: 'center' });
      if (typeof el.click === 'function') {
        el.click();
      } else {
        el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, view: window }));
      }
      return true;
    } catch (e) {
      return false;
    }
  }

  function disabled(el) {
    if (!el) return true;
    return !!(el.disabled || el.getAttribute('aria-disabled') === 'true' ||
      /(^|\s)(disabled|is-disabled|payment-loading--loading)(\s|$)/i.test(el.className || ''));
  }

  async function waitFor(fn, timeout, interval) {
    var deadline = Date.now() + (timeout || 20000);
    var step = interval || 400;
    while (Date.now() < deadline) {
      try {
        var v = await fn();
        if (v) return v;
      } catch (e) { /* keep polling */ }
      await sleep(step);
    }
    return null;
  }

  function bodyText() {
    return document.body ? norm(document.body.innerText) : '';
  }

  function bodyHas(re) { return re.test(bodyText()); }

  function done(obj, games) {
    obj = obj || {};
    if (games) obj.games = games;
    bridge('done', JSON.stringify(obj));
  }

  function doneOffer(obj) {
    bridge('doneOffer', JSON.stringify(obj || {}));
  }

  function needLogin(msg) {
    bridge('needLogin', String(msg || 'Please sign in to continue.'));
  }

  function progress(msg) { bridge('progress', String(msg || '')); }

  function host() { return (location.hostname || '').toLowerCase(); }

  function safeJson(s, fallback) {
    try { return JSON.parse(s); } catch (e) { return fallback; }
  }

  function codeFrom(root) {
    var inputs = qa('input', root);
    for (var i = 0; i < inputs.length; i++) {
      var v = norm(inputs[i].value);
      if (v && /^[A-Z0-9][A-Z0-9-]{5,}$/.test(v) && !/\s/.test(v)) return v;
    }
    var source = root ? text(root) : bodyText();
    var m = source.match(/\b([A-Z0-9]{4,8}-[A-Z0-9]{3,8}(?:-[A-Z0-9]{3,8}){0,3})\b/);
    return m ? m[1] : '';
  }

  function markAll(games, status) {
    return (games || []).map(function (g) {
      return { title: g.title || '', url: g.url || '', status: status, code: g.code || '' };
    });
  }

  function summary(results, label) {
    var claimed = results.filter(function (r) { return r.status === 'claimed'; }).length;
    var failed = results.filter(function (r) { return r.status === 'failed'; }).length;
    var manual = results.filter(function (r) { return r.status === 'manual'; }).length;
    var existed = results.filter(function (r) { return r.status === 'existed'; }).length;
    var bits = [];
    if (claimed) bits.push(claimed + ' claimed');
    if (existed) bits.push(existed + ' already owned');
    if (manual) bits.push(manual + ' need attention');
    if (failed) bits.push(failed + ' failed');
    return label + ': ' + (bits.join(', ') || 'nothing to claim') + '.';
  }

  // ------------------------------------------------------------------- EPIC

  var epic = {
    start: async function () {
      progress('Checking your Epic Games session\u2026');

      var nav = await waitFor(function () { return q('egs-navigation'); }, 9000, 500);
      var loggedIn = false;
      var user = '';

      if (nav) {
        await waitFor(function () {
          return nav.getAttribute('isloggedin') !== null;
        }, 4000, 400);
        loggedIn = nav.getAttribute('isloggedin') === 'true';
        user = norm(nav.getAttribute('displayname') || '');
        if (user === 'null') user = '';
      }

      if (!loggedIn && !nav) {
        // Fallback signals when the custom navigation element did not boot.
        var account = q('a[href*="/id/account"], [data-testid="user-menu"], [data-testid="user-avatar"]');
        if (account && visible(account)) {
          loggedIn = true;
          user = text(account);
        }
      }

      if (!loggedIn) {
        bridge('state', JSON.stringify({ login: false }));
        needLogin('Sign in to Epic Games. After you are signed in, tap Continue.');
        return;
      }

      bridge('state', JSON.stringify({ login: true, user: user }));
      log('Signed in to Epic' + (user ? ' as ' + user : '') + '.');
      progress('Looking up this week\u2019s free games\u2026');
      bridge('epicOffers');
    },

    /**
     * Checkout runs on https://store.epicgames.com/purchase?... , which is the
     * same order UI the store embeds in #webPurchaseContainer. If the page turns
     * out to be a wrapper with a cross-origin iframe, we ask Java to load the
     * iframe's own URL as the top-level document (see payload.iframeHop).
     */
    checkout: async function (payload) {
      var games = (payload && payload.games) || [];
      var hopped = !!(payload && payload.iframeHop);
      progress('Completing the Epic checkout\u2026');
      log('Opening checkout for ' + games.length + ' game(s).');

      var deadline = Date.now() + 170000;
      var lastNote = '';
      var clickedOrder = false;
      var clickedAt = 0;

      while (Date.now() < deadline) {
        var pageText = bodyText();

        if (/thanks for your order/i.test(pageText)) {
          done({ status: 'claimed', message: 'Epic order completed \u2014 game(s) added to your library.' }, games);
          return;
        }

        if (/unavailable in your region|not available in your region/i.test(pageText)) {
          done({ status: 'failed', message: 'Epic says this product is unavailable in your region.' }, markAll(games, 'failed'));
          return;
        }

        if (q('#email') && q('input[type="password"]') && /sign in|log in|e-?mail/i.test(pageText)) {
          bridge('state', JSON.stringify({ login: false }));
          needLogin('Your Epic session expired. Sign in again, then tap Continue.');
          return;
        }

        if (/failed to challenge captcha/i.test(pageText)) {
          done({ status: 'failed', message: 'Epic could not verify the captcha. Try again later or from another network.' }, markAll(games, 'failed'));
          return;
        }

        if (/already (owned|in your library)|you already own/i.test(pageText) && !/place order/i.test(pageText)) {
          done({ status: 'existed', message: 'Epic says these games are already in your library.' }, markAll(games, 'existed'));
          return;
        }

        // A game that is already owned may land on its product page, whose CTA
        // reads "In Library" instead of showing an order form.
        var inLibrary = byText(/^(in library|in your library|owned)$/i)[0];
        if (inLibrary && !byText(/place order/i)[0]) {
          done({ status: 'existed', message: 'This game is already in your Epic library.' }, markAll(games, 'existed'));
          return;
        }

        // hCaptcha renders in an iframe; nothing can be solved from script.
        var captcha = q('iframe[src*="hcaptcha"], #h_captcha_challenge_checkout_free_prod iframe, iframe[title*="captcha" i]');
        if (captcha && visible(captcha)) {
          if (lastNote !== 'captcha') {
            lastNote = 'captcha';
            warn('Captcha detected. Solve it on the page; the claim continues automatically.');
            needLogin('Epic is asking for a captcha. Solve it in the page, then wait \u2014 no need to tap Continue.');
          }
          await sleep(1500);
          continue;
        }

        // Wrapper page instead of the order UI: hop out of the iframe once.
        if (!hopped) {
          var frame = q('#webPurchaseContainer iframe');
          if (frame) {
            var src = norm(frame.getAttribute('src') || '');
            if (/^https?:\/\//i.test(src) && src !== location.href) {
              log('Following the purchase iframe to its own page\u2026');
              bridge('epicIframe', src);
              return;
            }
          }
        }

        // End User License Agreement (usually only the first time).
        var agreeBox = q('input#agree[type="checkbox"]');
        if (agreeBox && !agreeBox.checked) {
          try { agreeBox.click(); } catch (e) { /* ignore */ }
          log('Accepted the Epic end-user license agreement.');
        }

        var accept = byText(/^i (accept|agree)$/i).filter(function (b) { return !disabled(b); })[0];
        if (accept) {
          clickEl(accept);
          log('Accepted the checkout terms.');
          await sleep(1200);
          continue;
        }

        var buyNow = byText(/^yes, buy now$/i)[0];
        if (buyNow) {
          clickEl(buyNow);
          log('Confirmed the edition ownership prompt.');
          await sleep(1000);
          continue;
        }

        var cont = byText(/^continue$/i).filter(function (b) { return !disabled(b); })[0];
        if (cont) {
          clickEl(cont);
          log('Continued past a checkout prompt.');
          await sleep(1200);
          continue;
        }

        var place = byText(/place order/i).filter(function (b) { return !disabled(b); })[0];
        if (place) {
          // Re-click every few seconds in case the first click was swallowed.
          if (!clickedOrder || Date.now() - clickedAt > 6000) {
            if (!clickedOrder) progress('Placing the order\u2026');
            clickedOrder = true;
            clickedAt = Date.now();
            clickEl(place);
            log('Clicked Place Order.');
          }
          await sleep(1800);
          continue;
        }

        if (clickedOrder && /something went wrong|try again/i.test(pageText)) {
          var alert = q('[role="alert"], .payment__errors, .error-message');
          if (alert && text(alert)) {
            done({ status: 'failed', message: 'Epic checkout error: ' + text(alert) }, markAll(games, 'failed'));
            return;
          }
        }

        await sleep(900);
      }

      var excerpt = bodyText().slice(0, 260);
      done({
        status: 'manual',
        message: 'Epic checkout did not finish automatically. Finish it on the page.'
          + (excerpt ? ' The page says: ' + excerpt : '')
      }, markAll(games, 'manual'));
    },

    // NOTE: there is no page-scraping fallback. A title scraped from the
    // free-games page cannot be turned into a checkout URL without its
    // namespace and offer id, so an API failure is reported instead of guessing.
  };

  // ------------------------------------------------------------------ PRIME

  var prime = {
    start: async function () {
      progress('Checking your Amazon session\u2026');
      await sleep(2200);

      var signIn = byText(/^(sign in|sign in to your account)$/i).filter(function (el) {
        return !/sign out/i.test(text(el));
      });
      var userMenu = q('[data-a-target="amazon-user-dropdown"]')
        || q('[data-a-target="user-dropdown-first-name-text"]');
      var navLine = q('#nav-link-accountList-nav-line-1');
      var navText = text(navLine);

      var signedIn = (userMenu && visible(userMenu)) ||
        (navText && navText.length > 0 && !/sign in/i.test(navText));

      if (!signedIn && !signIn.length) {
        var accountLink = q('a[href*="/ap/signin"], #nav-link-accountList');
        if (accountLink && visible(accountLink)) signIn = [accountLink];
      }

      var user = '';
      var userEl = q('[data-a-target="user-dropdown-first-name-text"]');
      if (userEl) user = text(userEl);
      if (!user && navText && !/sign in/i.test(navText)) {
        user = navText.replace(/^hello,?\s*/i, '').replace(/\.$/, '');
      }

      if (!signedIn && signIn.length) {
        clickEl(signIn[0]);
        bridge('state', JSON.stringify({ login: false }));
        needLogin('Sign in with your Amazon account, then tap Continue.');
        return;
      }

      if (!signedIn && !userMenu) {
        // No clear marker: give the page a moment, then look for cards.
        await sleep(3000);
        userMenu = q('[data-a-target="amazon-user-dropdown"]');
        signedIn = !!userMenu;
        if (!signedIn && /sign in/i.test(bodyText().slice(0, 1200))) {
          bridge('state', JSON.stringify({ login: false }));
          needLogin('Sign in with your Amazon account, then tap Continue.');
          return;
        }
      }

      if (userMenu && !user) user = 'Amazon user';
      bridge('state', JSON.stringify({ login: true, user: user }));
      log('Signed in to Amazon' + (user ? ' as ' + user : '') + '.');

      var body = bodyText();
      if (/try prime|prime is not available/i.test(body) && !/prime member/i.test(body)) {
        warn('This Amazon account does not look like an active Prime member.');
      }

      progress('Loading Prime Gaming free games\u2026');

      // Switch to the games filter when the page exposes one.
      var gamesTab = q('button[data-type="Game"], [data-type="Game"][role="button"]');
      if (!gamesTab) {
        gamesTab = byText(/^(games|claim games)$/i).filter(function (b) {
          return unlessTag(b, ['BUTTON', 'A']) || b.getAttribute('role') === 'button';
        })[0];
      }
      if (gamesTab) {
        clickEl(gamesTab);
        await sleep(2500);
      }

      // Lazy-loaded grid: scroll until the page height stops changing.
      var lastHeight = 0;
      var stable = 0;
      for (var i = 0; i < 24 && stable < 3; i++) {
        window.scrollTo(0, document.documentElement.scrollHeight);
        await sleep(1100);
        var h = document.documentElement.scrollHeight;
        stable = (h === lastHeight) ? stable + 1 : 0;
        lastHeight = h;
      }
      window.scrollTo(0, 0);
      await sleep(600);

      var cards = primeCards();
      log('Found ' + cards.length + ' claimable game card(s) on Prime Gaming.');

      if (!cards.length) {
        done({
          status: 'no-games',
          message: 'No unclaimed Prime Gaming free games were found. (An active Prime membership is required.)'
        }, []);
        return;
      }

      var results = [];
      var external = [];
      for (var c = 0; c < cards.length; c++) {
        var card = cards[c];
        if (!card.button) {
          if (card.external) external.push({ title: card.title, url: card.url });
          continue;
        }
        var outcome = await claimPrimeCard(card);
        results.push({
          title: card.title,
          url: card.url,
          status: outcome.ok ? 'claimed' : 'failed',
          code: outcome.code || ''
        });
        if (outcome.ok) log('Claimed: ' + card.title);
        else warn('Could not confirm: ' + card.title);
        await sleep(900);
      }

      progress('Finishing Prime Gaming run\u2026');
      if (external.length) {
        bridge('primeNext', JSON.stringify({ games: results, external: external }));
      } else {
        done({
          status: results.some(function (r) { return r.status === 'claimed'; }) ? 'claimed' : 'no-games',
          message: summary(results, 'Prime Gaming')
        }, results);
      }
    },

    offer: async function (payload) {
      var offer = (payload && payload.offer) || {};
      progress('Claiming ' + (offer.title || 'Prime Gaming offer') + '\u2026');
      await sleep(1800);

      var page = bodyText();
      if (/link (game |your )?account|link account/i.test(page) && !/unlink/i.test(page)) {
        doneOffer({
          title: offer.title || '', url: offer.url || location.href, status: 'manual',
          message: 'Account linking is required for this offer.', code: ''
        });
        return;
      }

      var clicked = false;
      var code = '';
      var deadline = Date.now() + 20000;

      while (Date.now() < deadline) {
        var pageNow = bodyText();

        var dialog = q('[role="dialog"]');
        if (dialog && visible(dialog)) {
          var confirm = byText(/^(claim|claim now|confirm|continue|get game|get code|complete claim)$/i, dialog)[0];
          if (confirm && !disabled(confirm)) {
            clickEl(confirm);
            log('Confirmed the claim dialog.');
            await sleep(1800);
            continue;
          }
        }

        var btn = byText(/^(get game|claim|claim game|complete claim|get code|claim your gift)$/i)
          .filter(function (b) { return !disabled(b); })[0];
        if (!btn) {
          // The buy box may also hold "Watch trailer" and similar buttons, so
          // only fall back to it when the label still looks like a claim.
          var boxBtn = q('[data-a-target="buy-box"] button');
          if (boxBtn && !disabled(boxBtn) && /get|claim|complete|redeem/i.test(text(boxBtn))) {
            btn = boxBtn;
          }
        }
        if (btn && !clicked) {
          clickEl(btn);
          clicked = true;
          log('Clicked ' + text(btn) + '.');
          await sleep(2200);
          continue;
        }

        var cont = byText(/^continue$/i).filter(function (b) { return !disabled(b); })[0];
        if (cont) {
          clickEl(cont);
          await sleep(1800);
          continue;
        }

        if (/link (game |your )?account/i.test(pageNow)) {
          doneOffer({
            title: offer.title || '', url: offer.url || location.href, status: 'manual',
            message: 'Account linking is required.', code: ''
          });
          return;
        }

        code = codeFrom(dialog || document.body);
        // Only explicit success markers count; "claimed" alone also appears in
        // unrelated page chrome.
        var success = /thank[- ]you|success(fully)?|added to (your )?library|redemption complete/i.test(pageNow);
        if (code || success) {
          doneOffer({
            title: offer.title || '', url: offer.url || location.href, status: 'claimed',
            message: code ? 'Claimed. Code: ' + code : 'Claimed on Prime Gaming.', code: code
          });
          return;
        }

        await sleep(1000);
      }

      doneOffer({
        title: offer.title || '', url: offer.url || location.href, status: 'manual',
        message: 'Could not confirm the claim automatically \u2014 check the page.', code: ''
      });
    }
  };

  function unlessTag(el, tags) {
    return el && tags.indexOf(el.tagName) !== -1;
  }

  /** Nearest Prime offer card for a claim control, tolerating markup drift. */
  function cardOf(el) {
    if (!el) return null;
    var c = el.closest('[data-a-target="item-card"]') || el.closest('.item-card');
    if (c) return c;
    c = el.closest('.item-card__action');
    return c ? c.parentElement : null;
  }

  function primeCards() {
    var cards = qa('[data-a-target="item-card"]');
    if (!cards.length) cards = qa('.item-card');
    var seen = {};
    var out = [];

    if (!cards.length) {
      // Generic fallback: walk up from every claim control.
      clickable().forEach(function (el) {
        if (!visible(el) || !/^(claim|claim game|claim and play|get game)$/i.test(text(el))) return;
        var c = cardOf(el);
        if (c && cards.indexOf(c) === -1) cards.push(c);
      });
    }

    cards.forEach(function (card) {
      if (!card || !visible(card)) return;

      var cardText = text(card);
      var statusEl = q('.item-card__claim-status', card);
      if (statusEl && visible(statusEl) && /collected|claimed|owned/i.test(text(statusEl))) return;

      var ctl = q('button[data-a-target="FGWPOffer"]', card) ||
        q('a[data-a-target="FGWPOffer"]', card);

      if (!ctl) {
        var buttons = qa('button', card).filter(function (el) {
          return visible(el) && /^(claim|claim game|claim and play|get game|get code)$/i.test(text(el));
        });
        ctl = buttons[0];
      }

      if (!ctl) {
        var anchors = qa('a', card).filter(function (el) {
          return visible(el) && /^(claim|claim game|claim and play|get game|get code)$/i.test(text(el));
        });
        ctl = anchors[0];
      }

      if (!ctl) return;

      var titleEl = q('.item-card-details__body__primary', card) ||
        q('[data-a-target$="title"]', card) ||
        q('h2, h3, h4', card);
      var img = q('img[alt]', card);
      var link = q('a[href*="/dp/"], a[href*="/claim/"], a[href*="/games/"]', card) || q('a[href]', card);
      var title = text(titleEl) || norm(img && img.alt) || text(link) || text(ctl);
      var url = link ? link.href : (ctl.href || '');
      var key = title + '|' + url;
      if (seen[key]) return;
      seen[key] = 1;

      out.push({
        title: title,
        url: url,
        button: ctl.tagName === 'BUTTON' ? ctl : null,
        external: ctl.tagName !== 'BUTTON'
      });
    });

    return out;
  }

  async function claimPrimeCard(card) {
    if (!card.button) return { ok: false, code: '' };
    try {
      if (!visible(card.button) || disabled(card.button)) return { ok: false, code: '' };
      clickEl(card.button);
    } catch (e) {
      return { ok: false, code: '' };
    }

    var dialogClicks = 0;
    var result = await waitFor(function () {
      // Confirm dialogs on Luna ("Claim game", "Claim and Play").
      var dialog = q('[role="dialog"]');
      if (dialog && visible(dialog) && dialogClicks < 3) {
        var confirm = byText(/^(claim|claim now|confirm|continue|get game|claim and play)$/i, dialog)[0];
        if (confirm && !disabled(confirm)) {
          clickEl(confirm);
          dialogClicks++;
        }
      }

      if (!card.button.isConnected || !visible(card.button)) return 'gone';
      if (!/^claim/i.test(text(card.button))) return 'gone';

      var cardNow = cardOf(card.button);
      if (cardNow) {
        var statusEl = q('.item-card__claim-status', cardNow);
        if ((statusEl && /collected|claimed/i.test(text(statusEl))) ||
            /\bcollected\b/i.test(text(cardNow))) {
          return 'gone';
        }
      }
      return null;
    }, 12000, 700);

    if (result) {
      var scope = card.button && cardOf(card.button);
      return { ok: true, code: codeFrom(scope || document.body) };
    }

    // One retry, like Playwright's auto-retry would effectively give us.
    if (card.button && card.button.isConnected && visible(card.button)) {
      try { clickEl(card.button); } catch (e) { /* ignore */ }
      await sleep(3500);
      var again = cardOf(card.button);
      if (!card.button.isConnected || (again && /\bcollected\b/i.test(text(again)))) {
        return { ok: true, code: codeFrom(again || document.body) };
      }
    }
    return { ok: false, code: '' };
  }

  // -------------------------------------------------------------------- GOG

  var gog = {
    start: async function () {
      progress('Checking your GOG session\u2026');
      await sleep(1500);

      if (/login\.gog\.com/.test(location.href)) {
        bridge('state', JSON.stringify({ login: false }));
        needLogin('Sign in to GOG, then tap Continue.');
        return;
      }

      // The claim endpoint is the authoritative check: 401 = signed out,
      // {} = claimed. This avoids the responsive header, whose sign-in link is
      // hidden on narrow viewports (upstream issue #335).
      // The giveaway banner only supplies the title; it can be missing or
      // hidden on narrow layouts, so it never decides success.
      var banner = q('#giveaway');
      var title = 'the GOG giveaway';
      var url = location.href;
      if (banner) {
        var header = text(q('.giveaway__content-header', banner)) || text(banner);
        var match = header.match(/Claim (.*?) and don't miss the/i) ||
          header.match(/Success! (.*?) was added/i) ||
          header.match(/Claim (.*?) for free/i);
        title = norm(match ? match[1] : header) || title;
        if (title.length > 90) title = title.slice(0, 90) + '\u2026';
        var link = q('a[href]', banner);
        if (link) url = link.href;
        log('Current giveaway: ' + title);
      }

      progress('Claiming the GOG giveaway\u2026');
      var status = 'failed';
      var message = '';

      try {
        var res = await fetch('https://www.gog.com/giveaway/claim', {
          method: 'GET',
          credentials: 'include',
          headers: { 'Accept': 'application/json' }
        });
        var raw = await res.text();
        var trimmed = raw.trim();

        if (res.status === 401 || /unauthorized/i.test(trimmed)) {
          bridge('state', JSON.stringify({ login: false }));
          needLogin('Sign in to GOG, then tap Continue.');
          return;
        }

        var msg = '';
        if (trimmed && trimmed !== '{}') {
          try { msg = JSON.parse(trimmed).message || ''; } catch (e) { msg = trimmed.slice(0, 140); }
        }

        if (!trimmed) {
          // Empty body is treated as success by GOG's own frontend.
          status = 'claimed';
          message = 'Claimed ' + title + ' on GOG.';
        } else if (msg && /already claimed/i.test(msg)) {
          status = 'existed';
          message = title + ' was already in your GOG library.';
        } else if (msg && /not logged|unauthorized/i.test(msg)) {
          bridge('state', JSON.stringify({ login: false }));
          needLogin('Sign in to GOG, then tap Continue.');
          return;
        } else if (!banner && /no giveaway|giveaway.*(ended|over|available)/i.test(msg)) {
          status = 'no-games';
          message = 'GOG has no active giveaway right now.';
        } else if (msg) {
          status = 'failed';
          message = 'GOG: ' + msg;
        } else {
          status = 'claimed';
          message = 'Claimed ' + title + ' on GOG.';
        }
      } catch (e) {
        status = 'failed';
        message = 'GOG claim request failed: ' + (e && e.message ? e.message : e);
      }

      bridge('state', JSON.stringify({ login: true }));
      done({ status: status, message: message }, [{
        title: title, url: url, status: status, code: ''
      }]);
    }
  };

  // ------------------------------------------------------------------ runner

  var flows = { epic: epic, prime: prime, gog: gog };

  window.FGC = {
    begin: async function (store, phase, payload) {
      if (busy) return;
      var flow = flows[store];
      if (!flow || typeof flow[phase] !== 'function') {
        bridge('done', JSON.stringify({ status: 'failed', message: 'Unknown step: ' + store + '/' + phase }));
        return;
      }
      busy = true;
      lastPhase = { store: store, phase: phase };
      lastPayload = payload || {};
      try {
        await flow[phase](lastPayload);
      } catch (e) {
        error('Automation error: ' + (e && e.message ? e.message : e));
        bridge('done', JSON.stringify({
          status: 'failed',
          message: 'Automation error: ' + (e && e.message ? e.message : e)
        }));
      } finally {
        busy = false;
      }
    },

    retry: async function () {
      if (!lastPhase || busy) return false;
      window.FGC.begin(lastPhase.store, lastPhase.phase, lastPayload);
      return true;
    },

    busy: function () { return busy; }
  };

  // Exposed for quick debugging from logcat if needed.
  window.FGC._click = clickEl;
  window.FGC._cards = primeCards;
})();
