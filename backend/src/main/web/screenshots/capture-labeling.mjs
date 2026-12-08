// SURVEY-5 screenshots (docs/screenshots/survey5-*.png). Not part of CI; needs a Chromium for Playwright.
//   Start LabelHive (see its docs/RUN.md) and the app as in capture.mjs plus:
//     LABELHIVE_ENABLED=true LABELHIVE_URL=http://localhost:8080 LABELHIVE_API_TOKEN=<service token> WAREHOUSE_PSEUDONYM_SALT=shot-salt
//   BASE=http://localhost:8099 PASSWORD=shot-admin-pw CAMPAIGN=<id of a campaign with free-text answers> node screenshots/capture-labeling.mjs
import { chromium } from 'playwright';
import { mkdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const BASE = process.env.BASE || 'http://localhost:8099';
const PASSWORD = process.env.PASSWORD || 'shot-admin-pw';
const CAMPAIGN = process.env.CAMPAIGN;
if (!CAMPAIGN) throw new Error('set CAMPAIGN to the campaign id');
const OUT = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../../docs/screenshots');
mkdirSync(OUT, { recursive: true });

const browser = await chromium.launch();
try {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  await ctx.addInitScript(() => { document.addEventListener('DOMContentLoaded', () => { const st = document.createElement('style'); st.textContent = 'copilot-main,vaadin-dev-tools{display:none!important}'; document.head.appendChild(st); }); });
  const page = await ctx.newPage();
  await page.goto(`${BASE}/login`);
  await page.fill('#username', 'admin');
  await page.fill('#password', PASSWORD);
  await Promise.all([page.waitForURL((u) => !u.pathname.startsWith('/login')), page.click('button[type=submit]')]);
  await page.goto(`${BASE}/campaigns/results/${CAMPAIGN}`);
  await page.click('#label-with-labelhive');
  await page.waitForSelector('#lh-questions');
  await page.screenshot({ path: `${OUT}/survey5-1-label-dialog.png` });
  await page.click('#lh-create');
  await page.waitForSelector('#labeling-runs', { timeout: 20000 });
  await page.screenshot({ path: `${OUT}/survey5-2-run-progress.png`, fullPage: true });
  // after workers have labelled in LabelHive: press "Pull labels now", then
  await page.getByText('Pull labels now').first().click();
  await page.waitForTimeout(1500);
  await page.screenshot({ path: `${OUT}/survey5-3-labels-per-response.png`, fullPage: true });
} finally {
  await browser.close();
}
