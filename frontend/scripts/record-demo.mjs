// Re-records the captioned walkthrough (docs/demo/promptlab-demo.mp4) against a running app in DEMO mode.
// Models come from the API keys, so start the backend with a key in .env and PROMPTLAB_MODE=demo: the key's models are
// listed but never called, and every reply is simulated.
// Needs the backend on :8080 and `npm run dev` on :5173, then from frontend/:
//   npm i --no-save playwright && npx playwright install chromium && node scripts/record-demo.mjs
// Output: a .webm in docs/demo/video/ (convert with ffmpeg for mp4). Uses the seeded synthetic demo users.
import { chromium } from "playwright";
import { fileURLToPath } from "node:url";
const BASE = process.env.PROMPTLAB_UI_URL ?? "http://localhost:5173";
const b = await chromium.launch({ ...(process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH } : {}) });
const ctx = await b.newContext({ viewport: { width: 1366, height: 820 }, recordVideo: { dir: fileURLToPath(new URL("../../docs/demo/video/", import.meta.url)), size: { width: 1366, height: 820 } } });
const p = await ctx.newPage();
const errors = [];
p.on("pageerror", (e) => errors.push(e.message));
const wait = (ms) => p.waitForTimeout(ms);

async function caption(text) {
  await p.evaluate((t) => {
    let el = document.getElementById("demo-caption");
    if (!el) {
      el = document.createElement("div");
      el.id = "demo-caption";
      el.style.cssText = "position:fixed;left:50%;bottom:22px;transform:translateX(-50%);z-index:99999;background:rgba(20,24,36,.92);color:#fff;padding:12px 20px;border-radius:10px;font:600 16px system-ui,sans-serif;box-shadow:0 6px 24px rgba(0,0,0,.25);max-width:80%;text-align:center";
      document.body.appendChild(el);
    }
    el.textContent = t;
  }, text);
}
async function go(path, text) {
  await p.goto(BASE + path);
  await p.waitForSelector(".sidebar");
  await wait(600);
  if (text) await caption(text);
}
async function login(user) {
  await p.goto(BASE + "/");
  await p.waitForSelector('input[type="password"]');
  await p.fill("input >> nth=0", user);
  await p.fill('input[type="password"]', "demo1234");
  await p.click('button:has-text("Sign in")');
  await p.waitForSelector(".sidebar");
  await wait(500);
}
async function logout() {
  await p.click('button:has-text("Sign out")');
  await p.waitForSelector('input[type="password"]');
}
const scroll = async (y) => { await p.mouse.wheel(0, y); await wait(900); };

// 1. creator: prompt library
await login("creator");
await caption("PromptLab: compare AI models on the same prompt (demo mode: simulated, no API cost)");
await wait(2500);
await go("/prompts", "1. Prompt Library: reusable prompts with {{variables}}, versions and a JSON Schema");
await p.click('li:has-text("Customer value classification")');
await wait(2500);
await scroll(500);
await wait(1200);

// 2. run on three models
await p.click('a:has-text("Run in Playground")');
await p.waitForSelector(".model-pick");
await wait(800);
await caption("2. Pick models from both providers. They run in parallel");
const picks = p.locator(".model-pick input");
for (let i = 0; i < await picks.count(); i++) if (i < 3 && !(await picks.nth(i).isChecked())) await picks.nth(i).check();
await wait(1500);
await p.click('button.primary:has-text("Run on")');
await caption("3. Side by side: response, JSON + schema validation, tokens, latency, estimated cost");
await p.waitForSelector(".run-card .badge.ok", { timeout: 15000 });
await wait(2500);
await p.locator(".run-card").first().scrollIntoViewIfNeeded();
await wait(3500);

// 3. failure isolation + retry
await p.evaluate(() => window.scrollTo(0, 0));
await caption("4. Failure isolation: inject a demo failure for Anthropic only");
const docBox = p.locator("fieldset textarea").first();
await docBox.click();
await docBox.press("End");
await p.keyboard.press("Control+End");
await p.keyboard.type("\n[[demo:flaky:anthropic]]", { delay: 25 });
await wait(800);
await p.click('button.primary:has-text("Run on")');
await p.waitForSelector('button:has-text("Retry this model only")', { timeout: 20000 });
await caption("The OpenAI run still succeeds. Retry re-runs only the failed model");
await p.locator(".run-card.failed").first().scrollIntoViewIfNeeded();
await wait(2500);
await p.click('button:has-text("Retry this model only")');
await wait(4000);
await p.locator(".run-card").last().scrollIntoViewIfNeeded();
await wait(2500);

// 4. schema from example
await go("/playground", "5. JSON mode: define the expected structure from an example, get a JSON Schema");
await p.click('label:has-text("JSON") >> input[type="radio"]');
await wait(500);
await p.click(".schema-example summary");
await wait(1200);
await p.click('button:has-text("Generate schema")');
await wait(800);
await p.locator(".schema-example").scrollIntoViewIfNeeded();
await scroll(250);
await wait(2500);

// 5. history
await go("/history", "6. Execution history is stored in PostgreSQL: prompt, version, models, tokens, cost");
await wait(2000);
await p.click("tr.clickable >> nth=0");
await wait(2500);
await scroll(500);
await wait(1500);

// 6. writer edits an existing prompt
await logout();
await login("writer");
await go("/prompts", "7. Prompt Writer edits an existing prompt. Each save is a new, immutable version");
await p.click('li:has-text("Release notes for customers")');
await wait(1500);
const tpl = p.locator('label:has-text("User template") textarea');
await tpl.click();
await p.keyboard.press("Control+End");
await p.keyboard.type("\nEnd with one line on how to send feedback.", { delay: 20 });
await p.fill('input[placeholder="What changed in this version?"]', "Ask for a feedback line");
await wait(700);
await p.click('button.primary:has-text("Save")');
await wait(1800);
await scroll(900);
await wait(2000);

// 7. analyst dashboard
await logout();
await login("analyst");
await go("/usage", "8. Analyst: total executions, tokens and estimated spend, by model and by prompt");
await wait(2500);
await scroll(600);
await wait(2500);

// 8. consumer
await logout();
await login("consumer");
await go("/playground", "9. Consumer: can run approved prompts only (roles are enforced by the backend)");
await wait(1500);
await p.click("select >> nth=0");
await wait(2500);
await p.keyboard.press("Escape");
await caption("PromptLab: README has setup, API docs (Swagger) and the sample prompts");
await wait(2500);

const video = p.video();
await ctx.close();
await b.close();
console.log("video:", await video.path());
console.log("errors:", JSON.stringify(errors));
