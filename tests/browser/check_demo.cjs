const assert = require("node:assert/strict");
const { chromium } = require("playwright");

const baseUrl = new URL("/demo/", process.env.DEMO_URL || "http://127.0.0.1:8080/").href;
const controls = {
  register: "#register-host", invite: "#register-guest", request: "#send-request",
  accept: "#accept-request", reject: "#reject-request", remove: "#remove-friend", reset: "#new-demo",
};

async function counts(page, invitees, hostFriends, guestFriends) {
  await page.waitForFunction(([expectedInvites, expectedHost, expectedGuest]) => {
    const text = selector => document.querySelector(selector)?.textContent.trim();
    return text("#invitee-count") === String(expectedInvites)
      && text("#host-friend-count") === String(expectedHost)
      && text("#guest-friend-count") === String(expectedGuest);
  }, [invitees, hostFriends, guestFriends]);
}

async function compareViewport(page) {
  const width = await page.evaluate(() => ({
    viewport: document.documentElement.clientWidth, content: document.documentElement.scrollWidth,
  }));
  assert.ok(width.content <= width.viewport, `Horizontal overflow: ${JSON.stringify(width)}`);
}

// Assert the UI performed an actual API operation, not just a local state change.
async function action(page, control, method, path, status = 200, keyboard = false) {
  const element = page.locator(controls[control]);
  if (keyboard) {
    await page.waitForFunction(selector => {
      const button = document.querySelector(selector);
      return button && !button.disabled && !button.hidden;
    }, controls[control]);
  }
  const [response] = await Promise.all([
    page.waitForResponse(res => new URL(res.url()).pathname.match(path) && res.request().method() === method),
    keyboard ? element.press("Enter") : element.click(),
  ]);
  assert.equal(response.status(), status, `${method} ${response.url()}`);
  return status === 204 ? undefined : response.json();
}

async function desktopDemo(browser) {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const errors = [];
  page.on("pageerror", error => errors.push(error.message));
  assert.equal((await page.goto(baseUrl)).status(), 200);
  assert.equal(await page.locator("main").count(), 1);
  await compareViewport(page);

  const alice = await action(page, "register", "POST", /^\/api\/users$/, 200, true);
  assert.equal(alice.inviterId, null);
  assert.match(alice.referralCode, /^[A-Z0-9]{8}$/);
  const boris = await action(page, "invite", "POST", /^\/api\/users$/);
  assert.equal(boris.inviterId, alice.id);
  await counts(page, 1, 0, 0);

  let request = await action(page, "request", "POST", /^\/api\/friend-requests$/);
  assert.equal(request.senderId, boris.id);
  assert.equal(request.recipientId, alice.id);
  assert.equal(request.status, "pending");
  const decisionPath = /^\/api\/friend-requests\/[^/]+\/decision$/;
  assert.equal((await action(page, "reject", "PUT", decisionPath)).status, "rejected");
  await counts(page, 1, 0, 0);

  const secondRequest = await action(page, "request", "POST", /^\/api\/friend-requests$/);
  assert.notEqual(secondRequest.id, request.id);
  assert.equal((await action(page, "accept", "PUT", decisionPath)).status, "accepted");
  await counts(page, 1, 1, 1);
  await action(page, "remove", "DELETE", /^\/api\/friends\/[^/]+$/, 204);
  await counts(page, 1, 0, 0);
  assert.deepEqual(errors, []);
  await page.close();
}

async function mobileDemo(browser) {
  const page = await browser.newPage({ viewport: { width: 375, height: 812 }, isMobile: true });
  assert.equal((await page.goto(baseUrl)).status(), 200);
  await compareViewport(page);
  const first = await action(page, "register", "POST", /^\/api\/users$/);
  await page.locator(controls.reset).click();
  const second = await action(page, "register", "POST", /^\/api\/users$/);
  assert.notEqual(second.login, first.login);
  await compareViewport(page);
  await page.close();
}

async function main() {
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
  try {
    await desktopDemo(browser);
    await mobileDemo(browser);
    console.log("OK: desktop flow, rejection, referral retention, mobile layout and fresh demo pair");
  } finally {
    await browser.close();
  }
}

main().catch(error => {
  console.error(error);
  process.exitCode = 1;
});
