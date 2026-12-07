// Takes the screenshots in docs/screenshots with Playwright. Not part of CI.
//   npx playwright install chromium          (once)
//   OIDC_ISSUER= SPRING_PROFILES_ACTIVE=dev LOCAL_ADMIN_PASSWORD=shot-admin-pw APP_PUBLIC_URL=http://localhost:8099 SERVER_PORT=8099 \
//     mvn -f backend/pom.xml spring-boot:run         (standalone mode: local admin login)
//   BASE=http://localhost:8099 PASSWORD=shot-admin-pw npm run screenshots
// Creates a sample survey from the "Event feedback" template, publishes it, makes a campaign, and captures the
// builder (desktop), the live preview and the respondent page (390x844, a phone).
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const BASE = process.env.BASE || 'http://localhost:8099';
const USER = process.env.USERNAME_ || 'admin';
const PASSWORD = process.env.PASSWORD || 'shot-admin-pw';
const OUT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../../docs/screenshots');
mkdirSync(OUT, { recursive: true });

const browser = await chromium.launch();
try {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1 });
  const page = await ctx.newPage();
  await page.goto(`${BASE}/login`);
  await page.fill('#username', USER);
  await page.fill('#password', PASSWORD);
  await Promise.all([page.waitForURL((u) => !u.pathname.startsWith('/login')), page.click('button[type=submit]')]);

  // new survey from the Event feedback template
  await page.goto(`${BASE}/builder?new`);
  await page.waitForSelector('button.tpl');
  await page.screenshot({ path: `${OUT}/builder-templates.png` });
  await page.fill('#new-title', 'Annual conference feedback');
  await page.locator('button.tpl', { hasText: /event/i }).first().click();
  await page.waitForURL(/builder\?id=\d+/);
  await page.waitForSelector('iframe.phone');
  const frame = page.frameLocator('iframe.phone');
  await frame.locator('form, .question, h1').first().waitFor();
  await page.waitForTimeout(1200); // autosave and preview settle
  await page.screenshot({ path: `${OUT}/builder.png` });
  await page.locator('iframe.phone').screenshot({ path: `${OUT}/builder-preview.png` });

  // publish, make a campaign, and open its link as a respondent (no account)
  await page.click('button[data-act=publish]');
  await page.waitForSelector('.badge.published');
  const id = new URL(page.url()).searchParams.get('id');
  const campaign = await page.evaluate(async (surveyId) => {
    const csrf = await (await fetch('/api/csrf', { credentials: 'same-origin' })).json();
    const r = await fetch('/api/campaigns', {
      method: 'POST', credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', [csrf.headerName]: csrf.token },
      body: JSON.stringify({ surveyId: Number(surveyId), name: 'Annual conference, wave 1' }),
    });
    return r.json();
  }, id);
  await page.screenshot({ path: `${OUT}/builder-published.png` });

  const phone = await browser.newContext({ viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: true });
  const rp = await phone.newPage();
  await rp.goto(`${BASE}/r/${campaign.shareToken}`);
  await rp.waitForSelector('form, .question');
  await rp.screenshot({ path: `${OUT}/respondent-mobile.png` });
  await rp.screenshot({ path: `${OUT}/respondent-mobile-full.png`, fullPage: true });
  console.log('screenshots written to', OUT);
} finally {
  await browser.close();
}
