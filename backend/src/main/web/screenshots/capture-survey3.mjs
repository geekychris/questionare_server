// SURVEY-3 screenshots (docs/screenshots/survey3-*.png). Not part of CI.
//   start the app as in capture.mjs plus: QUESTIONNAIRE_MAIL_HOST=127.0.0.1 QUESTIONNAIRE_MAIL_PORT=2525 QUESTIONNAIRE_MAIL_TLS=none
//   QUESTIONNAIRE_MAIL_FROM=survey@example.test, and `python3 scripts/smtp-sink.py 2525 $MAILDIR`
//   BASE=http://localhost:8099 PASSWORD=shot-admin-pw MAILDIR=/tmp/mail node screenshots/capture-survey3.mjs
import { chromium } from 'playwright';
import { mkdirSync, readdirSync, readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const BASE = process.env.BASE || 'http://localhost:8099';
const PASSWORD = process.env.PASSWORD || 'shot-admin-pw';
const MAILDIR = process.env.MAILDIR;
const OUT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../../docs/screenshots');
mkdirSync(OUT, { recursive: true });
const CSV = `name,email,company,role,segment
Ada Lovelace,ada@example.com,Analytical Engines,engineer,beta
"Hopper, Grace",grace@example.com,Navy Labs,admiral,enterprise
Linus T,linus@example.com,Kernel Co,maintainer,beta
Ada Again,ADA@example.com,Analytical Engines,engineer,beta
Opt Out,optout@example.com,Nowhere,none,churned
not-an-email,broken,x,y,z`;

const browser = await chromium.launch();
const shot = (p, n, o = {}) => p.screenshot({ path: `${OUT}/survey3-${n}.png`, ...o });
try {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  await ctx.addInitScript(() => { document.addEventListener('DOMContentLoaded', () => { const st = document.createElement('style'); st.textContent = 'copilot-main,vaadin-dev-tools{display:none!important}'; document.head.appendChild(st); }); });
  const page = await ctx.newPage();
  page.on('pageerror', (e) => console.log('PAGEERROR', e.message));
  await page.goto(`${BASE}/login`);
  await page.fill('#username', 'admin');
  await page.fill('#password', PASSWORD);
  await Promise.all([page.waitForURL((u) => !u.pathname.startsWith('/login')), page.click('button[type=submit]')]);
  const api = (method, path, body) => page.evaluate(async ([m, p, b]) => {
    const csrf = await (await fetch('/api/csrf', { credentials: 'same-origin' })).json();
    const r = await fetch(p, { method: m, credentials: 'same-origin', headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token }, body: b ? JSON.stringify(b) : undefined });
    return { status: r.status, body: await r.text() };
  }, [method, path, body]);

  // survey from template, published
  await page.goto(`${BASE}/builder?new`);
  await page.waitForSelector('button.tpl');
  await page.fill('#new-title', 'Customer feedback 2026');
  await page.locator('button.tpl', { hasText: /nps|net promoter|customer|event/i }).first().click();
  await page.waitForURL(/builder\?id=\d+/);
  await page.waitForSelector('iframe.phone');
  await page.waitForTimeout(1200);
  await page.click('button[data-act=publish]');
  await page.waitForSelector('.badge.published');

  // opt one address out globally
  console.log('suppress', (await api('POST', '/api/suppressions', { email: 'optout@example.com', reason: 'asked to stop' })).status);

  // 1. recipient list: paste CSV, preview, editable table
  await page.goto(`${BASE}/lists`);
  await page.getByRole('button', { name: 'New list' }).click();
  const dlg = page.locator('vaadin-dialog-overlay');
  await dlg.getByLabel('Name', { exact: true }).fill('Beta customers');
  await dlg.getByLabel('Paste CSV').fill(CSV);
  await dlg.getByRole('button', { name: /Preview and load/ }).click();
  await page.waitForTimeout(800);
  await shot(page, '1-list-csv-import');
  await dlg.getByRole('button', { name: 'Save' }).click();
  await page.waitForTimeout(800);
  await shot(page, '1b-lists');

  // 2. campaign: create it from the published survey and the list
  await page.goto(`${BASE}/campaigns`);
  await page.getByRole('button', { name: 'New campaign' }).click();
  const nd = page.locator('vaadin-dialog-overlay');
  await nd.getByLabel('Survey (published)').click();
  await page.keyboard.press('ArrowDown');
  await page.keyboard.press('Enter');
  await nd.getByRole('button', { name: 'Create' }).click();
  await page.waitForTimeout(1000);
  await shot(page, '2-campaigns');

  // 3. launch dialog: messages tab, then people, then send
  await page.getByRole('button', { name: 'Send & track' }).first().click();
  const ld = page.locator('vaadin-dialog-overlay');
  await ld.getByRole('tab', { name: 'Messages' }).waitFor();
  await ld.getByLabel(/Reminder days/i).fill('3, 7');
  await ld.getByRole('button', { name: 'Preview invite' }).click();
  await ld.getByRole('button', { name: 'Save messages and options' }).click();
  await page.waitForTimeout(500);
  await ld.getByLabel('Invite subject').scrollIntoViewIfNeeded();
  await shot(page, '3-launch-messages');
  await ld.getByRole('tab', { name: 'People & sending' }).click();
  await ld.getByLabel('Recipient lists').click();
  await page.getByRole('option', { name: /Beta customers/ }).click({ force: true });
  await page.mouse.click(700, 200); // close the list
  await ld.getByRole('button', { name: 'Add people from these lists' }).click();
  await page.waitForTimeout(800);
  await shot(page, '4-launch-people');
  await ld.getByRole('button', { name: 'Send invites' }).click();
  await page.waitForTimeout(13000); // the worker polls every 5 s
  await ld.getByRole('tab', { name: /Tracking/ }).click();
  await ld.getByRole('button', { name: 'Refresh' }).click();
  await page.waitForTimeout(800);
  await shot(page, '5-tracking-after-send');

  // 4. respondent: personal link out of the captured email
  const mails = readdirSync(MAILDIR).filter((f) => f.endsWith('.eml')).map((f) => readFileSync(`${MAILDIR}/${f}`, 'utf8').replace(/=\r?\n/g, ''));
  console.log('emails captured:', mails.length);
  const to = (m) => /^To: .*$/m.exec(m)?.[0];
  const ada = mails.find((m) => /ada@example.com/i.test(to(m) || ''));
  const link = /https?:\/\/[^\s"<>]*\/r\/k\/[A-Za-z0-9_-]+/.exec(ada)[0];
  const unsub = /https?:\/\/[^\s"<>]*\/r\/u\/[A-Za-z0-9_-]+/.exec(ada)[0];
  console.log('personal link shape ok:', !!link, 'unsub:', !!unsub);
  const phone = await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true });
  const rp = await phone.newPage();
  await rp.goto(link);
  await rp.waitForSelector('form, .question');
  await shot(rp, '6-respondent-phone');
  await shot(rp, '6b-respondent-phone-full', { fullPage: true });
  await rp.close();

  // answer through the page: page 1, wait for the autosave, reload (resume), finish page 2
  const rd = await phone.newPage();
  await rd.goto(link);
  await rd.waitForSelector('form, .question');
  await rd.locator('label.scale-btn', { hasText: /^4$/ }).first().click();
  await rd.getByText('Yes', { exact: true }).first().click();
  await rd.getByText('Talks', { exact: true }).first().click();
  await rd.waitForTimeout(3000); // debounced autosave
  await rd.reload();
  await rd.waitForSelector('form, .question');
  await rd.waitForTimeout(800);
  await shot(rd, '7-respondent-resumed-draft', { fullPage: true });
  await rd.locator('button[data-act=next]').click();
  await rd.waitForTimeout(600);
  for (const t of await rd.locator('textarea:visible').all()) await t.fill('Loved the talks; the venue was a bit loud.');
  for (const t of await rd.locator('input[type=text]:visible').all()) await t.fill('More workshops please');
  await shot(rd, '7b-respondent-page2', { fullPage: true });
  await rd.waitForTimeout(3500);
  await rd.locator('button[data-act=submit]').click();
  await rd.waitForTimeout(1500);
  await shot(rd, '8-thank-you');
  await rd.goto(link);
  await rd.waitForTimeout(1500);
  await shot(rd, '8b-already-answered');

  const up = await phone.newPage();
  await up.goto(unsub);
  await up.waitForTimeout(800);
  await shot(up, '9-unsubscribe-confirm');

  // 5. tracking after one answer
  await page.goto(`${BASE}/campaigns`);
  await page.getByRole('button', { name: 'Send & track' }).first().waitFor();
  await page.getByRole('button', { name: 'Send & track' }).first().click();
  await ld.getByRole('tab', { name: /Tracking/ }).waitFor();
  await ld.getByRole('tab', { name: /Tracking/ }).click();
  await ld.getByRole('button', { name: 'Refresh' }).click();
  await page.waitForTimeout(800);
  await shot(page, '10-tracking-after-response');
  console.log('done');
} finally {
  await browser.close();
}
