/*
 * Behavioural tests for assets/automation.js against the mini-DOM stub.
 * Run: ./test.sh  (or: node test/automation.test.js)
 */
const { createEnv, h } = require('./dom');

let pass = 0;
let fail = 0;

function check(name, cond, detail) {
  if (cond) { pass++; console.log('  ok   ' + name); }
  else { fail++; console.log('  FAIL ' + name + (detail ? '  -> ' + JSON.stringify(detail) : '')); }
}

function call(calls, name) { return calls.find((c) => c[0] === name); }
function jsonArg(c, i) { try { return JSON.parse(c[i]); } catch (e) { return null; } }

async function settle(env) {
  await new Promise((r) => setTimeout(r, 200));
  return env.take();
}

async function epicSignedIn() {
  console.log('epic/start signed in');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/en-US/free-games');
  env.body.append(h('egs-navigation', { isloggedin: 'true', displayname: 'Player One' }));
  await env.win.FGC.begin('epic', 'start', {});
  const calls = await settle(env);
  const state = call(calls, 'state');
  check('reports login', state && jsonArg(state, 2).login === true, calls);
  check('reports user', state && jsonArg(state, 2).user === 'Player One', calls);
  check('asks Java for offers', !!call(calls, 'epicOffers'), calls);
  check('does not finish early', !call(calls, 'done'), calls);
}

async function epicSignedOut() {
  console.log('epic/start signed out');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/en-US/free-games');
  env.body.append(h('egs-navigation', { isloggedin: 'false' }));
  await env.win.FGC.begin('epic', 'start', {});
  const calls = await settle(env);
  check('reports logged out', jsonArg(call(calls, 'state'), 2).login === false, calls);
  check('asks for login', !!call(calls, 'needLogin'), calls);
  check('does not request offers', !call(calls, 'epicOffers'), calls);
}

async function epicThankYou() {
  console.log('epic/checkout thank you');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/purchase?offers=1-x-y');
  env.setBodyText('Thanks for your order! Your games are in your library.');
  const games = [{ title: 'Freebie', url: 'https://store.epicgames.com/p/freebie', status: 'claimed' }];
  await env.win.FGC.begin('epic', 'checkout', { games });
  const calls = await settle(env);
  const done = call(calls, 'done');
  check('finishes', !!done, calls);
  const body = jsonArg(done, 2);
  check('status claimed', body && body.status === 'claimed', body);
  check('keeps the game list', body && body.games && body.games.length === 1, body);
}

async function epicAgreeAndAccept() {
  console.log('epic/checkout EULA + accept');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/purchase?offers=1-x-y');
  env.setBodyText('Review your order');

  const agree = h('input', { id: 'agree', type: 'checkbox' });
  const accept = h('button', {}, [], 'I Accept', {
    onClick: () => env.setBodyText('Thanks for your order!'),
  });
  env.body.append(agree);
  env.body.append(accept);

  await env.win.FGC.begin('epic', 'checkout', { games: [{ title: 'G', url: 'u', status: 'claimed' }] });
  const calls = await settle(env);
  check('ticked the EULA', agree.checked === true, { checked: agree.checked });
  check('clicked accept', (accept.clicks || 0) > 0, { clicks: accept.clicks });
  check('finishes claimed', jsonArg(call(calls, 'done'), 2).status === 'claimed', calls);
}

async function epicAlreadyOwned() {
  console.log('epic/checkout already owned');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/en-US/p/freebie');
  env.setBodyText('Freebie');
  env.body.append(h('button', {}, [], 'In Library'));

  await env.win.FGC.begin('epic', 'checkout', { games: [{ title: 'Freebie', url: 'u' }] });
  const calls = await settle(env);
  const body = jsonArg(call(calls, 'done'), 2);
  check('finishes', !!body, calls);
  check('status existed', body && body.status === 'existed', body);
}

async function epicIframeHop() {
  console.log('epic/checkout iframe hop');
  const env = createEnv();
  env.setUrl('https://store.epicgames.com/purchase?offers=1-x-y');
  env.setBodyText('Loading the checkout\u2026');
  const frame = h('iframe', { src: 'https://store.epicgames.com/purchase?offers=1-x-y&frame=1' });
  env.body.append(h('div', { id: 'webPurchaseContainer' }, [frame]));

  await env.win.FGC.begin('epic', 'checkout', { games: [{ title: 'G', url: 'u' }] });
  const calls = await settle(env);
  const hop = call(calls, 'epicIframe');
  check('asks Java to open the frame', !!hop, calls);
  check('passes the frame URL', hop && hop[2].includes('frame=1'), hop);
  check('does not finish', !call(calls, 'done'), calls);
}

async function primeSignedOut() {
  console.log('prime/start signed out');
  const env = createEnv();
  env.setUrl('https://luna.amazon.com/claims/home?g=s');
  env.setBodyText('Prime Gaming');
  env.body.append(h('a', { href: '/ap/signin' }, [], 'Sign in'));

  await env.win.FGC.begin('prime', 'start', {});
  const calls = await settle(env);
  check('reports logged out', jsonArg(call(calls, 'state'), 2).login === false, calls);
  check('asks for login', !!call(calls, 'needLogin'), calls);
}

async function primeClaimCard() {
  console.log('prime/start claims a card');
  const env = createEnv();
  env.setUrl('https://luna.amazon.com/claims/home?g=s');
  env.body.append(h('span', { 'data-a-target': 'user-dropdown-first-name-text' }, [], 'Alex'));

  const status = h('span', { class: 'item-card__claim-status' }, [], 'Available');
  let button;
  const card = h('div', { 'data-a-target': 'item-card' }, [status]);
  card.append(h('h3', { class: 'item-card-details__body__primary' }, [], 'Free Game'));
  button = h('button', { 'data-a-target': 'FGWPOffer' }, [], 'Claim', {
    onClick: (el) => {
      el.style.display = 'none';
      status.text = 'Collected';
    },
  });
  card.append(button);
  env.body.append(card);

  await env.win.FGC.begin('prime', 'start', {});
  const calls = await settle(env);
  const done = call(calls, 'done');
  const body = jsonArg(done, 2);
  check('finishes', !!done, calls);
  check('status claimed', body && body.status === 'claimed', body);
  check('records the title', body && body.games && body.games[0].title === 'Free Game', body);
}

async function primeClaimCardClassOnly() {
  console.log('prime/start claims a card (class-only card)');
  const env = createEnv();
  env.setUrl('https://luna.amazon.com/claims/home?g=s');
  env.body.append(h('span', { 'data-a-target': 'user-dropdown-first-name-text' }, [], 'Sam'));

  const status = h('span', { class: 'item-card__claim-status' }, [], 'Available');
  const card = h('div', { class: 'item-card' }, [status]);
  card.append(h('h3', { class: 'item-card-details__body__primary' }, [], 'Classy Game'));
  card.append(h('button', { 'data-a-target': 'FGWPOffer' }, [], 'Claim', {
    onClick: (el) => { el.style.display = 'none'; status.text = 'Collected'; },
  }));
  env.body.append(card);

  await env.win.FGC.begin('prime', 'start', {});
  const calls = await settle(env);
  const body = jsonArg(call(calls, 'done'), 2);
  check('finishes', !!body, calls);
  check('status claimed', body && body.status === 'claimed', body);
  check('records the title', body && body.games && body.games[0].title === 'Classy Game', body);
}

async function primeOfferCode() {
  console.log('prime/offer code');
  const env = createEnv();
  env.setUrl('https://luna.amazon.com/claims/dp/B000');
  env.setBodyText('Redeem this offer');
  const status = h('div', { class: 'status' }, [], '');
  const btn = h('button', {}, [], 'Get game', {
    onClick: () => env.setBodyText('Success! Your code ABCD-1234'),
  });
  env.body.append(status, btn);

  await env.win.FGC.begin('prime', 'offer', { offer: { title: 'DLC Thing', url: 'https://luna.amazon.com/claims/dp/B000' } });
  const calls = await settle(env);
  const done = call(calls, 'doneOffer');
  const body = jsonArg(done, 2);
  check('finishes the offer', !!done, calls);
  check('status claimed', body && body.status === 'claimed', body);
  check('captures the code', body && body.code === 'ABCD-1234', body);
}

async function gogClaimed() {
  console.log('gog/start claimed');
  const env = createEnv();
  env.setUrl('https://www.gog.com/en');
  env.setBodyText('GOG.com');
  env.body.append(h('div', { id: 'giveaway' },
    [h('div', { class: 'giveaway__content-header' }, [], "Claim Freebie Thing and don't miss the next giveaway!")]));
  env.setFetch(async () => ({ ok: true, status: 200, text: async () => '' }));

  await env.win.FGC.begin('gog', 'start', {});
  const calls = await settle(env);
  const done = call(calls, 'done');
  const body = jsonArg(done, 2);
  check('finishes', !!done, calls);
  check('status claimed', body && body.status === 'claimed', body);
  check('reads the banner title', body && body.games[0].title === 'Freebie Thing', body);
  check('reports signed in', jsonArg(call(calls, 'state'), 2).login === true, calls);
}

async function gogSignedOut() {
  console.log('gog/start signed out');
  const env = createEnv();
  env.setUrl('https://www.gog.com/en');
  env.setBodyText('GOG.com');
  env.setFetch(async () => ({ ok: false, status: 401, text: async () => '{"message":"Unauthorized"}' }));

  await env.win.FGC.begin('gog', 'start', {});
  const calls = await settle(env);
  check('reports logged out', jsonArg(call(calls, 'state'), 2).login === false, calls);
  check('asks for login', !!call(calls, 'needLogin'), calls);
  check('does not finish', !call(calls, 'done'), calls);
}

async function unknownPhase() {
  console.log('runner/unknown phase');
  const env = createEnv();
  await env.win.FGC.begin('epic', 'bogus', {});
  const calls = await settle(env);
  check('fails loudly', jsonArg(call(calls, 'done'), 2).status === 'failed', calls);
  check('every bridge call carries the token', calls.every((c) => c[1] === 'tok'), calls);
}

(async () => {
  const cases = [
    epicSignedIn, epicSignedOut, epicThankYou, epicAgreeAndAccept, epicAlreadyOwned,
    epicIframeHop,
    primeSignedOut, primeClaimCard, primeClaimCardClassOnly, primeOfferCode,
    gogClaimed, gogSignedOut, unknownPhase,
  ];
  for (const c of cases) {
    try { await c(); } catch (e) {
      fail++;
      console.log('  FAIL ' + c.name + ' threw: ' + (e && e.stack || e));
    }
  }
  console.log('\n' + pass + ' passed, ' + fail + ' failed');
  process.exit(fail ? 1 : 0);
})();
